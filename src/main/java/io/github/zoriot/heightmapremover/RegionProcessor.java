package io.github.zoriot.heightmapremover;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.*;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import java.util.zip.*;

final class RegionProcessor {
    record Options(boolean apply, boolean backup, Path backupRoot) {}
    record Summary(long regions, long chunks, long changed, long unchanged, long repaired, long failed,
                   long heightmaps, long bytesBefore, long bytesAfter, Duration elapsed) {}

    private static final int SECTOR = 4096;
    private static final int HEADER_SECTORS = 2;
    private static final Logger LOGGER = Logger.getLogger(RegionProcessor.class.getName());
    private final Options options;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private Instant started;
    private long lastStatus;
    private long regions, chunks, changed, unchanged, repaired, failed, heightmaps, bytesBefore, bytesAfter;

    RegionProcessor(Options options) {
        this.options = options;
    }

    void cancel() {
        cancelled.set(true);
    }

    Summary process(List<Path> regionFiles, Path worldRoot) throws IOException {
        started = Instant.now();
        lastStatus = System.nanoTime();
        if (options.apply() && options.backup()) Files.createDirectories(options.backupRoot());
        for (Path region : regionFiles) {
            if (cancelled.get()) break;
            try {
                processRegion(region, worldRoot);
            } catch (IOException e) {
                failed++;
                LOGGER.warning("Region failed and was left unchanged: " + region + ": " + e.getMessage());
            }
        }
        return new Summary(regions, chunks, changed, unchanged, repaired, failed, heightmaps,
                bytesBefore, bytesAfter, Duration.between(started, Instant.now()));
    }

    private void processRegion(Path path, Path worldRoot) throws IOException {
        byte[] source = Files.readAllBytes(path);
        if (source.length < HEADER_SECTORS * SECTOR) {
            LOGGER.warning("Skipping short region " + path);
            failed++;
            bytesAfter += source.length;
            return;
        }
        regions++;
        bytesBefore += source.length;
        List<Entry> entries = new ArrayList<>(1024);
        List<Integer> repairSlots = new ArrayList<>();
        boolean anyChanged = false;
        int present = 0;
        ByteBuffer header = ByteBuffer.wrap(source).order(ByteOrder.BIG_ENDIAN);
        for (int slot = 0; slot < 1024; slot++) {
            int location = header.getInt(slot * 4);
            int offset = location >>> 8;
            int sectors = location & 0xff;
            int timestamp = header.getInt(SECTOR + slot * 4);
            if (offset == 0 && sectors == 0) {
                entries.add(null);
                continue;
            }
            present++;
            chunks++;
            SlotResult result = processSlot(source, path, slot, offset, sectors, timestamp);
            entries.add(result.entry());
            if (result.unsafe()) repairSlots.add(slot);
            anyChanged |= result.changed();
            printStatus(path);
        }
        if (!repairSlots.isEmpty()) {
            repaired += repairSlots.size();
            LOGGER.warning("Repairing " + repairSlots.size() + " unsafe chunk slot(s) without repacking: " + path);
        }
        if (!options.apply()) {
            bytesAfter += source.length;
            return;
        }
        if (!anyChanged && repairSlots.isEmpty()) {
            bytesAfter += source.length;
            return;
        }
        byte[] replacement = anyChanged
                ? buildRegion(entries, source)
                : repairRegionSource(source, repairSlots);
        if (!repairSlots.isEmpty() && anyChanged) {
            replacement = repairRegionSource(replacement, repairSlots);
        }
        verifyStructure(replacement, present - repairSlots.size());
        Path temp = Files.createTempFile(path.getParent(), ".heightmap-remover-", ".tmp");
        Path backup = null;
        try {
            Files.write(temp, replacement, StandardOpenOption.TRUNCATE_EXISTING);
            verifyStructure(Files.readAllBytes(temp), present - repairSlots.size());
            if (options.backup()) {
                backup = backupPath(path, worldRoot);
                Files.createDirectories(backup.getParent());
                Files.copy(path, backup, StandardCopyOption.REPLACE_EXISTING);
                Path manifest = options.backupRoot().resolve("manifest.txt");
                Files.writeString(manifest, worldRoot.relativize(path) + System.lineSeparator(),
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
            replaceAtomically(temp, path);
            bytesAfter += replacement.length;
        } catch (Exception e) {
            Files.deleteIfExists(temp);
            if (backup != null && Files.exists(backup)) {
                try {
                    Files.copy(backup, path, StandardCopyOption.REPLACE_EXISTING);
                    LOGGER.info("Restored region from backup after failure: " + path);
                } catch (IOException restoreError) {
                    throw new IOException("Replacement failed and backup restore failed for " + path
                            + ": " + restoreError.getMessage(), e);
                }
            }

            throw new IOException("Could not replace region " + path + ": " + e.getMessage(), e);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private SlotResult processSlot(byte[] source, Path path, int slot, int offset, int sectors, int timestamp) {
        Entry original = readEntry(source, offset, sectors, timestamp);
        if (original == null) return preserveMalformed(source, path, slot, offset, sectors, timestamp);
        try {
            byte[] nbtBytes = decompress(original.compression, original.payload);
            var root = Nbt.read(nbtBytes);
            if (!Nbt.removeHeightmaps(root)) {
                unchanged++;
                return new SlotResult(original, false, false);
            }
            heightmaps++;
            byte[] edited = Nbt.write(root);
            Entry replacement = encode(original.compression, compress(original.compression, edited), timestamp);
            changed++;
            return new SlotResult(replacement, false, true);
        } catch (Exception e) {
            failed++;
            LOGGER.warning("Preserving chunk slot " + slot + " in " + path + ": " + e.getMessage());
            return new SlotResult(original, false, false);
        }
    }

    private SlotResult preserveMalformed(byte[] source, Path path, int slot, int offset, int sectors, int timestamp) {
        failed++;
        if (validSectorBounds(source, offset, sectors)) {
            LOGGER.warning("Preserving opaque malformed chunk slot " + slot + " in " + path);
            return new SlotResult(Entry.opaque(source, offset, sectors, timestamp), false, false);
        }
        long start = (long) offset * SECTOR;
        long end = start + (long) sectors * SECTOR;
        LOGGER.warning("Invalid chunk slot " + slot + " has unsafe sector bounds "
                + "(offset=" + offset + ", sectors=" + sectors + ", start=" + start
                + ", end=" + end + ", fileSize=" + source.length + ") in " + path);
        LOGGER.info("Clearing unsafe chunk slot " + slot + " so Minecraft can regenerate it: " + path);
        return new SlotResult(null, true, false);
    }

    static byte[] repairRegionSource(byte[] source, List<Integer> repairSlots) {
        byte[] repaired = Arrays.copyOf(source, source.length);
        ByteBuffer header = ByteBuffer.wrap(repaired).order(ByteOrder.BIG_ENDIAN);
        for (int slot : repairSlots) {
            header.putInt(slot * 4, 0);
            header.putInt(SECTOR + slot * 4, 0);
        }
        return repaired;
    }

    private Path backupPath(Path region, Path worldRoot) {
        Path relative = worldRoot.relativize(region);
        return options.backupRoot().resolve(relative);
    }

    private static void replaceAtomically(Path temp, Path target) throws IOException {
        try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static Entry readEntry(byte[] source, int offset, int sectors, int timestamp) {
        long start = (long) offset * SECTOR;
        long end = start + (long) sectors * SECTOR;
        if (offset < HEADER_SECTORS || sectors < 1 || start < 0 || end > source.length ||
                start + 5 > source.length) return null;
        ByteBuffer data = ByteBuffer.wrap(source, (int) start, sectors * SECTOR).order(ByteOrder.BIG_ENDIAN);
        int length = data.getInt();
        int compression = data.get() & 0xff;
        if (length < 1 || length > sectors * SECTOR - 4 || length - 1 > data.remaining()) return null;
        byte[] payload = new byte[length - 1];
        data.get(payload);
        return new Entry(compression, payload, timestamp);
    }

    private static boolean validSectorBounds(byte[] source, int offset, int sectors) {
        long start = (long) offset * SECTOR;
        long end = start + (long) sectors * SECTOR;
        return offset >= HEADER_SECTORS && sectors >= 1 && start >= 0 && end <= source.length;
    }

    private static Entry encode(int compression, byte[] payload, int timestamp) throws IOException {
        if (payload.length > 255 * SECTOR - 5) throw new IOException("chunk exceeds Anvil sector limit");
        return new Entry(compression, payload, timestamp);
    }

    private static byte[] buildRegion(List<Entry> entries, byte[] source) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(new byte[HEADER_SECTORS * SECTOR]);
        int nextSector = HEADER_SECTORS;
        byte[] header = new byte[HEADER_SECTORS * SECTOR];
        ByteBuffer headerBuffer = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN);
        ByteBuffer sourceHeader = ByteBuffer.wrap(source).order(ByteOrder.BIG_ENDIAN);
        for (int slot = 0; slot < entries.size(); slot++) {
            Entry entry = entries.get(slot);
            if (entry == null) continue;
            if (entry.rawSectors != null) {
                int sectors = entry.rawSectors.length / SECTOR;
                headerBuffer.putInt(slot * 4, (nextSector << 8) | sectors);
                headerBuffer.putInt(SECTOR + slot * 4, sourceHeader.getInt(SECTOR + slot * 4));
                body.write(entry.rawSectors);
                nextSector += sectors;
                continue;
            }
            byte[] data = entry.encoded();
            int sectors = (data.length + 4 + SECTOR - 1) / SECTOR;
            if (sectors > 255) throw new IOException("chunk exceeds Anvil sector count");
            headerBuffer.putInt(slot * 4, (nextSector << 8) | sectors);
            headerBuffer.putInt(SECTOR + slot * 4, sourceHeader.getInt(SECTOR + slot * 4));
            body.write(data.length >>> 24);
            body.write(data.length >>> 16);
            body.write(data.length >>> 8);
            body.write(data.length);
            body.write(data);
            for (int i = data.length + 4; i < sectors * SECTOR; i++) body.write(0);
            nextSector += sectors;
        }
        byte[] result = body.toByteArray();
        System.arraycopy(header, 0, result, 0, header.length);
        return result;
    }

    private static void verifyStructure(byte[] bytes, int expectedChunks) throws IOException {
        if (bytes.length < HEADER_SECTORS * SECTOR || bytes.length % SECTOR != 0)
            throw new IOException("invalid rewritten region size");
        int count = 0;
        ByteBuffer header = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
        for (int slot = 0; slot < 1024; slot++) {
            int location = header.getInt(slot * 4);
            if (location == 0) continue;
            count++;
            if (!validSectorBounds(bytes, location >>> 8, location & 0xff))
                throw new IOException("invalid rewritten chunk slot " + slot);
        }
        if (count != expectedChunks) throw new IOException("chunk count changed from " + expectedChunks + " to " + count);
    }

    private static byte[] decompress(int compression, byte[] payload) throws IOException {
        InputStream input = switch (compression) {
            case 1 -> new GZIPInputStream(new ByteArrayInputStream(payload));
            case 2 -> new InflaterInputStream(new ByteArrayInputStream(payload));
            case 3 -> new ByteArrayInputStream(payload);
            default -> throw new IOException("unsupported compression type " + compression);
        };
        try (input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > 64 * 1024 * 1024) throw new IOException("chunk is too large");
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    private static byte[] compress(int compression, byte[] bytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        OutputStream stream = compression == 1 ? new GZIPOutputStream(out) :
                compression == 2 ? new DeflaterOutputStream(out) : out;
        if (compression != 3) {
            try (stream) {
                stream.write(bytes);
            }
        } else {
            out.write(bytes);
        }
        return out.toByteArray();
    }

    private void printStatus(Path path) {
        long now = System.nanoTime();
        if (now - lastStatus < 60_000_000_000L) return;
        lastStatus = now;
        long seconds = Math.max(1, Duration.between(started, Instant.now()).toSeconds());
        LOGGER.info(() -> String.format(Locale.ROOT,
                "Status: regions=%d chunks=%d changed=%d failed=%d speed=%.1f chunks/s current=%s",
                regions, chunks, changed, failed, chunks / (double) seconds, path.getFileName()));
    }

    private record SlotResult(Entry entry, boolean unsafe, boolean changed) {}

    private record Entry(int compression, byte[] payload, int timestamp, byte[] rawSectors) {
            Entry(int compression, byte[] payload, int timestamp) {
                this(compression, payload, timestamp, null);
            }

        static Entry opaque(byte[] source, int offset, int sectors, int timestamp) {
                byte[] raw = Arrays.copyOfRange(source, offset * SECTOR, (offset + sectors) * SECTOR);
                return new Entry(0, new byte[0], timestamp, raw);
            }

            byte[] encoded() {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                out.write(compression);
                out.writeBytes(payload);
                return out.toByteArray();
            }
        }
}

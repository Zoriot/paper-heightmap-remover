package io.github.zoriot.heightmapremover;

import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.logging.FileHandler;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;

public final class Main {
    private static final Logger LOGGER = Logger.getLogger(Main.class.getName());

    private Main() {}

    public static void main(String[] args) {
        try {
            run(args);
        } catch (Exception e) {
            LOGGER.log(Level.SEVERE, "ERROR: " + e.getMessage(), e);
            System.exit(1);
        }
    }

    private static void run(String[] args) throws IOException {
        boolean dryRun = false;
        boolean backup = false;
        boolean waitForStop = isPterodactyl();
        Path serverRoot = Paths.get(".").toAbsolutePath().normalize();
        Path world = null;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--dry-run" -> dryRun = true;
                case "--backup" -> backup = true;
                case "--wait-for-stop" -> waitForStop = true;
                case "--world" -> {
                    if (++i >= args.length) throw new IllegalArgumentException("--world requires a path");
                    world = Paths.get(args[i]);
                }
                case "--help", "-h" -> {
                    printHelp();
                    return;
                }
                default -> {
                    if (args[i].startsWith("-")) throw new IllegalArgumentException("Unknown option: " + args[i]);
                    serverRoot = Paths.get(args[i]).toAbsolutePath().normalize();
                }
            }
        }
        if (world != null && !world.isAbsolute()) world = serverRoot.resolve(world).normalize();
        WorldDiscovery.World discovered = WorldDiscovery.discover(serverRoot, world);
        Handler fileHandler = configureFileLogging(discovered.root());
        LOGGER.info("World: " + discovered.root() + System.lineSeparator()
                + "Regions: " + discovered.regions().size() + System.lineSeparator()
                + "Mode: " + (dryRun ? "DRY RUN (no writes)" : "APPLY") + System.lineSeparator()
                + "Backups: " + (backup ? "enabled" : "disabled"));
        if (!dryRun) LOGGER.warning("Applying changes; ensure Paper is fully stopped.");

        try {
            try (SessionLock sessionLock = SessionLock.acquire(discovered.root())) {
                Path backupRoot = discovered.root().resolve(".heightmap-remover-backups")
                        .resolve(Long.toString(System.currentTimeMillis()));
                RegionProcessor processor = new RegionProcessor(
                        new RegionProcessor.Options(!dryRun, backup, backupRoot));
                Runtime.getRuntime().addShutdownHook(new Thread(processor::cancel));
                CountDownLatch stopLatch = new CountDownLatch(waitForStop ? 1 : 0);
                Thread stopListener = waitForStop ? startStopListener(processor, stopLatch) : null;
                Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                    processor.cancel();
                    stopLatch.countDown();
                }));
                RegionProcessor.Summary summary = processor.process(discovered.regions(), discovered.root());
                printSummary(summary);
                if (waitForStop) {
                    LOGGER.info("Processing complete. Waiting for Pterodactyl stop signal.");
                    awaitStop(stopLatch);
                    if (stopListener != null) stopListener.interrupt();
                }
            }
        } finally {
            fileHandler.close();
        }
    }

    private static Handler configureFileLogging(Path worldRoot) throws IOException {
        Path logFile = worldRoot.resolve(".heightmap-remover.log");
        Files.createDirectories(worldRoot);
        FileHandler handler = new FileHandler(logFile.toString(), true);
        handler.setFormatter(new SimpleFormatter());
        Logger rootLogger = Logger.getLogger("");
        rootLogger.addHandler(handler);
        LOGGER.info("Log file: " + logFile.toAbsolutePath().normalize());
        return handler;
    }

    private static boolean isPterodactyl() {
        return System.getenv("P_SERVER_UUID") != null
                || System.getenv("PTERODACTYL") != null;
    }

    private static Thread startStopListener(RegionProcessor processor, CountDownLatch stopLatch) {
        Thread thread = new Thread(() -> {
            try (var reader = new java.io.BufferedReader(new java.io.InputStreamReader(System.in))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String command = line.trim();
                    if (command.equalsIgnoreCase("stop")
                            || command.equalsIgnoreCase("exit")
                            || command.equalsIgnoreCase("quit")) {
                        processor.cancel();
                        stopLatch.countDown();
                        return;
                    }
                }
            } catch (IOException | RuntimeException ignored) {
                stopLatch.countDown();
            }
        }, "heightmap-remover-stop-listener");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private static void awaitStop(CountDownLatch stopLatch) {
        try {
            stopLatch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void printSummary(RegionProcessor.Summary summary) {
        double seconds = Math.max(0.001, summary.elapsed().toNanos() / 1_000_000_000.0);
        LOGGER.info(() -> String.format(Locale.ROOT,
                "Complete: regions=%d chunks=%d changed=%d unchanged=%d repaired=%d failed=%d heightmaps=%d speed=%.1f chunks/s elapsed=%s bytes=%d -> %d",
                summary.regions(), summary.chunks(), summary.changed(), summary.unchanged(),
                summary.repaired(), summary.failed(), summary.heightmaps(), summary.chunks() / seconds,
                formatDuration(summary.elapsed()), summary.bytesBefore(), summary.bytesAfter()));
    }

    private static String formatDuration(Duration duration) {
        return "%02d:%02d:%02d".formatted(duration.toHours(), duration.toMinutesPart(), duration.toSecondsPart());
    }

    private static void printHelp() {
        LOGGER.info("""
                Paper Heightmap Remover
                Usage: java -jar paper-heightmap-remover.jar [server-directory] [options]
                  --world <path>  process an explicit world directory
                  --dry-run       scan and report without writing region files
                  --backup        save originals in a timestamped backup directory
                  --wait-for-stop stay running until stop/exit/quit or SIGTERM (Pterodactyl auto-enabled)
                  --help          show this help
                """);
    }
}

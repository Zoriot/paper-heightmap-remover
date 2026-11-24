package io.github.zoriot.heightmapremover;

import java.io.IOException;
import java.nio.channels.*;
import java.nio.file.*;

final class SessionLock implements AutoCloseable {
    private final FileChannel channel;
    private final FileLock lock;

    private SessionLock(FileChannel channel, FileLock lock) {
        this.channel = channel;
        this.lock = lock;
    }

    static SessionLock acquire(Path world) throws IOException {
        Path path = world.resolve("session.lock");
        if (!Files.exists(path)) return new SessionLock(null, null);
        FileChannel channel = FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE);
        try {
            FileLock lock = channel.tryLock();
            if (lock == null) throw new IOException("World session.lock is held by another process: " + path);
            return new SessionLock(channel, lock);
        } catch (OverlappingFileLockException e) {
            channel.close();
            throw new IOException("World session.lock is held by another process: " + path, e);
        } catch (IOException e) {
            channel.close();
            throw e;
        }
    }

    @Override
    public void close() throws IOException {
        if (lock != null) lock.release();
        if (channel != null) channel.close();
    }
}

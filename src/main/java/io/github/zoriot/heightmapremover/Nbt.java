package io.github.zoriot.heightmapremover;

import io.github.ensgijs.nbt.io.BigEndianNbtInputStream;
import io.github.ensgijs.nbt.io.BigEndianNbtOutputStream;
import io.github.ensgijs.nbt.io.NamedTag;
import io.github.ensgijs.nbt.tag.CompoundTag;
import io.github.ensgijs.nbt.tag.Tag;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

final class Nbt {
    private static final int MAX_DEPTH = Tag.DEFAULT_MAX_DEPTH;

    private Nbt() {}

    static NamedTag read(byte[] bytes) throws IOException {
        try (BigEndianNbtInputStream input = new BigEndianNbtInputStream(new ByteArrayInputStream(bytes))) {
            return input.readTag(MAX_DEPTH);
        }
    }

    static byte[] write(NamedTag root) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (BigEndianNbtOutputStream output = new BigEndianNbtOutputStream(bytes, false)) {
            output.writeTag(root, MAX_DEPTH);
        }
        return bytes.toByteArray();
    }

    static boolean removeHeightmaps(NamedTag root) {
        if (!(root.getTag() instanceof CompoundTag compound)) {
            return false;
        }
        boolean removed = compound.remove("Heightmaps") != null;
        CompoundTag level = compound.getCompoundTag("Level");
        return removed || level != null && level.remove("Heightmaps") != null;
    }
}

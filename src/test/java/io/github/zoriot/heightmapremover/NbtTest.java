package io.github.zoriot.heightmapremover;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NbtTest {
    @Test
    void removesRootHeightmapsAndPreservesOtherTags() throws Exception {
        var root = new io.github.ensgijs.nbt.tag.CompoundTag();
        root.put("Heightmaps", new io.github.ensgijs.nbt.tag.CompoundTag());
        root.putInt("Data", 42);
        var tag = new io.github.ensgijs.nbt.io.NamedTag("", root);

        assertTrue(Nbt.removeHeightmaps(tag));
        assertFalse(root.containsKey("Heightmaps"));
        assertEquals(42, root.getInt("Data"));
        assertNotNull(Nbt.read(Nbt.write(tag)));
    }
}

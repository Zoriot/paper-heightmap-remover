package io.github.zoriot.heightmapremover;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RegionProcessorTest {
    @Test
    void repairsOnlyUnsafeLocationSlot() {
        byte[] region = new byte[8192];
        ByteBuffer header = ByteBuffer.wrap(region).order(ByteOrder.BIG_ENDIAN);
        header.putInt(641 * 4, (1052 << 8) | 2);
        header.putInt(4096 + 641 * 4, 123);
        header.putInt(10 * 4, (3 << 8) | 1);

        byte[] repaired = RegionProcessor.repairRegionSource(region, List.of(641));

        ByteBuffer result = ByteBuffer.wrap(repaired).order(ByteOrder.BIG_ENDIAN);
        assertEquals(0, result.getInt(641 * 4));
        assertEquals(0, result.getInt(4096 + 641 * 4));
        assertEquals((3 << 8) | 1, result.getInt(10 * 4));
    }
}

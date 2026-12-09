/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lod.dh;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class DistantHorizonsAtlasTest {

    @Test
    void snapshotsAreIncrementalAndCanReplayEveryRetainedTile() {
        DistantHorizonsAtlas atlas = new DistantHorizonsAtlas();
        atlas.tryCreateOrResize(DistantHorizonsAtlas.TILES_PER_ROW * DistantHorizonsAtlas.TILE_SIZE, 256);
        byte[] first = tile((byte) 11);
        byte[] second = tile((byte) 29);

        atlas.beforeWriteToTexture();
        atlas.writeToTexture(ByteBuffer.wrap(first), 2 * DistantHorizonsAtlas.TILE_SIZE,
                DistantHorizonsAtlas.TILE_SIZE, DistantHorizonsAtlas.TILE_SIZE, DistantHorizonsAtlas.TILE_SIZE);
        atlas.afterWriteToTexture();
        DistantHorizonsAtlas.Snapshot initial = atlas.snapshotAfter(0);

        assertEquals(1, initial.generation());
        assertEquals(1, initial.tiles().size());
        assertEquals(258, initial.tiles().getFirst().id());
        assertArrayEquals(first, initial.tiles().getFirst().rgba());
        assertNull(atlas.snapshotAfter(initial.generation()));

        atlas.beforeWriteToTexture();
        atlas.writeToTexture(ByteBuffer.wrap(second), 3 * DistantHorizonsAtlas.TILE_SIZE,
                DistantHorizonsAtlas.TILE_SIZE, DistantHorizonsAtlas.TILE_SIZE, DistantHorizonsAtlas.TILE_SIZE);
        atlas.afterWriteToTexture();
        DistantHorizonsAtlas.Snapshot incremental = atlas.snapshotAfter(initial.generation());
        assertEquals(1, incremental.tiles().size());
        assertEquals(259, incremental.tiles().getFirst().id());

        DistantHorizonsAtlas.Snapshot replay = atlas.snapshotAfter(0);
        assertEquals(2, replay.tiles().size());
        assertArrayEquals(first, replay.tiles().getFirst().rgba());
        assertArrayEquals(second, replay.tiles().get(1).rgba());
    }

    private static byte[] tile(byte value) {
        byte[] bytes = new byte[DistantHorizonsAtlas.TILE_BYTES];
        java.util.Arrays.fill(bytes, value);
        return bytes;
    }
}

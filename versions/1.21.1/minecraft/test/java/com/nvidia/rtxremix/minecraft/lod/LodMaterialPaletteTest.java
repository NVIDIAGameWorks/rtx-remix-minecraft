/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lod;

import com.nvidia.rtxremix.TextureBatchEntry;
import com.nvidia.rtxremix.TexturePatch;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LodMaterialPaletteTest {

    @Test
    void ratioRgbIsPrecombinedWhileBoxAlphaStaysOpaque() {
        byte[] pixel = {(byte) 255, 0, (byte) 128, (byte) 128};

        LodMaterialPalette.prepareRatioTexture(pixel, false);

        assertEquals(192, pixel[0] & 0xFF);
        assertEquals(64, pixel[1] & 0xFF);
        assertEquals(128, pixel[2] & 0xFF);
        assertEquals(255, pixel[3] & 0xFF);
    }

    @Test
    void cutoutAlphaOnlyDiscardsFullyClearModelPixels() {
        byte[] pixels = {
                (byte) 128, (byte) 128, (byte) 128, 0,
                (byte) 128, (byte) 128, (byte) 128, 1
        };

        LodMaterialPalette.prepareRatioTexture(pixels, true);

        assertEquals(0, pixels[3] & 0xFF);
        assertEquals(255, pixels[7] & 0xFF);
    }

    @Test
    void untexturedTileIsNeutralUnderTheSharedTwoTimesAlbedoScale() {
        byte[] pixel = {0, 0, 0, 0};

        LodMaterialPalette.makeUntextured(pixel);

        assertEquals(128, pixel[0] & 0xFF);
        assertEquals(128, pixel[1] & 0xFF);
        assertEquals(128, pixel[2] & 0xFF);
        assertEquals(255, pixel[3] & 0xFF);
    }

    @Test
    void atlasUpdatesKeepDistantDirtyRegionsOutOfTheSameMipRegenerationEntry() {
        TexturePatch[] ordinary = {
                patch(0, 0),
                patch(16, 0),
                patch(4096 - 16, 0),
                patch(0, 16)
        };
        TexturePatch[] cutout = {
                patch(0, 0),
                patch(16, 0),
                patch(4096 - 16, 0),
                patch(0, 16)
        };

        TextureBatchEntry[] entries =
                LodMaterialPalette.batchEntries(1, ordinary, 2, cutout);

        assertEquals(6, entries.length);
        assertEquals(2, entries[0].patches.length);
        assertEquals(1, entries[1].patches.length);
        assertEquals(1, entries[2].patches.length);
        assertEquals(2, entries[3].patches.length);
        assertEquals(1, entries[4].patches.length);
        assertEquals(1, entries[5].patches.length);
    }

    private static TexturePatch patch(int x, int y) {
        TexturePatch patch = new TexturePatch();
        patch.dstX = x;
        patch.dstY = y;
        patch.width = 16;
        patch.height = 16;
        return patch;
    }
}

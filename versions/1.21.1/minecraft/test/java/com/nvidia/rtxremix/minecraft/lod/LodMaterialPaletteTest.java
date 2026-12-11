/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lod;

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
}

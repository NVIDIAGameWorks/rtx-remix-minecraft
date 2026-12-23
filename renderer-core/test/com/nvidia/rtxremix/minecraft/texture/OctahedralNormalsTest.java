/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import org.junit.jupiter.api.Test;

/**
 * Expected bytes are worked by hand from the runtime's own conversion of a DirectX normal map: decode each channel
 * as c / 255 * 2 - 1, negate y, then u = (x + y) / s and v = (x - y) / s with s = |x| + |y| + max(z, 0), each stored
 * as floor((t * 0.5 + 0.5) * 255 + 0.5).
 */
class OctahedralNormalsTest {
    private static byte[] encode(int r, int g, int b) {
        return OctahedralNormals.fromDirectX(new byte[] {(byte) r, (byte) g, (byte) b, (byte) 255}, 1);
    }

    private static byte[] rg(int r, int g) {
        return new byte[] {(byte) r, (byte) g};
    }

    @Test
    void aFlatNormalSitsAtTheCentre() {
        assertArrayEquals(rg(128, 128), encode(128, 128, 255));
    }

    @Test
    void aNormalLeaningAlongXMovesBothCoordinatesTogether() {
        // x = 1, y = -0.0039, z = 1: u = 0.4971, v = 0.5010.
        assertArrayEquals(rg(191, 191), encode(255, 128, 255));
    }

    @Test
    void directXGreenPointsDownSoItIsNegated() {
        // x = 0.0039, y = 1 after negation, z = 0.0039: u = 0.9961, v = -0.9883.
        assertArrayEquals(rg(255, 1), encode(128, 0, 128));
    }

    @Test
    void aNormalBelowTheSurfaceIsEncodedAsIfItLayInIt() {
        // x = 0.0039, y = -0.0039, z = -1 clamps to 0: u = 0, v = 1.
        assertArrayEquals(rg(128, 255), encode(128, 128, 0));
    }

    @Test
    void everyPixelIsEncodedInOrder() {
        byte[] rgba = {(byte) 128, (byte) 128, (byte) 255, 0, (byte) 128, 0, (byte) 128, 0};
        assertArrayEquals(new byte[] {(byte) 128, (byte) 128, (byte) 255, 1}, OctahedralNormals.fromDirectX(rgba, 2));
    }
}

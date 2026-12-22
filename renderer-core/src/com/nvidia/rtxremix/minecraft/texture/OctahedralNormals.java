/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

/**
 * Encodes a tangent-space normal map in the two-channel hemisphere octahedral form the runtime's materials read.
 *
 * <p>The runtime does this conversion itself for a texture uploaded as a DirectX normal map, and then refuses to
 * overwrite that texture. Encoding here, with the same arithmetic, gives a texture the runtime stores as uploaded
 * and lets a resource reload overwrite.
 */
final class OctahedralNormals {
    private OctahedralNormals() {
    }

    /**
     * @param rgba DirectX normal map, four bytes per pixel; alpha is ignored
     * @return two bytes per pixel, for {@code RG8_UNORM} with purpose {@code NORMAL_OTH}
     */
    static byte[] fromDirectX(byte[] rgba, int pixelCount) {
        byte[] encoded = new byte[pixelCount * 2];
        for (int pixel = 0; pixel < pixelCount; pixel++) {
            float x = ((rgba[pixel * 4] & 0xFF) / 255.0f) * 2.0f - 1.0f;
            // DirectX green points down the texture.
            float y = -(((rgba[pixel * 4 + 1] & 0xFF) / 255.0f) * 2.0f - 1.0f);
            float z = ((rgba[pixel * 4 + 2] & 0xFF) / 255.0f) * 2.0f - 1.0f;

            float sum = Math.abs(x) + Math.abs(y) + Math.max(z, 0.0f);
            float u = 0.0f;
            float v = 0.0f;
            if (sum != 0.0f) {
                // Summing before dividing keeps rounding from pushing a coordinate outside [0, 1].
                u = (x + y) / sum;
                v = (x - y) / sum;
            }
            encoded[pixel * 2] = unorm8(u * 0.5f + 0.5f);
            encoded[pixel * 2 + 1] = unorm8(v * 0.5f + 0.5f);
        }
        return encoded;
    }

    private static byte unorm8(float value) {
        return (byte) ((int) Math.floor(value * 255.0f + 0.5f) & 0xFF);
    }
}

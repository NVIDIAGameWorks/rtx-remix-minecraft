/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix;

/**
 * Image formats for texture creation, texture patches and the interop images.
 * Each value equals the matching {@code VkFormat} value, as {@code remixapi_ImageFormat} does.
 */
public final class TextureFormat {
    /** RGBA 8-bit per channel, linear color space */
    public static final int RGBA8_UNORM = 37;
    
    /** RGBA 8-bit per channel, sRGB color space (gamma corrected) */
    public static final int RGBA8_SRGB = 43;
    
    /** BGRA 8-bit per channel, linear color space */
    public static final int BGRA8_UNORM = 44;
    
    /** BGRA 8-bit per channel, sRGB color space (gamma corrected) */
    public static final int BGRA8_SRGB = 50;

    /** Single channel 8-bit (roughness, metallic, height) */
    public static final int R8_UNORM = 9;

    /** Two channel 8-bit (normal XY) */
    public static final int RG8_UNORM = 16;

    /** RGBA 16-bit half-float (HDR) */
    public static final int RGBA16_SFLOAT = 97;

    /** RGBA 32-bit float (HDR full precision) */
    public static final int RGBA32_SFLOAT = 109;

    /** Single-channel 32-bit float */
    public static final int R32_SFLOAT = 100;

    private TextureFormat() {}
}

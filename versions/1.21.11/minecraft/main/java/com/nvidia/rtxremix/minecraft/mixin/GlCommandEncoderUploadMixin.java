/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.mojang.blaze3d.opengl.GlCommandEncoder;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.textures.GpuTexture;
import com.nvidia.rtxremix.minecraft.texture.GlyphPageMirror;
import java.nio.ByteBuffer;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Copies a glyph's pixels into its {@link GlyphPageMirror} as they are written to the
 * page texture. Every texture write passes through here; only one made inside the
 * upload scope {@code GlyphAtlasTextureMixin} opens is a glyph. A bitmap glyph is a
 * rectangle of its provider's sheet, so the image write carries a source offset.
 */
@Mixin(GlCommandEncoder.class)
public abstract class GlCommandEncoderUploadMixin {

    @Inject(
            method = "writeToTexture(Lcom/mojang/blaze3d/textures/GpuTexture;Lcom/mojang/blaze3d/platform/NativeImage;IIIIIIII)V",
            at = @At("HEAD"))
    private void rtxremix$mirrorGlyphImage(GpuTexture destination, NativeImage source, int mipLevel,
                                           int depthOrLayer, int destX, int destY, int width, int height,
                                           int sourceX, int sourceY, CallbackInfo ci) {
        GlyphPageMirror page = GlyphPageMirror.uploadTarget();
        if (page == null || mipLevel != 0 || width <= 0 || height <= 0) {
            return;
        }
        int channels = source.format().components();
        int rowPitch = source.getWidth() * channels;
        long first = source.getPointer() + (long) sourceY * rowPitch + (long) sourceX * channels;
        // The rows stride the whole image; the buffer spans only the bytes the write
        // touches, from its first pixel to the end of its last row.
        int span = (height - 1) * rowPitch + width * channels;
        page.blit(destX, destY, width, height, channels, MemoryUtil.memByteBuffer(first, span), rowPitch);
    }

    @Inject(
            method = "writeToTexture(Lcom/mojang/blaze3d/textures/GpuTexture;Ljava/nio/ByteBuffer;Lcom/mojang/blaze3d/platform/NativeImage$Format;IIIIII)V",
            at = @At("HEAD"))
    private void rtxremix$mirrorGlyphBytes(GpuTexture destination, ByteBuffer source, NativeImage.Format format,
                                           int mipLevel, int depthOrLayer, int destX, int destY, int width,
                                           int height, CallbackInfo ci) {
        GlyphPageMirror page = GlyphPageMirror.uploadTarget();
        if (page == null || mipLevel != 0 || width <= 0 || height <= 0) {
            return;
        }
        int channels = format.components();
        page.blit(destX, destY, width, height, channels, source, width * channels);
    }
}

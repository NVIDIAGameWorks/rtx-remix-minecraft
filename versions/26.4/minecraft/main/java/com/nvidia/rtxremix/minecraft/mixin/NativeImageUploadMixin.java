/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.nvidia.rtxremix.minecraft.texture.DynamicTextureCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Reports every image written to a GPU texture to {@link DynamicTextureCache}, which keeps
 * the pixels of registered dynamic textures: maps, skins, capes and paletted armour trims.
 */
@Mixin(NativeImage.class)
public class NativeImageUploadMixin {

    @Inject(
            method = "writeToGpuTexture(Lcom/mojang/renderpearl/api/commands/CommandEncoder;Lcom/mojang/renderpearl/api/textures/GpuTexture;IIII)V",
            at = @At("HEAD"))
    private void rtxremix$onUpload(CommandEncoder encoder, GpuTexture destination, int mipLevel,
                                   int depthOrLayer, int destX, int destY, CallbackInfo ci) {
        if (mipLevel == 0 && depthOrLayer == 0) {
            DynamicTextureCache.onUpload(destination, (NativeImage) (Object) this, destX, destY);
        }
    }
}

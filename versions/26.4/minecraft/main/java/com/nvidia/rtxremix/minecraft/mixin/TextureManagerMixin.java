/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.texture.DynamicTextureCache;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.renderer.texture.TextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Tells {@link DynamicTextureCache} which id a dynamic texture is registered under.
 *
 * <p>An {@link ExternalTextureProvider} hands out a texture its owner made and keeps, which
 * is how maps, skins, capes and paletted textures are registered. The other providers load
 * from the resource manager, where the submitter reads the file itself.
 */
@Mixin(TextureManager.class)
public class TextureManagerMixin {

    @Inject(method = "registerProvider", at = @At("HEAD"))
    private void rtxremix$onRegisterProvider(Identifier id, TextureProvider<?, ?> provider, CallbackInfo ci) {
        if (provider instanceof ExternalTextureProvider external
                && external.handle instanceof TextureResources resources) {
            DynamicTextureCache.onRegisterTexture(id, resources.texture());
        }
    }
}

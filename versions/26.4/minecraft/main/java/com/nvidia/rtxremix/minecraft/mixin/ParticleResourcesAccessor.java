/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.ParticleResources;
import net.minecraft.resources.ResourceKey;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

@Mixin(ParticleResources.class)
public interface ParticleResourcesAccessor {
    /**
     * Sprite providers keyed by particle provider, which has its particle type's id. The value class is package
     * private in vanilla, so callers read it through the public
     * {@code SpriteSet} interface it implements.
     */
    @Accessor("SPRITE_SETS")
    static Map<ResourceKey<ParticleProvider<?>>, ?> getSpriteAwareFactories() {
        throw new AssertionError();
    }
}

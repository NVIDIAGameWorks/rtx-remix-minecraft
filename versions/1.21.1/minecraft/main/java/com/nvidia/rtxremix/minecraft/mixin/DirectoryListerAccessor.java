/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import net.minecraft.client.renderer.texture.atlas.sources.DirectoryLister;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 1.21.1's {@link DirectoryLister} keeps its folder and prefix in private fields and exposes no accessors.
 *
 * <p>A mixin accessor is used instead of reflection because the accessor's target name is remapped with the rest
 * of the mixin, so it resolves on Fabric's intermediary names as well as Mojang's names.
 */
@Mixin(DirectoryLister.class)
public interface DirectoryListerAccessor {
    @Accessor("sourcePath")
    String rtxremix$getSourcePath();

    @Accessor("idPrefix")
    String rtxremix$getIdPrefix();
}

/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.texture.LabPBRSidecarFilter;
import net.minecraft.client.renderer.texture.atlas.SpriteSource;
import net.minecraft.client.renderer.texture.atlas.SpriteSourceList;
import net.minecraft.client.renderer.texture.atlas.sources.DirectoryLister;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import java.util.ArrayList;
import java.util.List;

@Mixin(SpriteSourceList.class)
public abstract class SpriteSourceListMixin {

    /** Sources run in order, so the filter goes after every source the packs define for the atlas. */
    @ModifyArg(method = "load", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/texture/atlas/SpriteSourceList;<init>(Ljava/util/List;)V"))
    private static List<SpriteSource> rtxremix$keepSidecarsOutOfAtlas(List<SpriteSource> sources) {
        List<LabPBRSidecarFilter.DirectorySource> directories = new ArrayList<>();
        for (SpriteSource source : sources) {
            if (source instanceof DirectoryLister directory) {
                DirectoryListerAccessor accessor = (DirectoryListerAccessor) directory;
                directories.add(new LabPBRSidecarFilter.DirectorySource(
                        accessor.rtxremix$getSourcePath(), accessor.rtxremix$getIdPrefix()));
            }
        }
        List<SpriteSource> result = new ArrayList<>(sources);
        result.add(new LabPBRSidecarFilter(directories));
        return result;
    }
}

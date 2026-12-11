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
                String sourcePath = rtxremix$directoryField(directory, "sourcePath");
                String idPrefix = rtxremix$directoryField(directory, "idPrefix");
                if (sourcePath != null && idPrefix != null) {
                    directories.add(new LabPBRSidecarFilter.DirectorySource(sourcePath, idPrefix));
                }
            }
        }
        List<SpriteSource> result = new ArrayList<>(sources);
        result.add(new LabPBRSidecarFilter(directories));
        return result;
    }

    /**
     * 1.21.1's {@link DirectoryLister} keeps its folder and prefix in private fields and exposes no
     * accessors, so read them reflectively. A missing field yields no directory source and the filter
     * then keeps every suffixed sprite rather than dropping one it cannot resolve.
     */
    private static String rtxremix$directoryField(DirectoryLister directory, String name) {
        try {
            java.lang.reflect.Field field = DirectoryLister.class.getDeclaredField(name);
            field.setAccessible(true);
            return (String) field.get(directory);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }
}

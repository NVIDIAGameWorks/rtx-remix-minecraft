/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.terrain.capture.RegionSnapshotRelease;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Gives a rebuild task's region snapshot back to the storage pool once the
 * section build that read it has returned. The compile runs synchronously in
 * {@code doTask}; only the upload is deferred, and it no longer reads the region.
 *
 * <p>A task the dispatcher cancels before it runs never reaches {@code doTask};
 * its pooled arrays are left to the collector rather than released from
 * {@code cancel}, which could race a compile already reading them.</p>
 */
@Mixin(targets = "net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection$RebuildTask")
public abstract class RebuildTaskMixin {

    @Shadow
    @Final
    protected RenderSectionRegion region;

    @Inject(method = "doTask", at = @At("RETURN"))
    private void rtxremix$releaseRegion(
            SectionBufferBuilderPack buffers,
            CallbackInfoReturnable<CompletableFuture<SectionRenderDispatcher.SectionTaskResult>> cir) {
        ((RegionSnapshotRelease) region).rtxremix$release();
    }
}

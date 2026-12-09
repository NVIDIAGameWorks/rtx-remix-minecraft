/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lod.dh.mixin;

import com.nvidia.rtxremix.minecraft.lod.dh.DistantHorizonsCompat;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiVertexBufferWrapper;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodBufferContainer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;

/**
 * While Remix draws the world, Distant Horizons draws nothing, so its vertex
 * and index buffers would only hold video memory and cost the render thread
 * their uploads: the upload completes at once without them, and the section
 * still counts as uploaded for Distant Horizons' detail swaps. Handing the
 * world back rebuilds every section with real buffers.
 */
@Mixin(value = LodBufferContainer.class, remap = false)
abstract class LodBufferContainerMixin {

    @Inject(method = "uploadBuffersAsync", at = @At("HEAD"), cancellable = true)
    private static void rtxremix$skipUpload(CompletableFuture<LodBufferContainer> future,
                                            IDhApiVertexBufferWrapper[] wrappers,
                                            ArrayList<ByteBuffer> vertexBuffers,
                                            ArrayList<ByteBuffer> indexBuffers,
                                            int bytesPerVertex,
                                            CallbackInfoReturnable<CompletableFuture<Void>> cir) {
        if (DistantHorizonsCompat.suppressed()) cir.setReturnValue(CompletableFuture.completedFuture(null));
    }
}

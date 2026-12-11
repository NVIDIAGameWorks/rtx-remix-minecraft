/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lod.dh;

import com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainVertexFormat;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiVertexBufferWrapper;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodBufferContainer;
import com.seibel.distanthorizons.core.render.QuadTree.LodRenderSection;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class DistantHorizonsContractTest {

    @Test
    void bridgeMixinsMatchTheDh34WorkerMethods() throws ReflectiveOperationException {
        assertNotNull(LodRenderSection.class.getDeclaredMethod("uploadRenderDataToGpuAsync"));
        assertNotNull(LodRenderSection.class.getDeclaredMethod("uploadToGpuAsync",
                CompletableFuture.class, ArrayList.class, ArrayList.class, ArrayList.class,
                EDhApiTerrainVertexFormat.class));
        assertNotNull(LodBufferContainer.class.getDeclaredMethod("uploadBuffersAsync",
                CompletableFuture.class, IDhApiVertexBufferWrapper[].class,
                ArrayList.class, ArrayList.class, int.class));
    }

    @Test
    void detailedTerrainFormatHasTheExpectedStride() {
        assertEquals(24,
                EDhApiTerrainVertexFormat.POS_META_COLOR_MATERIAL_NORMAL_TEXTURE_OFFSET.bytesPerVertex);
    }
}

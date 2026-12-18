/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core.terrain;

import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.minecraft.asset.RemixMaterial;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertSame;

class TerrainMaterialSetTest {

    private final RemixMaterial water = new RemixMaterial((MaterialInfo) null);
    private final RemixMaterial stillWater = new RemixMaterial((MaterialInfo) null);
    private final RemixMaterial atlas = new RemixMaterial((MaterialInfo) null);

    private final TerrainMaterialSet materials = new TerrainMaterialSet() {
        @Override
        public RemixMaterial atlasMaterial(int layerType) {
            return atlas;
        }

        @Override
        public RemixMaterial atlasSssMaterial(int layerType) {
            return atlas;
        }

        @Override
        public RemixMaterial waterMaterial() {
            return water;
        }

        @Override
        public RemixMaterial stillWaterMaterial() {
            return stillWater;
        }
    };

    @Test
    void stillWaterTakesTheMaterialWithoutWaveNormals() {
        // A cauldron's water must not ripple like open water.
        assertSame(stillWater, materials.materialForBucket(TerrainMaterialSet.STILL_WATER_BUCKET));
        assertSame(water, materials.materialForBucket("water"));
        assertSame(atlas, materials.materialForBucket("translucent"));
    }
}

/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lod;

import com.nvidia.rtxremix.minecraft.asset.RemixMaterial;

/** Resolves one DH block-ratio tile to the retained Remix material that owns it. */
@FunctionalInterface
interface LodMaterialResolver {
    RemixMaterial material(int tileId, boolean translucent, boolean cutout);

    default boolean hasMaterial(int tileId) {
        return material(tileId, false, false) != null;
    }
}

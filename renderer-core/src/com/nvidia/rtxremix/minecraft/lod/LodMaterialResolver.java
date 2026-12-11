/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lod;

import com.nvidia.rtxremix.minecraft.asset.RemixMaterial;

/** Resolves DH ratio-atlas state retained by Remix. */
interface LodMaterialResolver {
    RemixMaterial material(boolean translucent, boolean cutout);

    boolean hasMaterial(int tileId);

    LodAtlasLayout layout();
}

/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric;

import com.nvidia.rtxremix.minecraft.entity.RemixSubmitCollector;
import com.nvidia.rtxremix.minecraft.entity.RemixVertexConsumerProvider;

/** The capture collector; Fabric API adds no submit method to vanilla's collector on 1.21.11. */
final class FabricSubmitCollector extends RemixSubmitCollector {
    FabricSubmitCollector(RemixVertexConsumerProvider provider) {
        super(provider);
    }
}

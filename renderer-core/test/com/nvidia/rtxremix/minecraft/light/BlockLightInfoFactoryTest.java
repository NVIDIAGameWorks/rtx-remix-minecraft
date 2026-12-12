/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.light;

import com.nvidia.rtxremix.ErrorCode;
import com.nvidia.rtxremix.Float3D;
import com.nvidia.rtxremix.minecraft.RenderOrigin;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BlockLightInfoFactoryTest {

    @Test
    void aFarBlockLightIsSubmittedRelativeToTheRenderOriginWithItsSubBlockOffset() {
        RenderOrigin origin = new RenderOrigin((ox, oy, oz) -> ErrorCode.SUCCESS);
        // The origin snaps to (30,000,128, 512, -30,000,128).
        origin.update(new Object(), 30_000_000.0, 300.0, -30_000_000.0);
        LightEntry torch = LightEntry.sphere(null, 14, 0,
                30_000_016.5, 64.75, -30_000_016.5,
                0.1f, null, null, LightEntry.defaultVolumetricRadianceScale());

        Float3D position = BlockLightInfoFactory.build(torch, origin, 1f, 1f, 1f)
                .sphereExt.position;

        assertEquals(-111.5f, position.x);
        assertEquals(-447.25f, position.y);
        assertEquals(111.5f, position.z);
    }
}

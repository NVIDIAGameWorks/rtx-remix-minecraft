/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.minecraft.RenderOrigin;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RemixFirstPersonPassTest {

    private static final double VIEW_DISTANCE = 12 * 16;
    /** A million blocks out, where a float steps by 6 cm. */
    private static final Vec3 FAR_CAMERA = new Vec3(1_000_000.3, 70.2, -1_000_000.3);
    private static final double PRECISION = 1.0e-4;

    private static RenderOrigin originAt(Vec3 camera) {
        RenderOrigin origin = new RenderOrigin();
        origin.update(new Object(), camera.x, camera.y, camera.z, VIEW_DISTANCE);
        return origin;
    }

    @Test
    void blockAtlasComparisonUsesLoaderNeutralTextureIdentity() {
        assertTrue(RemixFirstPersonPass.isBlockAtlasTexture(
                EntityTextureKey.of("minecraft", "textures/atlas/blocks.png")));
        assertTrue(RemixFirstPersonPass.isBlockAtlasTexture(
                new EntityTextureKey(
                        "minecraft", "textures/atlas/blocks.png", new Object())));
        assertFalse(RemixFirstPersonPass.isBlockAtlasTexture(
                EntityTextureKey.of("minecraft", "textures/entity/player/wide/steve.png")));
    }

    @Test
    void cameraRootIsRelativeToTheRenderOrigin() {
        RenderOrigin origin = originAt(FAR_CAMERA);
        Transform cameraToWorld = new Transform();
        RemixFirstPersonPass.setCameraToWorld(FAR_CAMERA, 0.0f, 0.0f, origin, cameraToWorld);

        assertEquals(FAR_CAMERA.x, origin.x() + cameraToWorld.get(0, 3), PRECISION);
        assertEquals(FAR_CAMERA.y, origin.y() + cameraToWorld.get(1, 3), PRECISION);
        assertEquals(FAR_CAMERA.z, origin.z() + cameraToWorld.get(2, 3), PRECISION);
    }

    @Test
    void heldLightAnchorIsReturnedInWorldCoordinatesAtFullPrecision() {
        RenderOrigin origin = originAt(FAR_CAMERA);
        Transform cameraToWorld = new Transform();
        RemixFirstPersonPass.setCameraToWorld(FAR_CAMERA, 0.0f, 0.0f, origin, cameraToWorld);

        // Camera space looks down -Z, and a yaw of 0 faces +Z.
        Vec3 anchor = RemixFirstPersonPass.transformPoint(cameraToWorld, origin, 0.0f, 0.0f, -1.0f);

        assertEquals(FAR_CAMERA.x, anchor.x, PRECISION);
        assertEquals(FAR_CAMERA.y, anchor.y, PRECISION);
        assertEquals(FAR_CAMERA.z + 1.0, anchor.z, PRECISION);
    }
}

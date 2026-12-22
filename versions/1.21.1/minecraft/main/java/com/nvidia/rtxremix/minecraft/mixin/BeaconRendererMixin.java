/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.entity.BeaconBeamSpin;
import net.minecraft.client.renderer.blockentity.BeaconRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(BeaconRenderer.class)
public abstract class BeaconRendererMixin {

    /**
     * Wraps the beam's clock after a whole turn rather than a quarter, see
     * {@link BeaconBeamSpin}. Unconditional: the beam draws the same either way.
     */
    @ModifyArg(
            method = "renderBeaconBeam(Lcom/mojang/blaze3d/vertex/PoseStack;"
                    + "Lnet/minecraft/client/renderer/MultiBufferSource;"
                    + "Lnet/minecraft/resources/ResourceLocation;FFJIIIFF)V",
            at = @At(value = "INVOKE", target = "Ljava/lang/Math;floorMod(JI)I"),
            index = 1)
    private static int rtxremix$wrapBeamClockAfterAWholeTurn(int vanillaPeriod) {
        return BeaconBeamSpin.PERIOD_TICKS;
    }
}

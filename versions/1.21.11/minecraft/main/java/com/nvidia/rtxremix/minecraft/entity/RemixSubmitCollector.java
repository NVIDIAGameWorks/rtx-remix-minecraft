/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.OrderedSubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.BlockStateModel;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.CameraRenderState;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;

/**
 * The submit-node collector Remix capture hands to vanilla renderers.
 *
 * <p>Vanilla does not draw while it walks entities, block entities and held
 * items: renderers record submit nodes, and feature renderers evaluate them
 * later in batches sorted by render type. Capture needs the opposite, one owner's
 * geometry at a time with clear begin and end, so this collector evaluates every
 * submit immediately, the way vanilla's feature renderers would, into the
 * capturing consumers of a {@link RemixVertexConsumerProvider}. Vanilla never
 * sees these submits, so a model is still evaluated exactly once.
 *
 * <p>Calling order is paint order, which keeps a banner's coplanar pattern
 * layers in their decal order without honouring {@link #order(int)}.
 *
 * <p>Not captured: shadows (Remix traces real ones), crumbling overlays (the
 * block damage pass draws the crack), particles drawn as submits, the
 * burning-entity flame, the lead and moving pistons' blocks.
 */
public abstract class RemixSubmitCollector implements SubmitNodeCollector {

    private static volatile Function<RemixVertexConsumerProvider, RemixSubmitCollector> factory;

    public static void installFactory(Function<RemixVertexConsumerProvider, RemixSubmitCollector> value) {
        factory = Objects.requireNonNull(value, "value");
    }

    public static RemixSubmitCollector create(RemixVertexConsumerProvider provider) {
        Function<RemixVertexConsumerProvider, RemixSubmitCollector> current = factory;
        if (current == null) {
            throw new IllegalStateException("The loader has not installed a submit collector");
        }
        return current.apply(provider);
    }

    private final RemixVertexConsumerProvider provider;
    private final MultiBufferSource buffers;
    // The capture's own stack type, so ModelPartMixin applies its pooled part transform.
    private final RecyclingMatrixStack modelPoseStack = new RecyclingMatrixStack();
    private final Matrix4f textPose = new Matrix4f();

    protected RemixSubmitCollector(RemixVertexConsumerProvider provider) {
        this.provider = provider;
        this.buffers = provider::getBuffer;
    }

    public RemixVertexConsumerProvider provider() {
        return provider;
    }

    @Override
    public OrderedSubmitNodeCollector order(int order) {
        return this;
    }

    @Override
    public void submitShadow(PoseStack poseStack, float radius, List<EntityRenderState.ShadowPiece> pieces) {
    }

    @Override
    public void submitNameTag(PoseStack poseStack, @Nullable Vec3 nameTagAttachment, int offset, Component name,
                              boolean seeThrough, int lightCoords, double distanceToCameraSq,
                              CameraRenderState camera) {
        if (nameTagAttachment == null) {
            return;
        }
        // NameTagFeatureRenderer.Storage.add; the see-through copy is drawn over the
        // whole scene and has no place in a traced one, so only the normal text is captured.
        Minecraft minecraft = Minecraft.getInstance();
        poseStack.pushPose();
        poseStack.translate(nameTagAttachment.x, nameTagAttachment.y + 0.5, nameTagAttachment.z);
        poseStack.mulPose(camera.orientation);
        poseStack.scale(0.025F, -0.025F, 0.025F);
        float x = -minecraft.font.width(name) / 2.0F;
        int light = seeThrough ? LightTexture.lightCoordsWithEmission(lightCoords, 2) : lightCoords;
        int color = seeThrough ? -1 : 0x80FFFFFF;
        textPose.set(poseStack.last().pose());
        minecraft.font.drawInBatch(name.getVisualOrderText(), x, offset, color, false, textPose, buffers,
                Font.DisplayMode.NORMAL, 0, light);
        poseStack.popPose();
    }

    @Override
    public void submitText(PoseStack poseStack, float x, float y, FormattedCharSequence string, boolean dropShadow,
                           Font.DisplayMode displayMode, int lightCoords, int color, int backgroundColor,
                           int outlineColor) {
        // TextFeatureRenderer.render; an outlined string (glowing sign text) is the
        // outline pass under the text itself.
        Font font = Minecraft.getInstance().font;
        textPose.set(poseStack.last().pose());
        if (outlineColor == 0) {
            font.drawInBatch(string, x, y, color, dropShadow, textPose, buffers, displayMode, 0, lightCoords);
        } else {
            font.drawInBatch8xOutline(string, x, y, color, outlineColor, textPose, buffers, lightCoords);
        }
    }

    @Override
    public void submitFlame(PoseStack poseStack, EntityRenderState renderState, Quaternionf rotation) {
    }

    @Override
    public void submitLeash(PoseStack poseStack, EntityRenderState.LeashState leashState) {
    }

    @Override
    public <S> void submitModel(Model<? super S> model, S state, PoseStack poseStack, RenderType renderType,
                                int lightCoords, int overlayCoords, int tintedColor,
                                @Nullable TextureAtlasSprite sprite, int outlineColor,
                                ModelFeatureRenderer.@Nullable CrumblingOverlay crumblingOverlay) {
        // ModelFeatureRenderer.renderModel, against the submit's own pose.
        VertexConsumer buffer = provider.getBuffer(renderType);
        if (sprite != null) {
            buffer = sprite.wrap(buffer);
        }
        modelPoseStack.last().set(poseStack.last());
        model.setupAnim(state);
        model.renderToBuffer(modelPoseStack, buffer, lightCoords, overlayCoords, tintedColor);
    }

    @Override
    public void submitModelPart(ModelPart modelPart, PoseStack poseStack, RenderType renderType, int lightCoords,
                                int overlayCoords, @Nullable TextureAtlasSprite sprite, boolean sheeted,
                                boolean hasFoil, int tintedColor,
                                ModelFeatureRenderer.@Nullable CrumblingOverlay crumblingOverlay,
                                int outlineColor) {
        // ModelPartFeatureRenderer.render.
        VertexConsumer buffer = hasFoil
                ? ItemRenderer.getFoilBuffer(buffers, renderType, sheeted, true)
                : provider.getBuffer(renderType);
        if (sprite != null) {
            buffer = sprite.wrap(buffer);
        }
        modelPoseStack.last().set(poseStack.last());
        modelPart.render(modelPoseStack, buffer, lightCoords, overlayCoords, tintedColor);
    }

    @Override
    public void submitBlock(PoseStack poseStack, BlockState state, int lightCoords, int overlayCoords,
                            int outlineColor) {
        Minecraft.getInstance().getBlockRenderer()
                .renderSingleBlock(state, poseStack, buffers, lightCoords, overlayCoords);
    }

    @Override
    public void submitMovingBlock(PoseStack poseStack, MovingBlockRenderState movingBlockRenderState) {
    }

    @Override
    public void submitBlockModel(PoseStack poseStack, RenderType renderType, BlockStateModel model,
                                 float r, float g, float b, int lightCoords, int overlayCoords,
                                 int outlineColor) {
        ModelBlockRenderer.renderModel(poseStack.last(), provider.getBuffer(renderType), model, r, g, b,
                lightCoords, overlayCoords);
    }

    @Override
    public void submitItem(PoseStack poseStack, ItemDisplayContext displayContext, int lightCoords,
                           int overlayCoords, int outlineColor, int[] tintLayers, List<BakedQuad> quads,
                           RenderType renderType, ItemStackRenderState.FoilType foilType) {
        // ItemFeatureRenderer.render. The glint is its own layer; its scrolling decal
        // UVs are not reproduced, the layer carries the quad's own UVs.
        ItemRenderer.renderItem(displayContext, poseStack, buffers, lightCoords, overlayCoords, tintLayers,
                quads, renderType, foilType);
    }

    @Override
    public void submitCustomGeometry(PoseStack poseStack, RenderType renderType,
                                     SubmitNodeCollector.CustomGeometryRenderer customGeometryRenderer) {
        customGeometryRenderer.render(poseStack.last(), provider.getBuffer(renderType));
    }

    @Override
    public void submitParticleGroup(SubmitNodeCollector.ParticleGroupRenderer particleGroupRenderer) {
    }
}

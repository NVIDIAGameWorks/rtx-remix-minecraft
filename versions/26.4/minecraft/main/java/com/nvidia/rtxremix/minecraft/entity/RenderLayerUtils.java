/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.client.renderer.pipeline.variant.EntityRenderPipelineVariant;
import net.minecraft.client.renderer.pipeline.variant.TextRenderPipelineVariant;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;

/**
 * Reads the layer-level facts the capture path needs from a {@link RenderType}.
 *
 * <p>A renderer requests its {@code VertexConsumer} by layer,
 * {@code provider.getBuffer(RenderLayer.getEntityCutout(textureId))}, so the
 * layer is where geometry and material meet and the one place material
 * identity is read. Its {@link RenderStateShard} state, reached through the access
 * widener, gives the texture the layer is submitted under, if any, the
 * {@link EntitySurfaceMode} Remix shades with, and whether the geometry is streamed
 * afresh every frame; its draw mode gives the {@link EntityTopology} and whether an
 * untextured layer carries geometry worth submitting at all.
 */
final class RenderLayerUtils {

    /**
     * Material identity for layers that draw without a texture. They have no
     * {@link Identifier} of their own, but the submitter keys materials and mesh
     * pools by one, so they share this.
     */
    static final Identifier UNTEXTURED_LAYER_ID =
            Identifier.fromNamespaceAndPath("rtxremix", "untextured_entity_layer");

    // Since 26.4 vanilla builds pipelines on demand and caches them by parameters for
    // the life of the process, so the same parameters always give the same instance.
    // A layer's nonOitPipeline is the one built without a transparency stage.
    private static final RenderPipeline END_PORTAL =
            RenderPipelines.endPortal(new RenderPipelines.EndPortalParameters(false, false));
    private static final RenderPipeline END_GATEWAY =
            RenderPipelines.endPortal(new RenderPipelines.EndPortalParameters(true, false));
    private static final RenderPipeline BEACON_BEAM_OPAQUE =
            RenderPipelines.beaconBeam(new RenderPipelines.BeaconBeamParameters(false, null));
    private static final RenderPipeline BEACON_BEAM_TRANSLUCENT =
            RenderPipelines.beaconBeam(new RenderPipelines.BeaconBeamParameters(true, null));
    private static final RenderPipeline CRUMBLING = RenderPipelines.crumbling(null);
    private static final RenderPipeline EYES = entity(EntityRenderPipelineVariant.EYES);
    private static final RenderPipeline ENTITY_TRANSLUCENT_EMISSIVE =
            entity(EntityRenderPipelineVariant.TRANSLUCENT_EMISSIVE);
    private static final RenderPipeline ENTITY_SOLID = entity(EntityRenderPipelineVariant.SOLID);
    private static final RenderPipeline ENTITY_SOLID_GLINT =
            entity(EntityRenderPipelineVariant.SOLID_GLINT);
    private static final Set<RenderPipeline> TEXT = Set.of(
            text(TextRenderPipelineVariant.WORLD),
            text(TextRenderPipelineVariant.WORLD_GRAYSCALE),
            text(TextRenderPipelineVariant.WORLD_POLYGON_OFFSET),
            text(TextRenderPipelineVariant.WORLD_GRAYSCALE_POLYGON_OFFSET));

    private RenderLayerUtils() {}

    private static RenderPipeline entity(EntityRenderPipelineVariant variant) {
        return RenderPipelines.entity(new RenderPipelines.EntityParameters(variant, null));
    }

    private static RenderPipeline text(TextRenderPipelineVariant variant) {
        return RenderPipelines.text(new RenderPipelines.TextParameters(variant, null));
    }

    /**
     * Cache of RenderLayer -> capturable texture. Most RenderLayer instances are reused,
     * but weak keys avoid retaining dynamic layers created by mods or skin features.
     */
    private static final Map<RenderType, Optional<Identifier>> capturableTextureCache =
            Collections.synchronizedMap(new WeakHashMap<>());

    /** Cache of RenderLayer -> streamed-per-frame verdict, weak-keyed like {@link #capturableTextureCache}. */
    private static final Map<RenderType, Boolean> streamedPerFrameCache =
            Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * Returns the texture a captured layer is submitted under, or empty when Remix has
     * nothing to draw for the layer. Results are cached by layer identity.
     *
     * <p>Empty covers two cases. Untextured layers (shadow, debug, lines) carry no
     * material identity at all. Layers that pass the depth test unconditionally, the
     * see-through text of a name tag, are drawn over the whole scene in vanilla; no
     * placement in a ray-traced scene reproduces that, and vanilla draws the
     * depth-tested copy of the same text beside them, so their quads would only double
     * it.
     *
     * @param layer the render layer (typically from an entity renderer)
     * @return the texture identifier to capture under, or empty to skip the layer
     */
    static Optional<Identifier> capturableTexture(RenderType layer) {
        return capturableTextureCache.computeIfAbsent(layer, RenderLayerUtils::capturableTextureUncached);
    }

    private static Optional<Identifier> capturableTextureUncached(RenderType layer) {
        DepthStencilState depth = layer.nonOitPipeline.getDepthStencilState();
        if (depth == null || depth.depthTest() == CompareOp.ALWAYS_PASS) {
            return Optional.empty();
        }
        return extractTexture(layer);
    }

    /** Since 26.x a layer's textures are named sampler bindings; the surface texture is Sampler0. */
    private static Optional<Identifier> extractTexture(RenderType layer) {
        // The end portal and gateway pipelines combine two textures in screen space
        // and their vertices carry position only; they draw with a baked texture.
        RenderPipeline pipeline = layer.nonOitPipeline;
        if (pipeline == END_PORTAL) {
            return EndPortalSurface.PORTAL_TEXTURE;
        }
        if (pipeline == END_GATEWAY) {
            return EndPortalSurface.GATEWAY_TEXTURE;
        }
        RenderSetup.TextureBinding binding = layer.state.textures.get("Sampler0");
        return binding == null ? Optional.empty() : Optional.of(binding.location());
    }

    /**
     * How to read the layer's vertices, or empty when it draws primitives that
     * do not become triangles, such as lines.
     */
    static Optional<EntityTopology> topology(RenderType layer) {
        return switch (layer.primitiveTopology()) {
            case QUADS -> Optional.of(EntityTopology.QUADS);
            case TRIANGLE_STRIP -> Optional.of(EntityTopology.TRIANGLE_STRIP);
            default -> Optional.empty();
        };
    }

    /**
     * Whether a layer that draws without a texture still carries geometry worth
     * submitting to Remix. In 1.21.1 the lead between a mob and its holder is the
     * only such layer.
     *
     * <p>Two conditions, both about what the layer can actually shade with.
     * Vertex colour is the only surface detail such a layer has, so a layer
     * without it carries nothing to submit; that excludes the water mask, which
     * exists to write depth. And of the untextured layers that do have colour,
     * the triangle strips are world geometry while the quads are screen
     * furniture such as the nameplate background, which should not become
     * scene geometry that lights and casts shadows.
     */
    static boolean isCapturableUntexturedLayer(RenderType layer) {
        // Only layers with no texture at all qualify: a textured layer that
        // capturableTexture declined must not re-enter capture through here.
        return extractTexture(layer).isEmpty()
                && topology(layer).filter(t -> t == EntityTopology.TRIANGLE_STRIP).isPresent()
                && layer.format().contains(DefaultVertexFormat.COLOR_SEMANTIC_NAME);
    }

    /**
     * Whether the layer's vertex content differs every frame, so no mesh built from
     * it can be shared across frames and none should be pooled.
     *
     * <p>Vanilla streams two kinds of geometry through an entity provider whose
     * vertices never repeat: triangle strips, which it computes from live positions
     * (the lead between a mob and its holder), and the beacon beam, whose texture
     * coordinate scrolls with world time. Everything else it draws is rigid: a
     * model part or baked quad whose pose changes while its local vertices do not.
     */
    static boolean isStreamedPerFrame(RenderType layer) {
        return streamedPerFrameCache.computeIfAbsent(layer, RenderLayerUtils::isStreamedPerFrameUncached);
    }

    private static boolean isStreamedPerFrameUncached(RenderType layer) {
        RenderPipeline pipeline = layer.nonOitPipeline;
        boolean beaconBeamProgram = pipeline == BEACON_BEAM_OPAQUE
                || pipeline == BEACON_BEAM_TRANSLUCENT;
        return classifyStreamedPerFrame(topology(layer).orElse(EntityTopology.QUADS), beaconBeamProgram);
    }

    static boolean classifyStreamedPerFrame(EntityTopology topology, boolean beaconBeamProgram) {
        return topology == EntityTopology.TRIANGLE_STRIP || beaconBeamProgram;
    }

    /**
     * Converts Minecraft's render-phase state into the material behavior that
     * Remix needs. This deliberately inspects phases rather than render-layer
     * names so mod-created layers using the standard phases behave correctly.
     *
     * <p>The block-breaking crack multiplies the surface under it, a blend Remix
     * has no material for. Its texels are either fully opaque grey or fully
     * transparent, so alpha blending them over the surface is the closest surface
     * behaviour and it is classified as translucent.
     *
     * <p>The beacon beam is light, not a lit surface: vanilla draws it unlit at
     * full brightness. Its translucent glow stays a blended emitter, while its
     * opaque core keeps the alpha-tested surface it had and glows as
     * {@link EntitySurfaceMode#EMISSIVE_CUTOUT}, so the core still occludes what is
     * behind it where the beam runs through glass.
     */
    static EntitySurfaceMode surfaceMode(RenderType layer) {
        // Since 26.x the program and blend state are one RenderPipeline.
        RenderPipeline pipeline = layer.nonOitPipeline;
        // The baked end portal tile is opaque everywhere, so an alpha test would
        // only cost a texture read per hit.
        if (pipeline == END_PORTAL || pipeline == END_GATEWAY) {
            return EntitySurfaceMode.OPAQUE;
        }
        BlendFunction blend = blendFunction(pipeline);
        return classifySurfaceMode(
                pipeline == EYES
                        || pipeline == ENTITY_TRANSLUCENT_EMISSIVE,
                pipeline == BEACON_BEAM_OPAQUE
                        || pipeline == BEACON_BEAM_TRANSLUCENT,
                BlendFunction.ADDITIVE.equals(blend),
                BlendFunction.TRANSLUCENT.equals(blend)
                        || pipeline == CRUMBLING,
                pipeline == ENTITY_SOLID || pipeline == ENTITY_SOLID_GLINT,
                TEXT.contains(pipeline));
    }

    private static BlendFunction blendFunction(RenderPipeline pipeline) {
        List<ColorTargetState> targets = pipeline.getColorTargetStates();
        ColorTargetState main = targets.isEmpty() ? null : targets.get(0);
        return main == null ? null : main.blendFunction().orElse(null);
    }

    /**
     * The text programs blend in vanilla only so glyph edges antialias; what they draw,
     * glyphs, map pixels and map icons, is coverage whose texels are either there or
     * not. Cutout keeps those quads out of the blended path, so text and maps are opaque
     * hits that cast shadows and appear in reflections instead of ghosted decals.
     */
    static EntitySurfaceMode classifySurfaceMode(boolean emissiveProgram, boolean beaconBeamProgram,
                                                 boolean additiveTransparency,
                                                 boolean translucentTransparency, boolean solidProgram,
                                                 boolean textProgram) {
        if (beaconBeamProgram) {
            return translucentTransparency
                    ? EntitySurfaceMode.EMISSIVE : EntitySurfaceMode.EMISSIVE_CUTOUT;
        }
        if (emissiveProgram || additiveTransparency) {
            return EntitySurfaceMode.EMISSIVE;
        }
        if (textProgram) {
            return EntitySurfaceMode.CUTOUT;
        }
        if (translucentTransparency) {
            return EntitySurfaceMode.TRANSLUCENT;
        }
        if (solidProgram) {
            return EntitySurfaceMode.OPAQUE;
        }
        return EntitySurfaceMode.CUTOUT;
    }
}

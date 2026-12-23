/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.minecraft.asset.RemixTexture;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager.AtlasSource;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager.ImageResource;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager.SpriteEntry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The block atlas's Remix textures: the albedo with LabPBR ambient occlusion baked in, and the atlas-sized
 * normal, height, roughness, metallic, emissive, and subsurface textures built from each sprite's sidecars.
 *
 * <p>The textures are built in stages, and each stage uploads its arrays and drops them before the next
 * allocates. An 8192x8192 atlas makes one RGBA array 256 MB, and all of them together are about 1.5 GB, which
 * does not fit the game's default 2 GB heap beside the world. The largest stage holds 10 bytes a texel: the albedo
 * with roughness, metallic, and emissive. A texture no sprite contributes to is never allocated.
 *
 * <p>Render thread only.
 */
final class BlockAtlasTextures {
    RemixTexture albedo;
    RemixTexture normal;
    RemixTexture height;
    RemixTexture roughness;
    RemixTexture metallic;
    RemixTexture emissive;
    RemixTexture sssThickness;
    RemixTexture sssAlbedo;
    /** Whether any sprite has subsurface data. */
    boolean hasSss;
    /** Sprites with subsurface data. */
    int sssSpriteCount;
    /** One line per subsurface sprite with its largest thickness value, for the log. */
    String sssSpriteSummary = "";

    private final PersistentTextures textures;
    private final AtlasSource source;
    private final byte[] albedoRgba;
    private final int atlasW;
    private final int atlasH;
    private final int pixels;
    private final List<SpriteEntry> sprites;
    /** Sprites whose {@code _s} sidecar carries subsurface thickness, found by the surface stage. */
    private final List<SpriteEntry> thicknessSprites = new ArrayList<>();

    private BlockAtlasTextures(PersistentTextures textures, AtlasSource source, byte[] albedoRgba,
                               int atlasW, int atlasH, List<SpriteEntry> sprites) {
        this.textures = textures;
        this.source = source;
        this.albedoRgba = albedoRgba;
        this.atlasW = atlasW;
        this.atlasH = atlasH;
        this.pixels = atlasW * atlasH;
        this.sprites = sprites;
    }

    /**
     * Builds and uploads every atlas texture. Bakes ambient occlusion into {@code albedoRgba} in place and marks
     * each sprite that has subsurface data.
     *
     * @param defaultSssThickness thickness, 0 to 255, for texels with no subsurface data
     */
    static BlockAtlasTextures build(PersistentTextures textures, AtlasSource source, byte[] albedoRgba,
                                    int atlasW, int atlasH, List<SpriteEntry> sprites,
                                    int defaultSssThickness) {
        BlockAtlasTextures built = new BlockAtlasTextures(textures, source, albedoRgba, atlasW, atlasH, sprites);
        // Occlusion comes first: the albedo, the emissive, and the single-scattering albedo all read it.
        built.buildNormalAndHeight();
        built.albedo = built.upload("atlas_albedo", albedoRgba, TextureFormat.RGBA8_UNORM, TexturePurpose.COLOR);
        built.buildSurface();
        built.buildSingleScatteringAlbedo();
        built.buildSssThickness(defaultSssThickness);
        textures.releaseUnclaimed();
        return built;
    }

    /** {@code _n}: normal and height, and ambient occlusion multiplied into the albedo. */
    private void buildNormalAndHeight() {
        byte[] normalAtlas = null;
        byte[] heightAtlas = null;
        for (SpriteEntry se : sprites) {
            try (ImageResource nI = source.loadVariant(se.id, "_n")) {
                if (nI == null) {
                    continue;
                }
                if (normalAtlas == null) {
                    normalAtlas = filledRgba(128, 128, 255, 255);
                    heightAtlas = new byte[pixels];
                    Arrays.fill(heightAtlas, (byte) 255);
                }
                LabPBRConverter.blitNormal(normalAtlas, atlasW, nI, se.pixX, se.pixY, se.pixW, se.pixH);
                LabPBRConverter.blitHeight(heightAtlas, atlasW, nI, se.pixX, se.pixY, se.pixW, se.pixH);
                LabPBRConverter.applyAO(albedoRgba, atlasW, nI, se.pixX, se.pixY, se.pixW, se.pixH);
            }
        }
        if (normalAtlas == null) {
            return;
        }
        height = upload("atlas_height", heightAtlas, TextureFormat.R8_UNORM, TexturePurpose.HEIGHTMAP);
        // Encoding the normal map allocates its octahedral form, so the height goes first.
        heightAtlas = null;
        normal = upload("atlas_normal", normalAtlas, TextureFormat.RGBA8_UNORM, TexturePurpose.NORMAL_DX);
    }

    /** {@code _s}: roughness, metallic, and emission, which also comes from the built-in emission masks. */
    private void buildSurface() {
        byte[] roughnessAtlas = new byte[pixels];
        byte[] metallicAtlas = new byte[pixels];
        byte[] emissiveAtlas = null;
        Arrays.fill(roughnessAtlas, (byte) 180);
        for (SpriteEntry se : sprites) {
            try (ImageResource sI = source.loadVariant(se.id, "_s")) {
                if (sI != null) {
                    LabPBRConverter.blitRoughness(roughnessAtlas, atlasW, sI, se.pixX, se.pixY, se.pixW, se.pixH);
                    LabPBRConverter.blitMetallic(metallicAtlas, atlasW, sI, se.pixX, se.pixY, se.pixW, se.pixH);
                    if (LabPBRConverter.hasSSSData(sI)) {
                        se.hasSSS = true;
                        thicknessSprites.add(se);
                    }
                }
                if (sI != null && LabPBRConverter.hasEmissiveData(sI)) {
                    if (emissiveAtlas == null) {
                        emissiveAtlas = new byte[pixels * 4];
                    }
                    LabPBRConverter.blitEmissive(
                            emissiveAtlas, atlasW, albedoRgba, sI,
                            se.pixX, se.pixY, se.pixW, se.pixH, 0f,
                            BuiltinEmissionPolicy.gain(se.name));
                } else if (BuiltinEmissionPolicy.mask(se.name) != null) {
                    if (emissiveAtlas == null) {
                        emissiveAtlas = new byte[pixels * 4];
                    }
                    LabPBRConverter.blitEmissiveMask(emissiveAtlas, atlasW, albedoRgba,
                            se.pixX, se.pixY, se.pixW, se.pixH,
                            BuiltinEmissionPolicy.mask(se.name));
                }
            }
        }
        roughness = upload("atlas_roughness", roughnessAtlas, TextureFormat.R8_UNORM, TexturePurpose.DATA);
        metallic = upload("atlas_metallic", metallicAtlas, TextureFormat.R8_UNORM, TexturePurpose.DATA);
        if (emissiveAtlas != null) {
            emissive = upload("atlas_emissive", emissiveAtlas, TextureFormat.RGBA8_UNORM, TexturePurpose.COLOR);
        }
    }

    /**
     * {@code _sss}: the single-scattering albedo, which is the occluded albedo wherever a sprite has no sidecar.
     * Uploaded only when some sprite has subsurface data, in either sidecar.
     */
    private void buildSingleScatteringAlbedo() {
        byte[] sssAlbedoAtlas = null;
        for (SpriteEntry se : sprites) {
            try (ImageResource sssI = source.loadVariant(se.id, "_sss")) {
                if (sssI == null) {
                    continue;
                }
                if (sssAlbedoAtlas == null) {
                    sssAlbedoAtlas = albedoRgba.clone();
                }
                LabPBRConverter.blitSingleScatteringAlbedo(
                        sssAlbedoAtlas, atlasW, sssI,
                        se.pixX, se.pixY, se.pixW, se.pixH);
                se.hasSSS = true;
            }
        }
        hasSss = sssAlbedoAtlas != null || !thicknessSprites.isEmpty();
        if (!hasSss) {
            return;
        }
        if (sssAlbedoAtlas == null) {
            sssAlbedoAtlas = albedoRgba.clone();
        }
        sssAlbedo = upload("atlas_sss_albedo", sssAlbedoAtlas, TextureFormat.RGBA8_UNORM, TexturePurpose.DATA);
    }

    /** {@code _s} again, for the sprites the surface stage found: subsurface thickness. */
    private void buildSssThickness(int defaultThickness) {
        if (!hasSss) {
            return;
        }
        byte[] thicknessAtlas = filledRgba(defaultThickness, defaultThickness, defaultThickness, 255);
        for (SpriteEntry se : thicknessSprites) {
            try (ImageResource sI = source.loadVariant(se.id, "_s")) {
                if (sI != null) {
                    LabPBRConverter.blitSSS(thicknessAtlas, atlasW, sI, se.pixX, se.pixY, se.pixW, se.pixH);
                }
            }
        }
        StringBuilder summary = new StringBuilder();
        for (SpriteEntry se : sprites) {
            if (!se.hasSSS) {
                continue;
            }
            sssSpriteCount++;
            int maxThickness = 0;
            for (int y = 0; y < se.pixH; y++) {
                for (int x = 0; x < se.pixW; x++) {
                    int idx = ((se.pixY + y) * atlasW + (se.pixX + x)) * 4;
                    maxThickness = Math.max(maxThickness, thicknessAtlas[idx] & 0xFF);
                }
            }
            if (summary.length() < 1000) {
                summary.append("\n  ").append(se.id).append(" (maxSSS=").append(maxThickness).append(')');
            }
        }
        sssSpriteSummary = summary.toString();
        sssThickness = upload("atlas_sss", thicknessAtlas, TextureFormat.RGBA8_UNORM, TexturePurpose.DATA);
    }

    private RemixTexture upload(String name, byte[] atlas, int format, int purpose) {
        return textures.upload(name, atlas, atlasW, atlasH, format, purpose);
    }

    private byte[] filledRgba(int r, int g, int b, int a) {
        byte[] atlas = new byte[pixels * 4];
        for (int i = 0; i < atlas.length; i += 4) {
            atlas[i]     = (byte) r;
            atlas[i + 1] = (byte) g;
            atlas[i + 2] = (byte) b;
            atlas[i + 3] = (byte) a;
        }
        return atlas;
    }
}

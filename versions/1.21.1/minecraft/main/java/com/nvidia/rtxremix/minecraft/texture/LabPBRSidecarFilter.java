/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

import com.mojang.serialization.MapCodec;
import net.minecraft.client.renderer.texture.atlas.SpriteSource;
import net.minecraft.client.renderer.texture.atlas.SpriteSourceType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Sprite source that keeps LabPBR sidecars out of an atlas.
 *
 * <p>Vanilla stitches every texture under an atlas's source directories, so a sidecar becomes a sprite beside the
 * texture it describes. The Remix copy of an atlas is one base colour texture with a full mip chain, and a mip
 * texel coarser than a sprite averages that sprite with its neighbours: a normal map next to a base colour tints
 * it blue-violet wherever a wide ray footprint samples it. Sidecars reach Remix from their files
 * ({@link LabPBRVariants}), so an atlas needs none of them.
 *
 * <p>A sprite is a sidecar when its name is the name of another sprite in the same atlas plus a sidecar suffix,
 * the rule the variant cache applies to files, and a directory source maps its name to a texture file that exists.
 * The file check is resolved through the atlas's directory sources as {@code textures/<source>/<name without
 * prefix>.png}, which is where a stitched sprite's file lives (including sources with an empty prefix, such as
 * particles). It separates a stitched sidecar from a colour sprite that only borrows the name: a {@code single}
 * atlas source can alias another texture as e.g. {@code panel_n} with no texture file of its own name behind it,
 * and such a sprite stays. A suffixed texture with no such base stays a sprite.
 */
public final class LabPBRSidecarFilter implements SpriteSource {

    /** Unregistered: the filter is appended in code and never read from or written to an atlas definition. */
    private static final SpriteSourceType TYPE = new SpriteSourceType(MapCodec.unit(new LabPBRSidecarFilter(List.of())));

    private final List<DirectorySource> directorySources;

    public LabPBRSidecarFilter(List<DirectorySource> directorySources) {
        this.directorySources = List.copyOf(directorySources);
    }

    /** A directory source's folder and prefix, used to resolve a sprite name back to its texture file. */
    public record DirectorySource(String source, String prefix) {}

    @Override
    public void run(ResourceManager resourceManager, Output output) {
        // An Output shows its sprites only to a removeAll predicate.
        Set<ResourceLocation> sprites = new HashSet<>();
        output.removeAll(sprite -> {
            sprites.add(sprite);
            return false;
        });
        output.removeAll(sprite -> isSidecar(sprite, sprites, resourceManager));
    }

    private boolean isSidecar(ResourceLocation sprite, Set<ResourceLocation> atlasSprites,
                              ResourceManager resourceManager) {
        String path = sprite.getPath();
        boolean suffixedBaseInAtlas = false;
        for (String suffix : LabPBRVariants.VARIANT_SUFFIXES) {
            if (path.endsWith(suffix)
                    && atlasSprites.contains(sprite.withPath(path.substring(0, path.length() - suffix.length())))) {
                suffixedBaseInAtlas = true;
                break;
            }
        }
        return suffixedBaseInAtlas && hasBackingTextureFile(sprite, resourceManager);
    }

    private boolean hasBackingTextureFile(ResourceLocation sprite, ResourceManager resourceManager) {
        for (DirectorySource directory : directorySources) {
            String prefix = directory.prefix();
            if (!sprite.getPath().startsWith(prefix)) {
                continue;
            }
            String relative = sprite.getPath().substring(prefix.length());
            ResourceLocation textureId = ResourceLocation.fromNamespaceAndPath(
                    sprite.getNamespace(), "textures/" + directory.source() + "/" + relative + ".png");
            if (resourceManager.getResource(textureId).isPresent()) {
                return true;
            }
        }
        return false;
    }

    @Override
    public SpriteSourceType type() {
        return TYPE;
    }
}

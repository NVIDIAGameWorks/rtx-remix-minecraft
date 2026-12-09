/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lod.dh;

import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.service.MixinService;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Decides once, before any Distant Horizons class loads, whether its LOD terrain
 * can be captured: Distant Horizons is installed, the kill switch
 * {@code -Drtxremix.lod.distantHorizons=false} is not set, and every internal
 * member the capture mixins and {@code LodMeshBuilder} rely on is present with
 * the expected shape. Those are internals, not Distant Horizons' API, so another
 * release may move them; then no mixin applies, nothing crashes, and Distant
 * Horizons keeps drawing its LODs itself.
 */
public final class DistantHorizonsMixinPlugin implements IMixinConfigPlugin {

    private static final Logger LOGGER = LoggerFactory.getLogger(DistantHorizonsMixinPlugin.class);

    private static final String MOD_INFO = "com.seibel.distanthorizons.coreapi.ModInfo";
    private static final String KILL_SWITCH = "rtxremix.lod.distantHorizons";

    private static final String RENDER_SECTION = "com.seibel.distanthorizons.core.render.QuadTree.LodRenderSection";
    private static final String BUFFER_CONTAINER =
            "com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodBufferContainer";
    private static final String TERRAIN_VERTEX_FORMAT =
            "com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainVertexFormat";
    private static final String VERTEX_BUFFER_WRAPPER =
            "com/seibel/distanthorizons/api/interfaces/render/renderDef/objects/IDhApiVertexBufferWrapper";
    /**
     * The client wrapper as Fabric and as NeoForge load it. Distant Horizons' merged JAR holds
     * both; a JAR built for one loader holds one.
     */
    private static final List<String> CLIENT_WRAPPERS = List.of(
            "com.seibel.distanthorizons.common.wrappers.minecraft.MinecraftClientWrapper",
            "com.seibel.distanthorizons.common.wrappers.minecraft.MinecraftClientWrapper_neoforge");
    private static final String SECTION_POS = "com.seibel.distanthorizons.core.pos.DhSectionPos";
    private static final String FUTURE = "Ljava/util/concurrent/CompletableFuture;";
    private static final String LIST = "Ljava/util/ArrayList;";
    private static final String FORMAT = "L" + TERRAIN_VERTEX_FORMAT.replace('.', '/') + ";";

    private static volatile boolean active;
    /** Client wrappers this Distant Horizons does not have, which no mixin is applied to. */
    private static final Set<String> ABSENT_WRAPPERS = new HashSet<>();

    /** Whether the capture mixins apply, so LOD terrain may take over drawing Distant Horizons' LODs. */
    public static boolean active() {
        return active;
    }

    @Override
    public void onLoad(String mixinPackage) {
        String version = installedVersion();
        if (version == null) return;
        if (!Boolean.parseBoolean(System.getProperty(KILL_SWITCH, "true"))) {
            LOGGER.info("Distant Horizons {} LOD capture is off (-D{}=false); it draws its own LODs", version,
                    KILL_SWITCH);
            return;
        }
        List<String> missing = missingMembers();
        if (!missing.isEmpty()) {
            LOGGER.warn("Distant Horizons {} does not have the internals RTX Remix captures its LODs from, "
                    + "so its LOD terrain is not path traced. Missing: {}", version, missing);
            return;
        }
        active = true;
        LOGGER.info("Distant Horizons {} found; its LOD terrain will be path traced", version);
    }

    /**
     * Distant Horizons' own version constant, read from its bytecode so that neither its
     * classes nor a loader's mod list are touched, or null when it is not installed.
     */
    private static String installedVersion() {
        ClassNode modInfo;
        try {
            modInfo = MixinService.getService().getBytecodeProvider().getClassNode(MOD_INFO);
        } catch (Exception e) {
            return null;
        }
        FieldNode version = field(modInfo, "VERSION");
        return version != null && version.value instanceof String text ? text : "?";
    }

    /** Every member the capture relies on that this Distant Horizons lacks; empty when all are there. */
    private static List<String> missingMembers() {
        List<String> missing = new ArrayList<>();
        ClassNode modInfo = classNode(MOD_INFO, missing);
        if (modInfo != null) {
            requireConstant(modInfo, "API_MAJOR_VERSION", 7, missing);
            requireConstantAtLeast(modInfo, "API_MINOR_VERSION", 3, missing);
        }
        ClassNode section = classNode(RENDER_SECTION, missing);
        if (section != null) {
            requireField(section, "pos", "J", missing);
            requireField(section, "renderingEnabled", "Z", missing);
            requireField(section, "clientLevelWrapper", null, missing);
            requireMethod(section, "<init>", null, missing);
            requireMethod(section, "uploadToGpuAsync",
                    "(" + FUTURE + LIST + LIST + LIST + FORMAT + ")" + FUTURE, missing);
            requireMethod(section, "setRenderingEnabled", "(Z)V", missing);
            requireMethod(section, "close", "()V", missing);
        }
        ClassNode container = classNode(BUFFER_CONTAINER, missing);
        if (container != null) {
            requireMethod(container, "uploadBuffersAsync",
                    "(" + FUTURE + "[L" + VERTEX_BUFFER_WRAPPER + ";" + LIST + LIST + "I)" + FUTURE,
                    missing);
        }
        for (String name : CLIENT_WRAPPERS) {
            ClassNode wrapper = classNode(name, null);
            if (wrapper == null) {
                ABSENT_WRAPPERS.add(name);
            } else {
                requireMethod(wrapper, "disableVanillaClouds", "()V", missing);
            }
        }
        if (ABSENT_WRAPPERS.size() == CLIENT_WRAPPERS.size()) missing.add(CLIENT_WRAPPERS.get(0));
        ClassNode sectionPos = classNode(SECTION_POS, missing);
        if (sectionPos != null) {
            requireMethod(sectionPos, "getMinCornerBlockX", "(J)I", missing);
            requireMethod(sectionPos, "getMinCornerBlockZ", "(J)I", missing);
            requireMethod(sectionPos, "getBlockWidth", "(J)I", missing);
        }
        ClassNode format = classNode(TERRAIN_VERTEX_FORMAT, missing);
        if (format != null) {
            requireField(format, "POS_META_COLOR_MATERIAL_NORMAL_TEXTURE", FORMAT, missing);
            requireField(format, "POS_META_COLOR_MATERIAL_NORMAL_TEXTURE_OFFSET", FORMAT, missing);
            requireField(format, "bytesPerVertex", "I", missing);
        }
        return missing;
    }

    /** A class's bytecode, or null when it is absent, which {@code missing} records if given. */
    private static ClassNode classNode(String name, List<String> missing) {
        try {
            return MixinService.getService().getBytecodeProvider().getClassNode(name);
        } catch (Exception e) {
            if (missing != null) missing.add(name);
            return null;
        }
    }

    private static FieldNode field(ClassNode owner, String name) {
        for (FieldNode field : owner.fields) {
            if (field.name.equals(name)) return field;
        }
        return null;
    }

    /** {@code desc} null accepts any type. */
    private static void requireField(ClassNode owner, String name, String desc, List<String> missing) {
        FieldNode field = field(owner, name);
        if (field == null || (desc != null && !field.desc.equals(desc))) missing.add(owner.name + "." + name);
    }

    /** {@code desc} null accepts any descriptor. */
    private static void requireMethod(ClassNode owner, String name, String desc, List<String> missing) {
        for (MethodNode method : owner.methods) {
            if (method.name.equals(name) && (desc == null || method.desc.equals(desc))) return;
        }
        missing.add(owner.name + "." + name + (desc != null ? desc : ""));
    }

    private static void requireConstant(ClassNode owner, String name, int value, List<String> missing) {
        FieldNode field = field(owner, name);
        if (field == null || !Integer.valueOf(value).equals(field.value)) {
            missing.add(owner.name + "." + name + " == " + value);
        }
    }

    private static void requireConstantAtLeast(ClassNode owner, String name, int value, List<String> missing) {
        FieldNode field = field(owner, name);
        if (field == null || !(field.value instanceof Integer found) || found < value) {
            missing.add(owner.name + "." + name + " >= " + value);
        }
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return active && !ABSENT_WRAPPERS.contains(targetClassName);
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }
}

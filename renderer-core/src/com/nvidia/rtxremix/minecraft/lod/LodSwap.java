/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lod;

/**
 * A section's part in a swap of detail, and what the LOD mod showing or hiding it calls for.
 *
 * <p>Only a section the mod draws holds a mesh. The mod keeps the coarser parents of every
 * section it draws loaded and hidden, and a mesh held for each took over a third of the mesh
 * budget from the ground in view. So a hidden section sleeps, with its copied geometry and no
 * mesh, and its mesh is built when the mod shows it. Until that mesh is in, the sections it
 * replaces linger, still drawn.</p>
 */
final class LodSwap {

    static final byte NONE = 0;
    /** Shown by the mod, its mesh not yet installed. */
    static final byte AWAITED = 1;
    /** Hidden by the mod, still drawn while a section over the same ground is awaited. */
    static final byte LINGERING = 2;
    /** Shown by the mod and installed, held hidden while a section it overlaps lingers. */
    static final byte HELD = 3;

    enum Step {
        /** Shown by the mod while it lingered: it stays drawn and its swap ends. */
        KEEP,
        /** Shown by the mod with no mesh installed: built, and what it replaces waits for it. */
        AWAIT,
        /** Shown by the mod with its mesh installed: drawn, unless a section it overlaps lingers. */
        SHOW,
        /** Hidden by the mod while drawn: it stays drawn until what replaces it is in. */
        LINGER,
        /** Hidden by the mod and not drawn: it gives up its mesh until the mod shows it. */
        SLEEP
    }

    private LodSwap() {}

    /** Render thread. What a section does now that the mod shows or hides it. */
    static Step onVisibility(LodSection section) {
        if (section.enabled) {
            if (section.swap == LINGERING) return Step.KEEP;
            return section.installed ? Step.SHOW : Step.AWAIT;
        }
        return section.shown ? Step.LINGER : Step.SLEEP;
    }
}

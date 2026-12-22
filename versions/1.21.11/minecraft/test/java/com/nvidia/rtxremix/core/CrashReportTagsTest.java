/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CrashReportTagsTest {
    @Test
    void buildVersionSplitsIntoVersionAndCommit() {
        assertEquals(
                "game=rtx-remix-minecraft;version=0.1.1;commit=d3e8285;mc_version=1.21.1;loader=fabric",
                CrashReportTags.optionValue("0.1.1-202612111830-d3e8285", "1.21.1", "fabric"));
    }

    @Test
    void uncommittedChangesStayOnTheCommit() {
        assertEquals(
                "game=rtx-remix-minecraft;version=0.1.1;commit=d3e8285-dirty;mc_version=1.21.1;loader=neoforge",
                CrashReportTags.optionValue("0.1.1-202612111830-d3e8285-dirty", "1.21.1", "neoforge"));
    }

    @Test
    void preReleaseSuffixStaysOnTheVersion() {
        assertEquals(
                "game=rtx-remix-minecraft;version=0.2.0-rc.1;commit=0123abc;mc_version=1.21.1;loader=forge",
                CrashReportTags.optionValue("0.2.0-rc.1-202612111830-0123abc", "1.21.1", "forge"));
    }

    @Test
    void versionOfAnotherShapeIsReportedWhole() {
        assertEquals(
                "game=rtx-remix-minecraft;version=0.1.1;mc_version=1.21.1;loader=fabric",
                CrashReportTags.optionValue("0.1.1", "1.21.1", "fabric"));
    }

    @Test
    void valueTheRuntimeWouldRejectIsLeftOut() {
        assertEquals(
                "game=rtx-remix-minecraft;loader=fabric",
                CrashReportTags.optionValue("${version}", "1.21.1 Pre-Release 2", "fabric"));
        assertEquals(
                "game=rtx-remix-minecraft;mc_version=1.21.1",
                CrashReportTags.optionValue(null, "1.21.1", ""));
        assertEquals(
                "game=rtx-remix-minecraft;mc_version=1.21.1;loader=fabric",
                CrashReportTags.optionValue("v".repeat(65), "1.21.1", "fabric"));
    }
}

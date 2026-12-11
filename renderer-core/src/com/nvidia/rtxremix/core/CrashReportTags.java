/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The tags that identify this mod in the runtime's crash reports.
 *
 * <p>The runtime reports the executable name as the game, which for Minecraft
 * is {@code java.exe} or {@code javaw.exe} whatever is running in it. Its
 * {@code rtx.crashReporting.sentryTags} option takes {@code key=value} pairs
 * separated by semicolons; a {@code game} pair replaces the executable name.
 */
public final class CrashReportTags {
    public static final String OPTION = "rtx.crashReporting.sentryTags";

    private static final String GAME = "rtx-remix-minecraft";
    /** A build's version: the mod version, the build time, the commit, and whether it had changes. */
    private static final Pattern BUILD_VERSION =
            Pattern.compile("(.+)-\\d{12}-([0-9a-f]{7,40}(?:-dirty)?)");
    /** The values the runtime accepts; it skips a pair with any other value and logs a warning. */
    private static final Pattern VALUE = Pattern.compile("[A-Za-z0-9._+-]{1,64}");

    private CrashReportTags() {
    }

    /**
     * @param modVersion the version in the loader metadata; a build's version
     *                   is reported as its mod version and its commit
     * @return the option value; a tag whose value the runtime would reject is
     *         left out
     */
    public static String optionValue(String modVersion, String minecraftVersion, String loaderId) {
        StringBuilder value = new StringBuilder();
        append(value, "game", GAME);
        Matcher build = BUILD_VERSION.matcher(modVersion == null ? "" : modVersion);
        if (build.matches()) {
            append(value, "version", build.group(1));
            append(value, "commit", build.group(2));
        } else {
            append(value, "version", modVersion);
        }
        append(value, "mc_version", minecraftVersion);
        append(value, "loader", loaderId);
        return value.toString();
    }

    private static void append(StringBuilder option, String key, String value) {
        if (value == null || !VALUE.matcher(value).matches()) {
            return;
        }
        if (option.length() > 0) {
            option.append(';');
        }
        option.append(key).append('=').append(value);
    }
}

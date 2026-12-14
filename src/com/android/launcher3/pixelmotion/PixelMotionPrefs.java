/*
 * SPDX-FileCopyrightText: 2026 AuroraOS
 * SPDX-License-Identifier: Apache-2.0
 *
 * Ported from PixelMotionSuite (PoweredBySaintDiana) v2.6.
 */
package com.android.launcher3.pixelmotion;

import android.content.Context;
import android.content.SharedPreferences;

import com.android.launcher3.LauncherFiles;

/**
 * Launcher preference toggles for Pixel Motion Suite, layered with Prism `system.motion.v1`.
 *
 * Priority:
 * 1. Explicit user preference in Launcher settings (if user toggled off, theme pack never overrides).
 * 2. Live user Prism override (`Settings.Secure.aurora_prism_motion_json`) + active Prism theme pack.
 * 3. Built-in PixelMotionSuite v2.6 defaults.
 */
public final class PixelMotionPrefs {

    public static final String PREF_PIXEL_MOTION_ICON = "pref_pixel_motion_icon";
    public static final String PREF_PIXEL_MOTION_WORKSPACE = "pref_pixel_motion_workspace";
    public static final String PREF_PIXEL_MOTION_PAGE = "pref_pixel_motion_page";
    public static final String PREF_PIXEL_RECENTS_DOCK = "pref_pixel_recents_dock";
    public static final String PREF_PIXEL_RECENTS_FLOAT = "pref_pixel_recents_float";
    public static final String PREF_PIXEL_SPLASH_LAYERS = "pref_pixel_splash_layers";
    public static final String PREF_PIXEL_ASSIST_CORNERS = "pref_pixel_assist_corners";
    public static final String PREF_PIXEL_CONTINUOUS_CORNERS = "pref_pixel_continuous_corners";
    public static final String PREF_PIXEL_PAGE_INTERRUPT = "pref_pixel_page_interrupt";

    private PixelMotionPrefs() {}

    public static boolean iconEnabled(Context context) {
        SharedPreferences prefs = getPrefs(context);
        if (prefs.contains(PREF_PIXEL_MOTION_ICON)) {
            if (!prefs.getBoolean(PREF_PIXEL_MOTION_ICON, true)) return false;
        }
        PrismMotionConfig.Snapshot snap = PrismMotionConfig.current(context);
        if (snap.fromPack) {
            return snap.opening.enabled || snap.homeLanding.enabled;
        }
        return true;
    }

    public static boolean openingEnabled(Context context) {
        if (!iconEnabled(context)) return false;
        PrismMotionConfig.Snapshot snap = PrismMotionConfig.current(context);
        return !snap.fromPack || snap.opening.enabled;
    }

    public static boolean homeLandingEnabled(Context context) {
        if (!iconEnabled(context)) return false;
        PrismMotionConfig.Snapshot snap = PrismMotionConfig.current(context);
        return !snap.fromPack || snap.homeLanding.enabled;
    }

    public static boolean workspaceEnabled(Context context) {
        SharedPreferences prefs = getPrefs(context);
        if (prefs.contains(PREF_PIXEL_MOTION_WORKSPACE)) {
            if (!prefs.getBoolean(PREF_PIXEL_MOTION_WORKSPACE, true)) return false;
        }
        PrismMotionConfig.Snapshot snap = PrismMotionConfig.current(context);
        return !snap.fromPack || snap.workspaceShift.enabled;
    }

    public static boolean pageEnabled(Context context) {
        SharedPreferences prefs = getPrefs(context);
        if (prefs.contains(PREF_PIXEL_MOTION_PAGE)) {
            if (!prefs.getBoolean(PREF_PIXEL_MOTION_PAGE, true)) return false;
        }
        PrismMotionConfig.Snapshot snap = PrismMotionConfig.current(context);
        return !snap.fromPack || snap.pageRecoil.enabled;
    }

    public static boolean pageInterruptEnabled(Context context) {
        SharedPreferences prefs = getPrefs(context);
        if (prefs.contains(PREF_PIXEL_PAGE_INTERRUPT)) {
            if (!prefs.getBoolean(PREF_PIXEL_PAGE_INTERRUPT, true)) return false;
        }
        PrismMotionConfig.Snapshot snap = PrismMotionConfig.current(context);
        return !snap.fromPack || snap.homeLanding.interruptOnPageSwipe;
    }

    public static boolean recentsDockEnabled(Context context) {
        SharedPreferences prefs = getPrefs(context);
        if (prefs.contains(PREF_PIXEL_RECENTS_DOCK)) {
            if (!prefs.getBoolean(PREF_PIXEL_RECENTS_DOCK, true)) return false;
        }
        PrismMotionConfig.Snapshot snap = PrismMotionConfig.current(context);
        return !snap.fromPack || snap.recentsDock.enabled;
    }

    public static boolean recentsFloatEnabled(Context context) {
        if (!recentsDockEnabled(context)) return false;
        SharedPreferences prefs = getPrefs(context);
        if (prefs.contains(PREF_PIXEL_RECENTS_FLOAT)) {
            if (!prefs.getBoolean(PREF_PIXEL_RECENTS_FLOAT, true)) return false;
        }
        PrismMotionConfig.Snapshot snap = PrismMotionConfig.current(context);
        return !snap.fromPack || snap.recentsDock.floatLaunchEnabled;
    }

    public static boolean splashLayersEnabled(Context context) {
        SharedPreferences prefs = getPrefs(context);
        if (prefs.contains(PREF_PIXEL_SPLASH_LAYERS)) {
            if (!prefs.getBoolean(PREF_PIXEL_SPLASH_LAYERS, true)) return false;
        }
        PrismMotionConfig.Snapshot snap = PrismMotionConfig.current(context);
        return !snap.fromPack || snap.splashLayers.enabled;
    }

    public static boolean assistCornersEnabled(Context context) {
        SharedPreferences prefs = getPrefs(context);
        if (prefs.contains(PREF_PIXEL_ASSIST_CORNERS)) {
            if (!prefs.getBoolean(PREF_PIXEL_ASSIST_CORNERS, true)) return false;
        }
        PrismMotionConfig.Snapshot snap = PrismMotionConfig.current(context);
        return !snap.fromPack || (snap.assistCorners.enabled && snap.assistCorners.showOnHome);
    }

    public static boolean continuousCornersEnabled(Context context) {
        SharedPreferences prefs = getPrefs(context);
        if (prefs.contains(PREF_PIXEL_CONTINUOUS_CORNERS)) {
            if (!prefs.getBoolean(PREF_PIXEL_CONTINUOUS_CORNERS, true)) return false;
        }
        PrismMotionConfig.Snapshot snap = PrismMotionConfig.current(context);
        return !snap.fromPack || (snap.appearance.enabled && snap.appearance.continuousCorners);
    }

    private static SharedPreferences getPrefs(Context context) {
        return context.getSharedPreferences(
                LauncherFiles.SHARED_PREFERENCES_KEY, Context.MODE_PRIVATE);
    }
}

/*
 * SPDX-FileCopyrightText: 2026 AuroraOS
 * SPDX-License-Identifier: Apache-2.0
 *
 * Ported from PixelMotionSuite (PoweredBySaintDiana) @ a44acb2.
 */
package com.android.launcher3.pixelmotion.splash;

/** Shared policy & color quantization helpers for layered splash screen delivery. */
public final class SplashPolicy {
    public static final String SHELL_PACKAGE = "com.android.systemui";
    public static final String ACTION = "org.auroraos.prism.action.SPLASH_LAYERS_V1";
    public static final String PERMISSION =
            "android.permission.CONTROL_REMOTE_APP_TRANSITION_ANIMATIONS";
    public static final int SIZE = 144;
    public static final int DEFAULT_LIFETIME_MS = 1200;

    private static final int CONTAINER_DESKTOP = -100;
    private static final int CONTAINER_HOTSEAT = -101;
    private static final int CONTAINER_PREDICTION = -102;
    private static final int CONTAINER_ALL_APPS = -104;

    private SplashPolicy() {}

    public static boolean isEligibleLauncherApp(int container, int itemType) {
        return itemType == 0 && (container == CONTAINER_DESKTOP
                || container == CONTAINER_HOTSEAT
                || container == CONTAINER_ALL_APPS
                || container == CONTAINER_PREDICTION);
    }

    /** Extracts the dominant opaque RGB color from a background bitmap via 8x8x8 bucket averaging. */
    public static int dominantBackground(int[] pixels) {
        int[] weight = new int[512];
        int[] reds = new int[512];
        int[] greens = new int[512];
        int[] blues = new int[512];
        int best = 0;
        for (int color : pixels) {
            int alpha = color >>> 24;
            if (alpha < 128) continue;
            int red = (color >> 16) & 255;
            int green = (color >> 8) & 255;
            int blue = color & 255;
            int slot = (red >> 5) * 64 + (green >> 5) * 8 + (blue >> 5);
            weight[slot] += alpha;
            reds[slot] += red * alpha;
            greens[slot] += green * alpha;
            blues[slot] += blue * alpha;
            if (weight[slot] > weight[best]) best = slot;
        }
        int total = weight[best];
        if (total == 0) return 0;
        return 0xff000000
                | ((reds[best] / total) << 16)
                | ((greens[best] / total) << 8)
                | (blues[best] / total);
    }

    public static boolean hasVisibleForeground(int[] pixels) {
        int visible = 0;
        int clear = 0;
        for (int pixel : pixels) {
            int a = pixel >>> 24;
            if (a > 32) visible++;
            if (a < 224) clear++;
        }
        return visible > pixels.length / 1000 && clear > pixels.length / 100;
    }
}

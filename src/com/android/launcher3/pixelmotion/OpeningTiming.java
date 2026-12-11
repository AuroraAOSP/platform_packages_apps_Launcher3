/*
 * SPDX-FileCopyrightText: 2026 AuroraOS
 * SPDX-License-Identifier: Apache-2.0
 *
 * Ported from PixelMotionSuite (PoweredBySaintDiana) @ a44acb2.
 */
package com.android.launcher3.pixelmotion;

import android.view.animation.Interpolator;

/** Per-property clocks of the Pixel Launcher 701 icon opening animation. */
public enum OpeningTiming {
    LOWER_OR_NEAR_CENTER(250, 450, 50),
    UPPER(360, 200, 40);

    public static final int TOTAL_MS = 450;
    public static final Interpolator SCALE = MotionCurve.a10Exaggerated(450, TOTAL_MS);
    public static final Interpolator CROP_AND_RADIUS = MotionCurve.a10Exaggerated(375, TOTAL_MS);
    public final Interpolator x, y, fade;

    OpeningTiming(int xMs, int yMs, int fadeMs) {
        x = MotionCurve.a11Aggressive(xMs, TOTAL_MS);
        y = MotionCurve.a11Aggressive(yMs, TOTAL_MS);
        fade = fraction -> Math.max(0f, Math.min(1f, (fraction * TOTAL_MS - 25f) / fadeMs));
    }

    public static OpeningTiming select(float iconTop, float iconCenterY, float targetCenterY,
            int cellHeight) {
        return iconTop > targetCenterY || Math.abs(targetCenterY - iconCenterY) < cellHeight
                ? LOWER_OR_NEAR_CENTER : UPPER;
    }
}
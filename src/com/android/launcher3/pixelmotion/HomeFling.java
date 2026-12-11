/*
 * SPDX-FileCopyrightText: 2026 AuroraOS
 * SPDX-License-Identifier: Apache-2.0
 *
 * Ported from PixelMotionSuite (PoweredBySaintDiana) @ a44acb2.
 */
package com.android.launcher3.pixelmotion;

import com.android.quickstep.GestureState.GestureEndTarget;

import java.util.WeakHashMap;

/** Diagonal home fling redirect and 15° quick-switch vs home classification. */
public final class HomeFling {
    private static final float QUICK_SWITCH_SLOPE = (float) Math.tan(Math.toRadians(15));
    private final WeakHashMap<Object, Boolean> gestures = new WeakHashMap<>();
    private final WeakHashMap<Object, Boolean> springs = new WeakHashMap<>();

    public void decide(Object gesture, GestureEndTarget target, boolean fling, boolean cancelled) {
        if (!cancelled && fling && target == GestureEndTarget.HOME) {
            gestures.put(gesture, true);
        } else {
            gestures.remove(gesture);
        }
    }

    public void bind(Object gesture, Object[] created) {
        if (gestures.remove(gesture) == null || created == null) return;
        for (Object spring : created) {
            if (spring != null) springs.put(spring, true);
        }
    }

    public boolean take(Object spring) {
        return springs.remove(spring) != null;
    }

    public static boolean diagonalSwitch(GestureEndTarget nativeTarget, boolean fling,
            boolean cancelled, float horizontal, float vertical, float endVelocity) {
        return diagonalSwitch(nativeTarget, fling, cancelled, horizontal, vertical, endVelocity,
                QUICK_SWITCH_SLOPE);
    }

    public static boolean diagonalSwitch(GestureEndTarget nativeTarget, boolean fling,
            boolean cancelled, float horizontal, float vertical, float endVelocity,
            float minSlope) {
        float slope = Float.isFinite(minSlope) && minSlope > 0f ? minSlope : QUICK_SWITCH_SLOPE;
        return nativeTarget == GestureEndTarget.NEW_TASK && fling && !cancelled
                && Float.isFinite(horizontal) && Float.isFinite(vertical)
                && endVelocity == vertical && vertical < 0f && Math.abs(horizontal) > -vertical
                && -vertical > Math.abs(horizontal) * slope;
    }

    public static float[] redirect(float releaseX, float releaseY, float stockX, float stockY) {
        if (releaseX == 0f || releaseY == 0f || !Float.isFinite(releaseX) || !Float.isFinite(releaseY)
                || !Float.isFinite(stockX) || !Float.isFinite(stockY)) {
            return null;
        }
        double speed = Math.hypot(stockX, stockY);
        if (speed == 0.0) return null;
        double scale = speed / Math.hypot(releaseX, releaseY);
        float horizontal = (float) (releaseX * scale);
        float vertical = (float) (releaseY * scale);
        return Float.isFinite(horizontal) && Float.isFinite(vertical)
                ? new float[]{horizontal, vertical} : null;
    }
}
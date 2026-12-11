/*
 * SPDX-FileCopyrightText: 2026 AuroraOS
 * SPDX-License-Identifier: Apache-2.0
 *
 * Ported from PixelMotionSuite (PoweredBySaintDiana) @ a44acb2.
 */
package com.android.launcher3.pixelmotion;

import android.graphics.RectF;
import android.util.DisplayMetrics;
import android.view.View;
import android.view.ViewGroup;

/** Reproduces Android 10's independent adaptive-icon foreground throw spring. */
public final class A10ForegroundSpring {
    private static final float STIFFNESS = 200f;
    private static final float DAMPING = 21.213203f;
    private static final float STEP_SECONDS = 1f / 60f;
    private static final float X_RANGE_PX = 60f;
    private static final float Y_RANGE_PX = 75f;

    private boolean initialized;
    private float x, y, velocityX, velocityY, targetX, targetY;

    public void onUpdate(RectF position, View view) {
        if (position == null || view == null) return;
        DisplayMetrics metrics = view.getResources().getDisplayMetrics();
        if (metrics.widthPixels <= 0 || metrics.heightPixels <= 0) return;

        int leftMargin = 0;
        int topMargin = 0;
        ViewGroup.LayoutParams params = view.getLayoutParams();
        if (params instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) params;
            leftMargin = margins.leftMargin;
            topMargin = margins.topMargin;
        }

        if (!initialized) {
            initialized = true;
            x = y = velocityX = velocityY = 0f;
        }

        // Match A10's normalized window position, scaled to a 60 x 75 px throw.
        targetX = (position.left - leftMargin) / metrics.widthPixels * X_RANGE_PX;
        targetY = (position.top - topMargin) / metrics.heightPixels * Y_RANGE_PX;
    }

    public boolean advance() {
        if (!initialized) return false;
        PrismMotionConfig.IconLayerSpring cfg = PrismMotionConfig.current().homeLanding.iconLayerSpring;
        if (!cfg.enabled) {
            x = targetX;
            y = targetY;
            velocityX = velocityY = 0f;
            return false;
        }
        float stiffness = cfg.openingStiffness;
        float damping = (float) (2.0 * cfg.openingDamping * Math.sqrt(stiffness));

        float accelerationX = stiffness * (targetX - x) - damping * velocityX;
        velocityX += accelerationX * STEP_SECONDS;
        x += velocityX * STEP_SECONDS;

        float accelerationY = stiffness * (targetY - y) - damping * velocityY;
        velocityY += accelerationY * STEP_SECONDS;
        y += velocityY * STEP_SECONDS;

        return Math.abs(velocityX) + Math.abs(velocityY)
                + Math.abs(targetX - x) + Math.abs(targetY - y) > .001f;
    }

    public boolean isInitialized() {
        return initialized;
    }

    public float x() {
        return x;
    }

    public float y() {
        return y;
    }
}
/*
 * SPDX-FileCopyrightText: 2026 AuroraOS
 * SPDX-License-Identifier: Apache-2.0
 *
 * Bridges PixelHomeLanding to RectFSpringAnim (checklist §1.3–1.4).
 */
package com.android.launcher3.pixelmotion;

import android.content.Context;
import android.graphics.PointF;
import android.graphics.RectF;

import androidx.annotation.Nullable;
import androidx.dynamicanimation.animation.SpringAnimation;

import com.android.quickstep.util.RectFSpringAnim;

import java.util.WeakHashMap;

/** Per-spring landing state wired from patched {@link RectFSpringAnim#start}. */
public final class PixelHomeSpringController {
    private static final WeakHashMap<RectFSpringAnim, PixelHomeLanding.Landing> ACTIVE =
            new WeakHashMap<>();
    private static final WeakHashMap<RectFSpringAnim, Boolean> REDIRECT = new WeakHashMap<>();
    private static final HomeFling HOME_FLINGS = new HomeFling();
    private static float sNextDragFraction;

    private PixelHomeSpringController() {}

    public static HomeFling flings() {
        return HOME_FLINGS;
    }

    /** Stash drag fraction for the next {@link #beforeStart} (AbsSwipeUpHandler → start). */
    public static void setNextDragFraction(float dragFraction) {
        sNextDragFraction = Math.max(0f, Math.min(1f, dragFraction));
    }

    public static float takeNextDragFraction() {
        float value = sNextDragFraction;
        sNextDragFraction = 0f;
        return value;
    }

    /** True when this spring was prepared as a fixed home-icon landing (checklist §1.6). */
    public static boolean isFixedHomeTarget(@Nullable RectFSpringAnim anim) {
        return anim != null && ACTIVE.containsKey(anim);
    }

    /**
     * Call at the beginning of {@code RectFSpringAnim.start} when a closing home icon is present.
     * Forces TOP tracking; springs are not built yet.
     */
    @Nullable
    public static PixelHomeLanding.Landing beforeStart(Context context, RectFSpringAnim anim,
            RectF start, RectF target, PointF velocityPxPerMs, float dragFraction, float density,
            boolean redirectFling) {
        if (anim == null || context == null || !PixelMotionPrefs.homeLandingEnabled(context)) return null;
        float drag = dragFraction >= 0f ? dragFraction : takeNextDragFraction();
        if (!PixelHomeLanding.shouldTreatAsHomeIconGeometry(start, target, drag)) {
            return null;
        }
        int tracking = anim.mTracking;
        if (PrismMotionConfig.current().homeLanding.forceTopTracking
                && (tracking == RectFSpringAnim.TRACKING_CENTER
                || tracking == RectFSpringAnim.TRACKING_BOTTOM)) {
            anim.setTrackingForPixelMotion(RectFSpringAnim.TRACKING_TOP);
        }
        float speed = velocityPxPerMs == null ? 0f
                : Math.abs(velocityPxPerMs.y) / Math.max(1f, density);
        PixelHomeLanding.Landing landing = PixelHomeLanding.begin(speed, density, drag);
        ACTIVE.put(anim, landing);
        if (redirectFling) REDIRECT.put(anim, true);
        return landing;
    }

    /** Call after X/Y springs are constructed and before they are started. */
    public static void afterSpringsBuilt(RectFSpringAnim anim, PointF releasePxPerMs) {
        PixelHomeLanding.Landing landing = ACTIVE.get(anim);
        if (landing == null) return;
        SpringAnimation xSpring = anim.getRectXSpringForPixelMotion();
        SpringAnimation ySpring = anim.getRectYSpringForPixelMotion();
        boolean redirect = REDIRECT.remove(anim) != null || HOME_FLINGS.take(anim);
        float stockX = releasePxPerMs == null ? 0f : releasePxPerMs.x * 1000f;
        float stockY = releasePxPerMs == null ? 0f : releasePxPerMs.y * 1000f;
        float startY = anim.getCurrentYForPixelMotion();
        PixelHomeLanding.afterSpringsCreated(landing, xSpring, ySpring, releasePxPerMs, redirect,
                startY, stockX, stockY);
        // androidx SpringAnimation: velocity is delivered via OnAnimationUpdateListener, not getters.
        if (ySpring != null) {
            ySpring.addUpdateListener((animation, value, velocity) ->
                    PixelHomeLanding.onUpdate(landing, value, velocity));
        } else {
            anim.addOnUpdateListener((rect, progress) ->
                    PixelHomeLanding.onUpdate(landing, anim.getCurrentYForPixelMotion(),
                            landing.lastVelocity));
        }
    }

    public static void detach(RectFSpringAnim anim) {
        PixelHomeLanding.Landing landing = ACTIVE.remove(anim);
        REDIRECT.remove(anim);
        PixelHomeLanding.clear(landing);
    }

    @Nullable
    public static PixelHomeLanding.Landing get(RectFSpringAnim anim) {
        return ACTIVE.get(anim);
    }
}

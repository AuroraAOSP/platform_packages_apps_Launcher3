/*
 * SPDX-FileCopyrightText: 2026 AuroraOS
 * SPDX-License-Identifier: Apache-2.0
 *
 * Opening-curve helpers for QuickstepTransitionManager (checklist §1.1–1.2).
 */
package com.android.launcher3.pixelmotion;

import android.animation.AnimatorSet;
import android.animation.ValueAnimator;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.View;
import android.view.animation.Interpolator;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/** Applies Pixel Motion Suite open timings to the stock MultiValueUpdateListener clock. */
public final class PixelOpening {
    /** Stock Android 17 open duration before the non-A10 1.27× stretch. */
    public static final int STOCK_OPEN_MS = 500;
    public static final float OPEN_DURATION_SCALE = 1.27f;
    public static final int DEFAULT_OPEN_TOTAL_MS = Math.round(STOCK_OPEN_MS * OPEN_DURATION_SCALE);

    private static final Map<ValueAnimator, Boolean> OPEN_ANIMATORS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private PixelOpening() {}

    public static OpeningTiming selectIfEligible(View icon, Rect windowTarget,
            RectF launcherIconBounds, int cellHeightPx) {
        if (!OpeningIconSource.matches(icon, windowTarget, launcherIconBounds)
                || cellHeightPx <= 0) {
            return null;
        }
        return OpeningTiming.select(launcherIconBounds.top, launcherIconBounds.centerY(),
                windowTarget.centerY(), cellHeightPx);
    }

    public static long durationMs(OpeningTiming timing) {
        PrismMotionConfig.Opening cfg = PrismMotionConfig.current().opening;
        return timing != null ? cfg.a10TotalMs : Math.round(STOCK_OPEN_MS * cfg.fallbackDurationScale);
    }

    /** Interpolators for one opening run; null timing uses stretched A11 defaults. */
    public static Curve applyFloatPropInterpolators(OpeningTiming timing) {
        return curveFor(timing);
    }

    public static Curve curveFor(OpeningTiming timing) {
        PrismMotionConfig.Opening cfg = PrismMotionConfig.current().opening;
        if (timing != null) {
            int total = cfg.a10TotalMs;
            PrismMotionConfig.ZoneTiming z = timing == OpeningTiming.LOWER_OR_NEAR_CENTER
                    ? cfg.lowerOrNearCenter : cfg.upper;
            Interpolator dx = MotionCurve.withDuration(cfg.positionCurve, z.dxMs, total);
            Interpolator dy = MotionCurve.withDuration(cfg.positionCurve, z.dyMs, total);
            Interpolator scale = MotionCurve.withDuration(cfg.scaleCurve, cfg.scaleMs, total);
            Interpolator crop = MotionCurve.withDuration(cfg.cropCurve, cfg.cropRadiusMs, total);
            Interpolator fade = fraction -> Math.max(0f, Math.min(1f,
                    (fraction * total - z.iconFadeDelayMs) / (float) z.iconFadeMs));
            return new Curve(dx, dy, scale, crop, crop, fade);
        }
        float factor = cfg.fallbackDurationScale;
        int total = Math.round(STOCK_OPEN_MS * factor);
        return new Curve(
                MotionCurve.withDuration(cfg.positionCurve, Math.round(360 * factor), total),
                MotionCurve.withDuration(cfg.positionCurve, Math.round(200 * factor), total),
                MotionCurve.a11Exaggerated(Math.round(450 * factor), total),
                MotionCurve.a11Exaggerated(Math.round(375 * factor), total),
                MotionCurve.a11Exaggerated(),
                null);
    }

    public static void rememberIconAnimator(ValueAnimator animator, boolean a10Matched) {
        if (animator != null) {
            OPEN_ANIMATORS.put(animator, a10Matched);
        }
    }

    public static long maybeAdvanceStart(AnimatorSet root, ValueAnimator iconAnimator) {
        if (iconAnimator != null) {
            rememberIconAnimator(iconAnimator, true);
        }
        return OpeningStart.advance(root, OPEN_ANIMATORS);
    }

    public static long maybeAdvanceStart(AnimatorSet root) {
        return maybeAdvanceStart(root, null);
    }

    public static final class Curve {
        public final Interpolator dx;
        public final Interpolator dy;
        public final Interpolator scale;
        public final Interpolator crop;
        public final Interpolator windowRadius;
        public final Interpolator iconFade;

        Curve(Interpolator dx, Interpolator dy, Interpolator scale, Interpolator crop,
                Interpolator windowRadius, Interpolator iconFade) {
            this.dx = dx;
            this.dy = dy;
            this.scale = scale;
            this.crop = crop;
            this.windowRadius = windowRadius;
            this.iconFade = iconFade;
        }
    }
}

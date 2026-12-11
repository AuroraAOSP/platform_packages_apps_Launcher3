/*
 * SPDX-FileCopyrightText: 2026 AuroraOS
 * SPDX-License-Identifier: Apache-2.0
 *
 * Home-icon spring landing helpers (checklist §1.3–1.4). Call sites are inserted
 * into RectFSpringAnim by the Pixel Motion apply script.
 */
package com.android.launcher3.pixelmotion;

import android.graphics.PointF;
import android.graphics.RectF;

import androidx.annotation.Nullable;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;

import com.android.launcher3.views.FloatingIconView;
import com.android.quickstep.util.RectFSpringAnim;

/** Adaptive overshoot damping and fling direction for home icon springs. */
public final class PixelHomeLanding {
    public static final float STIFFNESS = 200f;
    public static final float BASE_DAMPING = 0.8f;

    private PixelHomeLanding() {}

    /** Alias for checklist wording. */
    public static boolean shouldTreatAsHomeIconGeometry(RectF from, RectF to, Float dragFraction) {
        return shouldUseHomeIconGeometry(from, to, dragFraction);
    }

    public static boolean shouldUseHomeIconGeometry(RectF from, RectF to, Float dragFraction) {
        if (from == null || to == null) return false;
        if (!MotionCurve.hasBounds(from.width(), from.height())
                || !MotionCurve.hasBounds(to.width(), to.height())) {
            return false;
        }
        boolean legacy = MotionCurve.iconGeometry(from.width(), from.height(), to.width(),
                to.height());
        return dragFraction != null || legacy;
    }

    public static float computeLandingTarget(float speedDpMs, float dragFraction) {
        return MotionCurve.landingTarget(speedDpMs, dragFraction);
    }

    public static float computeDamping(double travel, double towardVelocity, double frequency,
            double target) {
        return MotionCurve.landingDamping(travel, towardVelocity, frequency, target);
    }

    public static float[] redirect(float releaseX, float releaseY, float stockX, float stockY) {
        return HomeFling.redirect(releaseX, releaseY, stockX, stockY);
    }

    public static Landing begin(float speedDpMs, float density, float dragFraction) {
        return new Landing(speedDpMs, density, dragFraction);
    }

    /**
     * Geometry and velocity prep before {@link RectFSpringAnim#start}.
     * {@link RectFSpringAnim#mTracking} is final — use {@code TRACKING_TOP} in
     * {@code SpringConfig} via the apply script when CENTER/BOTTOM would be used.
     */
    @Nullable
    public static Landing maybePrepareHomeIconLanding(RectFSpringAnim anim,
            @Nullable FloatingIconView closingIcon, PointF velocityPxPerMs, float dragFraction,
            float density) {
        if (anim == null || closingIcon == null) return null;
        RectF target = anim.getTargetRect();
        if (target == null) return null;
        return maybePrepareHomeIconLanding(null, target, closingIcon, velocityPxPerMs, dragFraction,
                density);
    }

    @Nullable
    public static Landing maybePrepareHomeIconLanding(RectF start, RectF target,
            @Nullable FloatingIconView closingIcon, PointF velocityPxPerMs, float dragFraction,
            float density) {
        if (closingIcon == null || target == null) return null;
        if (!shouldUseHomeIconGeometry(start, target, dragFraction)) return null;
        float speed = velocityPxPerMs == null ? 0f
                : Math.abs(velocityPxPerMs.y) / Math.max(1f, density);
        return begin(speed, density, dragFraction);
    }

    /**
     * Redirect using the stock start velocities (px/s) already applied to the springs.
     * androidx {@link SpringAnimation} does not expose public getVelocity()/getValue().
     */
    public static void redirectFlingIfNeeded(SpringAnimation xSpring, SpringAnimation ySpring,
            PointF releasePxPerMs, float stockXPxPerS, float stockYPxPerS) {
        if (xSpring == null || ySpring == null || releasePxPerMs == null) return;
        float[] corrected = HomeFling.redirect(releasePxPerMs.x, releasePxPerMs.y,
                stockXPxPerS, stockYPxPerS);
        if (corrected != null) {
            xSpring.setStartVelocity(corrected[0]);
            ySpring.setStartVelocity(corrected[1]);
        }
    }

    /**
     * After RectFSpringAnim has constructed X/Y springs: retune to A11 200/0.8,
     * optionally redirect fling velocity, then set adaptive Y damping for one overshoot.
     *
     * @param startY current tracked Y (same as SpringAnimation start value)
     * @param stockXPxPerS X start velocity already set on the spring (px/s)
     * @param stockYPxPerS Y start velocity already set on the spring (px/s)
     */
    public static void afterSpringsCreated(Landing landing, SpringAnimation xSpring,
            SpringAnimation ySpring, PointF releasePxPerMs, boolean redirectFling,
            float startY, float stockXPxPerS, float stockYPxPerS) {
        if (landing == null || ySpring == null || ySpring.getSpring() == null) return;
        PrismMotionConfig.HomeLanding cfg = PrismMotionConfig.current().homeLanding;
        SpringForce yForce = ySpring.getSpring();
        yForce.setStiffness(cfg.stiffness);
        yForce.setDampingRatio(cfg.dampingRatio);
        float yVelocity = stockYPxPerS;
        if (xSpring != null && xSpring.getSpring() != null) {
            SpringForce xForce = xSpring.getSpring();
            xForce.setStiffness(cfg.stiffness);
            xForce.setDampingRatio(cfg.dampingRatio);
            if (redirectFling && cfg.redirectFling && releasePxPerMs != null) {
                float[] corrected = HomeFling.redirect(releasePxPerMs.x, releasePxPerMs.y,
                        stockXPxPerS, stockYPxPerS);
                if (corrected != null) {
                    xSpring.setStartVelocity(corrected[0]);
                    ySpring.setStartVelocity(corrected[1]);
                    yVelocity = corrected[1];
                }
            }
        }
        double delta = yForce.getFinalPosition() - startY;
        landing.direction = (float) Math.signum(delta == 0 ? yVelocity : delta);
        landing.travel = (float) (Math.abs(delta) / landing.density);
        landing.lastVelocity = yVelocity;
        float damping = MotionCurve.landingDamping(landing.travel,
                yVelocity * landing.direction / landing.density,
                Math.sqrt(yForce.getStiffness()), landing.target);
        if (!Float.isFinite(damping) || landing.direction == 0f) return;
        yForce.setDampingRatio(damping);
        landing.ySpring = ySpring;
        landing.damping = damping;
    }

    /** Compatibility overload used by older call sites; stock velocity taken from release. */
    public static void afterSpringsCreated(Landing landing, SpringAnimation xSpring,
            SpringAnimation ySpring, PointF releasePxPerMs, boolean redirectFling) {
        float stockX = releasePxPerMs == null ? 0f : releasePxPerMs.x * 1000f;
        float stockY = releasePxPerMs == null ? 0f : releasePxPerMs.y * 1000f;
        afterSpringsCreated(landing, xSpring, ySpring, releasePxPerMs, redirectFling,
                /* startY */ 0f, stockX, stockY);
    }

    public static void onSpringUpdate(Landing landing, float currentY) {
        onUpdate(landing, currentY, landing == null ? 0f : landing.lastVelocity);
    }

    public static void clear(@Nullable Landing landing) {
        if (landing != null) {
            landing.ySpring = null;
            landing.settling = false;
            landing.lastVelocity = 0f;
        }
    }

    /** Per-frame: keep first overshoot, then critically damp the return. */
    public static void onUpdate(Landing landing, float currentY, float velocityPxPerS) {
        if (landing == null || landing.ySpring == null || landing.ySpring.getSpring() == null) {
            return;
        }
        landing.lastVelocity = velocityPxPerS;
        SpringForce force = landing.ySpring.getSpring();
        double target = force.getFinalPosition();
        float over = (float) ((currentY - target) * landing.direction / landing.density);
        landing.peak = Math.max(landing.peak, over);
        float settleDamping = PrismMotionConfig.current().homeLanding.settleDampingRatio;
        if (!landing.settling && landing.damping != settleDamping && over > 0f
                && velocityPxPerS * landing.direction <= 0f) {
            force.setDampingRatio(settleDamping);
            landing.settling = true;
        }
    }

    public static final class Landing {
        public final float speed;
        public final float density;
        public final float drag;
        public final float target;
        public float direction;
        public float travel;
        public float damping;
        public float peak;
        public boolean settling;
        public float lastVelocity;
        SpringAnimation ySpring;

        Landing(float speed, float density, float drag) {
            this.speed = speed;
            this.density = density;
            this.drag = drag;
            this.target = MotionCurve.landingTarget(speed, drag);
        }
    }
}

/*
 * SPDX-FileCopyrightText: 2026 AuroraOS
 * SPDX-License-Identifier: Apache-2.0
 *
 * Ported from PixelMotionSuite (PoweredBySaintDiana) @ a44acb2.
 */
package com.android.launcher3.pixelmotion;

/** The foreground's final motion, expressed relative to its resting desktop position. */
public final class LandingForegroundSpring {
    private static final double OMEGA = Math.sqrt(200.0);
    private static final double DAMPING_RATIO = .55;
    private static final double DECAY = DAMPING_RATIO * OMEGA;
    private static final double RING = OMEGA * Math.sqrt(1.0 - DAMPING_RATIO * DAMPING_RATIO);

    private double omega = OMEGA;
    private double dampingRatio = DAMPING_RATIO;
    private double decayRate = DECAY;
    private double ringRate = RING;
    private double x, y, velocityX, velocityY;
    private boolean critical;
    private boolean settled = true;

    public void start(float x, float y, float velocityX, float velocityY) {
        critical = false;
        PrismMotionConfig.IconLayerSpring cfg = PrismMotionConfig.current().homeLanding.iconLayerSpring;
        if (!cfg.enabled || !Float.isFinite(x) || !Float.isFinite(y)
                || !Float.isFinite(velocityX) || !Float.isFinite(velocityY)) {
            clear();
            return;
        }
        omega = Math.sqrt(cfg.landingStiffness);
        dampingRatio = Math.min(0.99, Math.max(0.2, cfg.landingDamping));
        decayRate = dampingRatio * omega;
        ringRate = omega * Math.sqrt(Math.max(1e-6, 1.0 - dampingRatio * dampingRatio));
        this.x = x;
        this.y = y;
        this.velocityX = velocityX;
        this.velocityY = velocityY;
        settled = x == 0f && y == 0f && velocityX == 0f && velocityY == 0f;
    }

    /** Keep the current position and velocity while suppressing later oscillations. */
    public void settle() {
        critical = true;
    }

    /** Advance by animation time in seconds, after any system duration scaling. */
    public boolean advance(float seconds) {
        if (settled) return false;
        if (!Float.isFinite(seconds) || seconds <= 0f) return true;
        double dt = seconds;
        if (critical) {
            double decay = Math.exp(-omega * dt);
            double qx = velocityX + omega * x;
            double qy = velocityY + omega * y;
            x = decay * (x + qx * dt);
            y = decay * (y + qy * dt);
            velocityX = decay * (velocityX - omega * qx * dt);
            velocityY = decay * (velocityY - omega * qy * dt);
        } else {
            double decay = Math.exp(-decayRate * dt);
            double cosine = Math.cos(ringRate * dt);
            double sineOverRing = Math.sin(ringRate * dt) / ringRate;
            double nextX = decay * (x * cosine + (velocityX + decayRate * x) * sineOverRing);
            double nextY = decay * (y * cosine + (velocityY + decayRate * y) * sineOverRing);
            velocityX = decay * (velocityX * cosine
                    - (decayRate * velocityX + omega * omega * x) * sineOverRing);
            velocityY = decay * (velocityY * cosine
                    - (decayRate * velocityY + omega * omega * y) * sineOverRing);
            x = nextX;
            y = nextY;
        }
        if (Math.abs(x) + Math.abs(y) < .1
                && Math.abs(velocityX) + Math.abs(velocityY) < 1.0) {
            clear();
            return false;
        }
        return true;
    }

    private void clear() {
        x = y = velocityX = velocityY = 0.0;
        settled = true;
    }

    public boolean isSettled() {
        return settled;
    }

    public float x() {
        return (float) x;
    }

    public float y() {
        return (float) y;
    }

    public float velocityX() {
        return (float) velocityX;
    }

    public float velocityY() {
        return (float) velocityY;
    }
}
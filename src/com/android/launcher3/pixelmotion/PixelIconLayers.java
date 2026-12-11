/*
 * SPDX-FileCopyrightText: 2026 AuroraOS
 * SPDX-License-Identifier: Apache-2.0
 *
 * Native port of PixelMotionSuite IconLayers @ a44acb2 (checklist §1.7).
 * Call sites live in FloatingIconView / ClipIconView via apply_pixel_motion.py.
 */
package com.android.launcher3.pixelmotion;

import android.animation.Animator;
import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.View;

import androidx.annotation.Nullable;

import com.android.launcher3.graphics.PathWrapper;
import com.android.launcher3.views.ClipIconView;
import com.android.launcher3.views.FloatingIconView;

import java.lang.ref.WeakReference;
import java.util.WeakHashMap;

/** Adaptive icon foreground/background layering for open and close transitions. */
public final class PixelIconLayers {
    private static final WeakHashMap<ClipIconView, Frame> FRAMES = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> OPENING_FADES = new WeakHashMap<>();

    private PixelIconLayers() {}

    public static void setOpeningFade(@Nullable View icon, boolean enabled) {
        if (icon == null) return;
        if (enabled) OPENING_FADES.put(icon, true);
        else OPENING_FADES.remove(icon);
    }

    public static void register(@Nullable ClipIconView clip, boolean opening) {
        if (clip == null || !PixelMotionPrefs.iconEnabled(clip.getContext())) return;
        Frame frame = new Frame();
        frame.opening = opening;
        FRAMES.put(clip, frame);
    }

    public static void clear(@Nullable ClipIconView clip) {
        if (clip == null) return;
        Frame frame = FRAMES.remove(clip);
        if (frame != null) frame.endGeneration++;
    }

    public static void clearOpeningFade(@Nullable View icon) {
        if (icon != null) OPENING_FADES.remove(icon);
    }

    public static void markFastFinish(@Nullable ClipIconView clip) {
        Frame frame = clip == null ? null : FRAMES.get(clip);
        if (frame != null) {
            frame.fastFinish = true;
            frame.endGeneration++;
        }
    }

    /**
     * Hooked from {@link FloatingIconView#update}. May force alpha / shape params so layered
     * draw owns the reveal. Returns adjusted alpha (or the input when unchanged).
     */
    public static float onFloatingUpdate(@Nullable FloatingIconView icon,
            @Nullable ClipIconView clip, float alpha, RectF rect, float progress,
            float shapeProgressStart, boolean isOpening, boolean adaptive, boolean folder,
            @Nullable Drawable foreground, @Nullable Drawable background,
            float[] shapeOut /* length>=1, shapeProgressStart */) {
        if (icon == null || clip == null || !PixelMotionPrefs.iconEnabled(icon.getContext())) {
            return alpha;
        }
        Frame frame = FRAMES.get(clip);
        if (frame == null && isOpening) {
            frame = new Frame();
            frame.opening = true;
            FRAMES.put(clip, frame);
        }
        if (frame == null) return alpha;
        frame.opening |= isOpening;
        // Splash coordination (scope 4): keep a null-safe hook until Splash lands.
        if (frame.opening && splashNativeFrame(icon)) {
            frame.ready = false;
            return alpha;
        }
        frame.ready = icon.isLaidOut() && icon.getVisibility() == View.VISIBLE
                && adaptive && !folder && foreground != null && background != null;
        if (!frame.ready) return alpha;
        frame.progress = progress;
        if (!frame.opening) {
            if (!frame.tailStarted) frame.throwSpring.onUpdate(rect, icon);
            RectF target = icon.getPositionOutForPixelMotion();
            frame.current.set(rect);
            if (target != null) frame.target.set(target);
            frame.owner = new WeakReference<>(icon);
            if (!frame.clockReady) {
                frame.clockReady = true;
                frame.tailDurationScale = animatorDurationScale();
            }
        }
        float coverage = frame.opening
                ? MotionCurve.openingBackgroundCoverage(frame.progress)
                : MotionCurve.backgroundCoverage(frame.progress);
        frame.coverage = Math.round(255f * coverage);
        if (!frame.opening || !OPENING_FADES.containsKey(icon)) {
            if (shapeOut != null && shapeOut.length > 0) shapeOut[0] = 0.85f;
            return 1f;
        }
        return alpha;
    }

    /** @return true when stock draw should skip fg/bg (layered composite runs after). */
    public static boolean beforeDraw(@Nullable ClipIconView clip, @Nullable Drawable foreground,
            @Nullable Drawable background, @Nullable Rect finalBounds) {
        Frame frame = clip == null ? null : FRAMES.get(clip);
        if (frame == null || !frame.ready || foreground == null || background == null) {
            return false;
        }
        frame.foreground = foreground;
        frame.background = background;
        if (!frame.opening && finalBounds != null) {
            if (advanceForeground(frame, finalBounds)) {
                clip.postInvalidateOnAnimation();
            }
        }
        return true;
    }

    public static void afterDraw(@Nullable ClipIconView clip, Canvas canvas,
            @Nullable PathWrapper clipPath, @Nullable Rect finalBounds) {
        Frame frame = clip == null ? null : FRAMES.get(clip);
        if (frame == null) return;
        Drawable fg = frame.foreground;
        Drawable bg = frame.background;
        frame.foreground = frame.background = null;
        if (fg == null || bg == null || finalBounds == null) return;

        int save = canvas.save();
        try {
            if (clipPath != null) {
                Path path = clipPath.getPath();
                if (path != null) canvas.clipPath(path);
            }
            drawBackground(canvas, bg, frame.coverage);
            Rect centered = fg.getBounds();
            canvas.translate(finalBounds.left - centered.left, finalBounds.top - centered.top);
            if (!frame.opening) {
                canvas.translate(frame.tailX, frame.tailY);
            }
            fg.draw(canvas);
        } finally {
            canvas.restoreToCount(save);
        }
    }

    /**
     * @return true if {@link FloatingIconView#onAnimationEnd} should wait for landing settle.
     */
    public static boolean shouldDeferAnimationEnd(@Nullable FloatingIconView icon,
            @Nullable ClipIconView clip, Animator animator) {
        if (icon == null || clip == null || !PixelMotionPrefs.iconEnabled(icon.getContext())) {
            return false;
        }
        Frame frame = FRAMES.get(clip);
        if (frame == null || frame.opening || frame.fastFinish || !frame.tailStarted
                || frame.tailSettled || icon.getWindowToken() == null) {
            return false;
        }
        long generation = ++frame.endGeneration;
        long deadline = System.nanoTime()
                + (long) (520_000_000L * frame.tailDurationScale);
        return icon.postDelayed(
                new FinishAfterLanding(icon, clip, frame, animator, generation, deadline), 16L);
    }

    /** Optional Splash hook; returns false until Splash scope registers a provider. */
    private static boolean splashNativeFrame(View icon) {
        return false;
    }

    private static float animatorDurationScale() {
        try {
            return (Float) ValueAnimator.class.getDeclaredMethod("getDurationScale").invoke(null);
        } catch (Throwable ignored) {
            return 1f;
        }
    }

    private static boolean advanceForeground(Frame frame, Rect base) {
        View owner = frame.owner == null ? null : frame.owner.get();
        if (owner == null || frame.target.isEmpty()) {
            boolean active = frame.throwSpring.advance();
            frame.tailX = frame.throwSpring.x();
            frame.tailY = frame.throwSpring.y();
            return active;
        }
        long now = System.nanoTime();
        float durationScale = frame.tailDurationScale;
        float dt = frame.lastDrawNanos == 0L || durationScale <= 0f ? 0f
                : (now - frame.lastDrawNanos) / 1_000_000_000f / durationScale;
        frame.lastDrawNanos = now;
        float scaleX = Math.max(.001f, owner.getScaleX());
        float scaleY = Math.max(.001f, owner.getScaleY());
        float bodyX = frame.current.left + scaleX * base.exactCenterX();
        float bodyY = frame.current.top + scaleY * base.exactCenterY();
        float finalX = frame.target.left + base.exactCenterX();
        float finalY = frame.target.top + base.exactCenterY();
        if (!frame.tailStarted) {
            boolean active = frame.throwSpring.advance();
            frame.tailX = frame.throwSpring.x();
            frame.tailY = frame.throwSpring.y();
            float foregroundX = bodyX + scaleX * frame.tailX;
            float foregroundY = bodyY + scaleY * frame.tailY;
            float dx = frame.target.left - frame.current.left;
            float dy = frame.target.top - frame.current.top;
            float distance = (float) Math.hypot(dx, dy);
            boolean validSample = frame.sampleReady && dt >= .0005f && dt <= .1f;
            boolean approaching = frame.sampleReady && distance < frame.lastDistance - .1f;
            boolean iconSize = frame.current.width() <= frame.target.width() * 1.15f
                    && frame.current.height() <= frame.target.height() * 1.15f;
            float threshold = Math.min(frame.target.width(), frame.target.height()) * .22f;
            if (validSample && approaching && iconSize && distance <= threshold) {
                float vx = (foregroundX - frame.sampleX) / dt;
                float vy = (foregroundY - frame.sampleY) / dt;
                float speed = (float) Math.hypot(vx, vy);
                if (speed > .001f) {
                    frame.landingDirectionX = vx / speed;
                    frame.landingDirectionY = vy / speed;
                    frame.landingSpring.start(foregroundX - finalX, foregroundY - finalY, vx, vy);
                    frame.tailStartNanos = now;
                    frame.tailStarted = true;
                }
            }
            frame.sampleX = foregroundX;
            frame.sampleY = foregroundY;
            frame.lastDistance = distance;
            frame.sampleReady = true;
            return active || frame.tailStarted;
        }

        boolean active = frame.landingSpring.advance(Math.max(0f, dt));
        frame.tailX = (finalX + frame.landingSpring.x() - bodyX) / scaleX;
        frame.tailY = (finalY + frame.landingSpring.y() - bodyY) / scaleY;
        float projectedVelocity = frame.landingSpring.velocityX() * frame.landingDirectionX
                + frame.landingSpring.velocityY() * frame.landingDirectionY;
        if (!frame.tailPeaked && projectedVelocity <= 0f) {
            frame.tailPeaked = true;
            frame.landingSpring.settle();
        }
        if (!frame.tailSettled && frame.landingSpring.isSettled()) {
            frame.tailSettled = true;
        }
        return active;
    }

    private static void drawBackground(Canvas canvas, Drawable background, int coverage) {
        if (coverage == 0) return;
        if (coverage == 255) {
            background.draw(canvas);
            return;
        }
        Rect bounds = background.getBounds();
        int layer = canvas.saveLayerAlpha(bounds.left, bounds.top, bounds.right, bounds.bottom,
                coverage);
        try {
            background.draw(canvas);
        } finally {
            canvas.restoreToCount(layer);
        }
    }

    private static final class FinishAfterLanding implements Runnable {
        private final WeakReference<FloatingIconView> icon;
        private final ClipIconView child;
        private final Frame frame;
        private final Animator animator;
        private final long generation;
        private final long deadline;

        FinishAfterLanding(FloatingIconView icon, ClipIconView child, Frame frame,
                Animator animator, long generation, long deadline) {
            this.icon = new WeakReference<>(icon);
            this.child = child;
            this.frame = frame;
            this.animator = animator;
            this.generation = generation;
            this.deadline = deadline;
        }

        @Override
        public void run() {
            FloatingIconView view = icon.get();
            if (view == null || FRAMES.get(child) != frame || frame.endGeneration != generation) {
                return;
            }
            if (!frame.tailSettled && System.nanoTime() < deadline) {
                if (view.postDelayed(this, 16L)) return;
            }
            view.onAnimationEndForPixelMotion(animator);
        }
    }

    private static final class Frame {
        boolean ready;
        boolean opening;
        boolean sampleReady;
        boolean tailStarted;
        boolean tailSettled;
        boolean fastFinish;
        boolean clockReady;
        boolean tailPeaked;
        int endGeneration;
        int coverage;
        float progress;
        float lastDistance;
        float tailX;
        float tailY;
        float sampleX;
        float sampleY;
        float landingDirectionX;
        float landingDirectionY;
        float tailDurationScale = 1f;
        long lastDrawNanos;
        long tailStartNanos;
        WeakReference<View> owner;
        final RectF current = new RectF();
        final RectF target = new RectF();
        final A10ForegroundSpring throwSpring = new A10ForegroundSpring();
        final LandingForegroundSpring landingSpring = new LandingForegroundSpring();
        Drawable foreground;
        Drawable background;
    }
}

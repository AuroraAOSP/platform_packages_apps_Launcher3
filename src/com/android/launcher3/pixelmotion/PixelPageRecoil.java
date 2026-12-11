/*
 * SPDX-FileCopyrightText: 2026 AuroraOS
 * SPDX-License-Identifier: Apache-2.0
 *
 * Ported from PixelMotionSuite PageRecoil @ a44acb2 (checklist §3).
 * Workspace assigns {@link #createScroller} and calls the snap/touch hooks.
 */
package com.android.launcher3.pixelmotion;

import android.content.Context;
import android.view.animation.Interpolator;
import android.widget.OverScroller;

/** Workspace page snap overshoot that preserves destination and interruption. */
public final class PixelPageRecoil {
    /** Reduce previous page-turn overshoot by a further 15%: .9 * .85. */
    public static final float RECOIL_SCALE = .765f;

    private PixelPageRecoil() {}

    public static OverScroller createScroller(Context context, Interpolator stock) {
        return wrap(context, stock);
    }

    /** Same as {@link #createScroller}; assigned to {@code mScroller} from patched Workspace. */
    public static OverScroller wrap(Context context, Interpolator stock) {
        return new Scroller(context, new Curve(stock));
    }

    /**
     * Patched {@code snapToPage(..., duration, immediate)} calls this before {@code startScroll}.
     *
     * @return custom snap duration in ms, or {@code -1} to keep stock duration and no recoil
     */
    public static int beforeSnapToPage(OverScroller scroller, SnapRequest request) {
        if (request == null || request.disqualified()) return -1;
        int overshoot = prepareSnap(scroller, request.sourcePage, request.targetPage,
                request.direction, request.endScroll, request.delta, request.pageWidth,
                request.spaceBeyond, request.releasePxPerSec, request.edge);
        if (overshoot <= 0) return -1;
        if (!(scroller instanceof Scroller)) return -1;
        Snap snap = ((Scroller) scroller).pending;
        return snap != null ? snap.spring.durationMs : -1;
    }

    public static void clearPendingSnap(OverScroller scroller) {
        if (scroller instanceof Scroller) ((Scroller) scroller).pending = null;
    }

    public static void markReleasing(OverScroller scroller) {
        if (scroller instanceof Scroller) ((Scroller) scroller).releasing = true;
    }

    public static void clearReleasing(OverScroller scroller) {
        if (scroller instanceof Scroller) ((Scroller) scroller).releasing = false;
    }

    /**
     * @return overshoot pixels to apply along {@code direction}, or 0 to keep stock snap
     */
    public static int prepareSnap(OverScroller scroller, int sourcePage, int targetPage,
            int direction, int endScroll, int delta, int pageWidth, int spaceBeyond,
            float releasePxPerSec, boolean edge) {
        if (!(scroller instanceof Scroller) || !((Scroller) scroller).releasing) return 0;
        if (sourcePage == targetPage || direction == 0 || pageWidth <= 0) return 0;
        if (direction != Integer.signum(delta)) return 0;
        PrismMotionConfig.PageRecoil cfg = PrismMotionConfig.current().pageRecoil;
        if (cfg.overshootTension <= 0f || cfg.maxOvershootFraction <= 0f) return 0;
        int overshoot = MotionCurve.pageOvershoot(pageWidth, spaceBeyond, releasePxPerSec);
        int maxByFrac = Math.round(pageWidth * cfg.maxOvershootFraction);
        overshoot = Math.min(overshoot, Math.min(Math.abs(delta) / 3, maxByFrac));
        overshoot = Math.round(overshoot * RECOIL_SCALE * cfg.overshootTension);
        if (overshoot < 3) return 0;
        MotionCurve.PageSpring spring = new MotionCurve.PageSpring(
                Math.abs(delta), overshoot, releasePxPerSec, pageWidth);
        ((Scroller) scroller).pending = new Snap(sourcePage, targetPage, direction, endScroll,
                delta, overshoot, edge, releasePxPerSec, spring);
        return overshoot;
    }

    public static int widenEdgeBound(OverScroller scroller, int bound, boolean maxBound) {
        if (!(scroller instanceof Scroller)) return bound;
        Snap snap = ((Scroller) scroller).curve.active;
        if (snap == null || !snap.edge) return bound;
        if ((maxBound && snap.direction > 0) || (!maxBound && snap.direction < 0)) {
            if (bound == snap.end) {
                snap.widened = true;
                return bound + snap.direction * snap.overshoot;
            }
        }
        return bound;
    }

    public static void restoreEdgeBound(OverScroller scroller) {
        if (!(scroller instanceof Scroller)) return;
        Snap snap = ((Scroller) scroller).curve.active;
        if (snap != null) snap.widened = false;
    }

    public static final class Scroller extends OverScroller {
        final Curve curve;
        boolean releasing;
        Snap pending;

        Scroller(Context context, Curve curve) {
            super(context, curve);
            this.curve = curve;
        }

        @Override
        public void startScroll(int startX, int startY, int dx, int dy, int duration) {
            curve.active = pending;
            if (pending != null) duration = pending.spring.durationMs;
            super.startScroll(startX, startY, dx, dy, duration);
        }

        @Override
        public void abortAnimation() {
            super.abortAnimation();
            curve.active = null;
        }

        @Override
        public boolean computeScrollOffset() {
            boolean result = super.computeScrollOffset();
            if (isFinished()) curve.active = null;
            return result;
        }
    }

    private static final class Curve implements Interpolator {
        final Interpolator stock;
        Snap active;

        Curve(Interpolator stock) {
            this.stock = stock;
        }

        @Override
        public float getInterpolation(float t) {
            Snap snap = active;
            if (snap == null) return stock.getInterpolation(t);
            float travel = snap.spring.fraction(t);
            if (t > 0f && t < 1f && Math.round(travel * snap.delta) == snap.delta) {
                return (snap.delta + (travel < 1f ? -snap.direction : snap.direction))
                        / (float) snap.delta;
            }
            return travel;
        }
    }

    /** Values extracted in patched {@code Workspace.snapToPage} (same package as {@code PagedView}). */
    public static final class SnapRequest {
        public boolean eligible;
        public int sourcePage;
        public int targetPage;
        public int direction;
        public int endScroll;
        public int delta;
        public int pageWidth;
        public int spaceBeyond;
        public float releasePxPerSec;
        public boolean edge;

        public boolean disqualified() {
            return !eligible;
        }
    }

    private static final class Snap {
        final int source;
        final int target;
        final int direction;
        final int end;
        final int delta;
        final int overshoot;
        final boolean edge;
        final float release;
        final MotionCurve.PageSpring spring;
        boolean widened;

        Snap(int source, int target, int direction, int end, int delta, int overshoot,
                boolean edge, float release, MotionCurve.PageSpring spring) {
            this.source = source;
            this.target = target;
            this.direction = direction;
            this.end = end;
            this.delta = delta;
            this.overshoot = overshoot;
            this.edge = edge;
            this.release = release;
            this.spring = spring;
        }
    }
}

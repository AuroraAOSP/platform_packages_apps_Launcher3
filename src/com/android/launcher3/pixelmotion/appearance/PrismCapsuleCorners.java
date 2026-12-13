/*
 * SPDX-FileCopyrightText: 2025 Kyant
 * SPDX-FileCopyrightText: 2026 AuroraAOSP
 * SPDX-License-Identifier: Apache-2.0
 *
 * Continuous-curvature (G2) Capsule superellipse path ported from PixelMotionSuite v2.6 / Kyant Capsule,
 * parameterized by Prism Engine `system.motion.v1` (`appearance`).
 */
package com.android.launcher3.pixelmotion.appearance;

import android.graphics.Outline;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;
import android.view.ViewOutlineProvider;

import androidx.annotation.NonNull;

import com.android.launcher3.pixelmotion.PrismMotionConfig;

/**
 * Builds G2-smooth continuous-curvature rounded rectangles (squircle/capsule corners)
 * and provides a reusable {@link ViewOutlineProvider} driven by {@link PrismMotionConfig.Appearance}.
 */
public final class PrismCapsuleCorners {
    private static final double BASE_EXTENSION = 0.5286651;
    private static final double ARC_FRACTION = 5.0 / 9.0;
    private static final double ARC_CURVATURE = 1.0732051;
    private static final double SQRT_HALF = Math.sqrt(0.5);

    private final RectF mArc = new RectF();
    private final Bezier mEnter = new Bezier();
    private final Bezier mExit = new Bezier();

    private static final ThreadLocal<PrismCapsuleCorners> SCRATCH =
            ThreadLocal.withInitial(PrismCapsuleCorners::new);

    private PrismCapsuleCorners() {}

    public static void setPath(@NonNull Path path, @NonNull RectF bounds,
            float tl, float tr, float br, float bl, float smoothness) {
        SCRATCH.get().build(path, bounds, tl, tr, br, bl, smoothness);
    }

    public static void setUniformPath(@NonNull Path path, @NonNull RectF bounds,
            float radiusPx, float smoothness) {
        SCRATCH.get().build(path, bounds, radiusPx, radiusPx, radiusPx, radiusPx, smoothness);
    }

    /** Keeps a visible straight edge on small icon boxes even at a large system radius. */
    public static float iconRadius(float radiusPx, float width, float height) {
        return Math.min(radiusPx, Math.min(width, height) * 0.4f);
    }

    /** Applies a continuous-curvature outline to [view] using the given radius and smoothness. */
    public static void applyOutline(@NonNull View view, float radiusPx, float smoothness) {
        final float clampedSmooth = Math.max(0f, Math.min(1f, smoothness));
        view.setOutlineProvider(new ViewOutlineProvider() {
            private final Path mPath = new Path();
            private final RectF mBounds = new RectF();

            @Override
            public void getOutline(View v, Outline outline) {
                int w = v.getWidth();
                int h = v.getHeight();
                if (w <= 0 || h <= 0) return;
                if (radiusPx <= 0.5f) {
                    outline.setRect(0, 0, w, h);
                    return;
                }
                if (clampedSmooth <= 0.05f) {
                    outline.setRoundRect(0, 0, w, h, Math.min(radiusPx, Math.min(w, h) * 0.5f));
                    return;
                }
                mBounds.set(0f, 0f, w, h);
                setUniformPath(mPath, mBounds, radiusPx, clampedSmooth);
                outline.setPath(mPath);
            }
        });
        view.setClipToOutline(true);
    }

    /** Applies Prism `appearance` continuous corners to a launcher surface (dock, qsb, card). */
    public static void applyFromPrism(@NonNull View view, float fallbackRadiusDp) {
        PrismMotionConfig.Appearance app = PrismMotionConfig.current(view.getContext()).appearance;
        float density = view.getResources().getDisplayMetrics().density;
        float radiusDp = app.enabled ? app.cornerRadiusDp : fallbackRadiusDp;
        float smoothness = (app.enabled && app.continuousCorners) ? app.smoothness : 0f;
        applyOutline(view, radiusDp * density, smoothness);
    }

    private void build(Path path, RectF bounds, float tl, float tr, float br, float bl,
            float smoothness) {
        path.rewind();
        if (bounds.isEmpty()) return;
        double halfWidth = bounds.width() * 0.5;
        double halfHeight = bounds.height() * 0.5;
        double maxRadius = Math.min(halfWidth, halfHeight);
        double topLeft = clampRadius(tl, maxRadius);
        double topRight = clampRadius(tr, maxRadius);
        double bottomRight = clampRadius(br, maxRadius);
        double bottomLeft = clampRadius(bl, maxRadius);
        if (topLeft + topRight + bottomRight + bottomLeft == 0.0) {
            path.addRect(bounds, Path.Direction.CW);
            return;
        }
        double extScale = Math.max(0.05, Math.min(1.0, smoothness));
        double ext = BASE_EXTENSION * extScale;
        double capExt = ext * 0.75;
        if (topLeft == maxRadius && topRight == maxRadius
                && bottomRight == maxRadius && bottomLeft == maxRadius) {
            if (halfWidth == halfHeight) {
                path.addOval(bounds, Path.Direction.CW);
            } else if (halfWidth > halfHeight) {
                cap(path, bounds.right - maxRadius, bounds.top + maxRadius, maxRadius,
                        halfWidth, 0, true, capExt);
                cap(path, bounds.left + maxRadius, bounds.bottom - maxRadius, maxRadius,
                        halfWidth, 2, false, capExt);
            } else {
                cap(path, bounds.right - maxRadius, bounds.bottom - maxRadius, maxRadius,
                        halfHeight, 1, true, capExt);
                cap(path, bounds.left + maxRadius, bounds.top + maxRadius, maxRadius,
                        halfHeight, 3, false, capExt);
            }
        } else {
            corner(path, bounds.right - topRight, bounds.top + topRight, topRight,
                    halfWidth, halfHeight, 0, true, ext, capExt);
            corner(path, bounds.right - bottomRight, bounds.bottom - bottomRight, bottomRight,
                    halfHeight, halfWidth, 1, false, ext, capExt);
            corner(path, bounds.left + bottomLeft, bounds.bottom - bottomLeft, bottomLeft,
                    halfWidth, halfHeight, 2, false, ext, capExt);
            corner(path, bounds.left + topLeft, bounds.top + topLeft, topLeft,
                    halfHeight, halfWidth, 3, false, ext, capExt);
        }
        path.close();
    }

    private static double clampRadius(float value, double max) {
        return Float.isFinite(value) ? Math.max(0.0, Math.min(value, max)) : 0.0;
    }

    private void corner(Path path, double cx, double cy, double radius,
            double enterRoom, double exitRoom, int edge, boolean first,
            double ext, double capExt) {
        if (radius == 0.0) {
            start(path, cx, cy, first);
            return;
        }
        double enterRatio = ratio(enterRoom, radius, ext);
        double exitRatio = ratio(exitRoom, radius, ext);
        double cornerRatio = Math.min(enterRatio, exitRatio);
        double extension = capExt + (ext - capExt) * cornerRatio;
        double sweep = 90.0 * ARC_FRACTION * cornerRatio;
        double angle = (90.0 - sweep) * 0.5;
        double curvature = 1.0 + (ARC_CURVATURE - 1.0) * cornerRatio;
        mEnter.resolve(extension * enterRatio, angle, curvature);
        mExit.resolve(extension * exitRatio, angle, curvature);

        int tx = tangentX(edge), ty = tangentY(edge);
        int nx = -ty, ny = tx;
        forward(path, cx - radius * nx, cy - radius * ny, tx, ty, radius, mEnter, first);
        double arcOffset = radius * (1.0 - 1.0 / curvature) * SQRT_HALF;
        appendArc(path, cx + (tx - nx) * arcOffset, cy + (ty - ny) * arcOffset,
                radius / curvature, edge * 90.0 - 90.0 + angle, sweep);
        reverse(path, cx + radius * tx, cy + radius * ty, -nx, -ny, radius, mExit);
    }

    private void cap(Path path, double cx, double cy, double radius,
            double room, int edge, boolean first, double capExt) {
        double r = ratio(room, radius, capExt);
        mEnter.resolve(capExt * r, 45.0, 1.0);
        int tx = tangentX(edge), ty = tangentY(edge);
        int nx = -ty, ny = tx;
        forward(path, cx - radius * nx, cy - radius * ny, tx, ty, radius, mEnter, first);
        appendArc(path, cx, cy, radius, edge * 90.0 - 45.0, 45.0);
        appendArc(path, cx, cy, radius, edge * 90.0, 45.0);
        reverse(path, cx + radius * nx, cy + radius * ny, tx, ty, radius, mEnter);
    }

    private static double ratio(double room, double radius, double extension) {
        if (extension <= 1e-6) return 0.0;
        return Math.max(0.0, Math.min(1.0, (room / radius - 1.0) / extension));
    }

    private static int tangentX(int edge) {
        return edge == 0 ? 1 : edge == 2 ? -1 : 0;
    }

    private static int tangentY(int edge) {
        return edge == 1 ? 1 : edge == 3 ? -1 : 0;
    }

    private static void start(Path path, double x, double y, boolean first) {
        if (first) path.moveTo((float) x, (float) y);
        else path.lineTo((float) x, (float) y);
    }

    private static void forward(Path path, double x, double y, int tx, int ty,
            double r, Bezier curve, boolean first) {
        start(path, x + tx * r * curve.start, y + ty * r * curve.start, first);
        path.cubicTo(
                (float) (x + tx * r * curve.control1),
                (float) (y + ty * r * curve.control1),
                (float) (x + tx * r * curve.control2x - ty * r * curve.control2y),
                (float) (y + ty * r * curve.control2x + tx * r * curve.control2y),
                (float) (x + tx * r * curve.endX - ty * r * curve.endY),
                (float) (y + ty * r * curve.endX + tx * r * curve.endY));
    }

    private static void reverse(Path path, double x, double y, int tx, int ty,
            double r, Bezier curve) {
        path.cubicTo(
                (float) (x + tx * r * curve.control2x + ty * r * curve.control2y),
                (float) (y + ty * r * curve.control2x - tx * r * curve.control2y),
                (float) (x + tx * r * curve.control1),
                (float) (y + ty * r * curve.control1),
                (float) (x + tx * r * curve.start),
                (float) (y + ty * r * curve.start));
    }

    private void appendArc(Path path, double cx, double cy, double radius,
            double angle, double sweep) {
        if (sweep <= 0.0) return;
        mArc.set((float) (cx - radius), (float) (cy - radius),
                (float) (cx + radius), (float) (cy + radius));
        path.arcTo(mArc, (float) angle, (float) sweep, false);
    }

    private static final class Bezier {
        double start, control1, control2x, control2y, endX, endY;

        void resolve(double extension, double degrees, double curvature) {
            double angle = Math.toRadians(degrees);
            double sin = Math.sin(angle), cos = Math.cos(angle);
            double radius = 1.0 / curvature;
            double offset = (1.0 - radius) * SQRT_HALF;
            start = -extension;
            endX = offset + sin * radius;
            endY = 1.0 - offset - cos * radius;
            double endTangent = endY / sin;
            double startTangent = endX - start - endTangent * cos
                    - 1.5 * curvature * endTangent * endTangent / sin;
            control1 = start + Math.max(0.0, startTangent);
            control2x = endX - endTangent * cos;
            control2y = 0.0;
        }
    }
}

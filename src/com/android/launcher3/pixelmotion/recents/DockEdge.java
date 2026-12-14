/*
 * SPDX-FileCopyrightText: 2026 AuroraAOSP
 * SPDX-License-Identifier: Apache-2.0
 *
 * Ported from PixelMotionSuite v2.6 (PoweredBySaintDiana) DockEdge,
 * parameterized by Prism Engine `system.motion.v1` (`recentsDock.edgeMode`).
 */
package com.android.launcher3.pixelmotion.recents;

import android.graphics.Rect;
import android.view.Gravity;

/**
 * Maps screen-bottom (portrait) or screen-right/left/top (rotated landscape/seascape)
 * to DragLayer container edges, honoring Prism `system.motion.v1` `recentsDock.edgeMode`
 * (`auto` / `bottom` / `right` / `left` / `top`).
 */
public final class DockEdge {
    public static final int EDGE_BOTTOM = 0;
    public static final int EDGE_RIGHT = 1;
    public static final int EDGE_LEFT = 2;
    public static final int EDGE_TOP = 3;

    private DockEdge() {}

    /**
     * Resolves the exact DragLayer edge using upstream PixelMotionSuite's
     * `(touchRotation - bufferRotation) & 3` formula so portrait-locked Launcher3 with
     * rotated RecentsView places the dock on the true physical bottom/right edge.
     */
    public static int resolve(String edgeMode, int touchRotation, int bufferRotation,
            int hostWidth, int hostHeight) {
        if ("bottom".equals(edgeMode)) return EDGE_BOTTOM;
        if ("right".equals(edgeMode)) return EDGE_RIGHT;
        if ("left".equals(edgeMode)) return EDGE_LEFT;
        if ("top".equals(edgeMode)) return EDGE_TOP;

        // Portrait orientation in Recents -> bottom edge
        if ((touchRotation & 1) == 0) {
            if (hostWidth > hostHeight && hostHeight > 0) {
                return EDGE_RIGHT;
            }
            return EDGE_BOTTOM;
        }
        // Landscape/seascape in Recents: map physical screen-right into buffer coordinates.
        switch ((touchRotation - bufferRotation) & 3) {
            case 0:
                return EDGE_RIGHT;
            case 1:
                return EDGE_BOTTOM;
            case 2:
                return EDGE_LEFT;
            default:
                return EDGE_TOP;
        }
    }

    /** Legacy 4-arg overload retained for compatibility. */
    public static int resolve(String edgeMode, int recentsRotation, int hostWidth, int hostHeight) {
        return resolve(edgeMode, recentsRotation, 0, hostWidth, hostHeight);
    }

    public static boolean isVerticalBar(int edge) {
        return edge == EDGE_RIGHT || edge == EDGE_LEFT;
    }

    public static int layoutGravity(int edge) {
        switch (edge) {
            case EDGE_RIGHT:
                return Gravity.RIGHT | Gravity.CENTER_VERTICAL;
            case EDGE_LEFT:
                return Gravity.LEFT | Gravity.CENTER_VERTICAL;
            case EDGE_TOP:
                return Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            default:
                return Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        }
    }

    public static int insetForEdge(int edge, Rect insets) {
        if (insets == null) return 0;
        switch (edge) {
            case EDGE_RIGHT:
                return Math.max(0, insets.right);
            case EDGE_LEFT:
                return Math.max(0, insets.left);
            case EDGE_TOP:
                return Math.max(0, insets.top);
            default:
                return Math.max(0, insets.bottom);
        }
    }

    /** Center the icon row in the native target card's unused outer strip. */
    public static int centeredInset(int edge, int width, int height,
            int left, int top, int right, int bottom,
            int barThickness, int maxInset, int fallback) {
        int limit = Math.max(0, maxInset);
        int previous = Math.max(0, Math.min(limit, fallback));
        if (width <= 0 || height <= 0 || barThickness <= 0 || left < 0 || top < 0
                || right <= left || bottom <= top || right > width || bottom > height) {
            return previous;
        }
        int gap;
        switch (edge) {
            case EDGE_RIGHT:
                gap = width - right;
                break;
            case EDGE_LEFT:
                gap = left;
                break;
            case EDGE_TOP:
                gap = top;
                break;
            default:
                gap = height - bottom;
                break;
        }
        if (gap <= barThickness) return previous;
        return Math.max(0, Math.min(limit, Math.round((gap - barThickness) * 0.5f)));
    }

    /** Normalized off-screen slide direction along X for enter/exit animation. */
    public static float slideOutX(int edge, float viewWidth, float marginPx) {
        if (edge == EDGE_RIGHT) return viewWidth + marginPx;
        if (edge == EDGE_LEFT) return -(viewWidth + marginPx);
        return 0f;
    }

    /** Normalized off-screen slide direction along Y for enter/exit animation. */
    public static float slideOutY(int edge, float viewHeight, float marginPx) {
        if (edge == EDGE_BOTTOM) return viewHeight + marginPx;
        if (edge == EDGE_TOP) return -(viewHeight + marginPx);
        return 0f;
    }
}

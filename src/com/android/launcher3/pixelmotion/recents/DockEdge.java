/*
 * SPDX-FileCopyrightText: 2026 AuroraOS
 * SPDX-License-Identifier: Apache-2.0
 *
 * Ported from PixelMotionSuite (PoweredBySaintDiana) @ a44acb2.
 */
package com.android.launcher3.pixelmotion.recents;

import android.view.Gravity;
import android.view.Surface;

/**
 * Maps screen-right (in landscape) or screen-bottom (in portrait) to host container edges,
 * honoring Prism `system.motion.v1` `recentsDock.edgeMode` (`auto` / `bottom` / `right`).
 */
public final class DockEdge {
    public static final int EDGE_BOTTOM = 0;
    public static final int EDGE_RIGHT = 1;

    private DockEdge() {}

    public static int resolve(String edgeMode, int recentsRotation, int hostWidth, int hostHeight) {
        if ("bottom".equals(edgeMode)) return EDGE_BOTTOM;
        if ("right".equals(edgeMode)) return EDGE_RIGHT;
        boolean landscape = recentsRotation == Surface.ROTATION_90
                || recentsRotation == Surface.ROTATION_270
                || (hostWidth > hostHeight && hostHeight > 0);
        return landscape ? EDGE_RIGHT : EDGE_BOTTOM;
    }

    public static boolean isVerticalBar(int edge) {
        return edge == EDGE_RIGHT;
    }

    public static int layoutGravity(int edge) {
        return edge == EDGE_RIGHT
                ? (Gravity.END | Gravity.CENTER_VERTICAL)
                : (Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
    }

    /** Normalized off-screen slide direction along X or Y for enter/exit animation. */
    public static float slideOutX(int edge, float viewWidth, float marginPx) {
        return edge == EDGE_RIGHT ? (viewWidth + marginPx) : 0f;
    }

    public static float slideOutY(int edge, float viewHeight, float marginPx) {
        return edge == EDGE_BOTTOM ? (viewHeight + marginPx) : 0f;
    }
}

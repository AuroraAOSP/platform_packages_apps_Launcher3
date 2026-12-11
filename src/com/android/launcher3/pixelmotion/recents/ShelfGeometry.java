/*
 * SPDX-FileCopyrightText: 2026 AuroraOS
 * SPDX-License-Identifier: Apache-2.0
 *
 * Ported from PixelMotionSuite (PoweredBySaintDiana) @ a44acb2.
 */
package com.android.launcher3.pixelmotion.recents;

/** Fits a task card rect above the overview dock shelf without distorting aspect ratio. */
public final class ShelfGeometry {
    private ShelfGeometry() {}

    public static int[] fit(int left, int top, int right, int bottom, int minTop, int bottomLimit) {
        int width = right - left;
        int height = bottom - top;
        if (width <= 0 || height <= 0 || bottomLimit <= minTop || bottom <= bottomLimit) {
            return new int[]{left, top, right, bottom};
        }
        int overflow = bottom - bottomLimit;
        if (top - overflow >= minTop) {
            return new int[]{left, top - overflow, right, bottomLimit};
        }
        int fittedHeight = bottomLimit - minTop;
        int fittedWidth = Math.max(1, Math.round(width * ((float) fittedHeight / height)));
        int fittedLeft = Math.round((left + right - fittedWidth) * .5f);
        return new int[]{fittedLeft, minTop, fittedLeft + fittedWidth, bottomLimit};
    }
}

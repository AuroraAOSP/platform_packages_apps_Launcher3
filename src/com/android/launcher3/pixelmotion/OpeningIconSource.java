/*
 * SPDX-FileCopyrightText: 2026 AuroraOS
 * SPDX-License-Identifier: Apache-2.0
 *
 * Ported from PixelMotionSuite (PoweredBySaintDiana) @ a44acb2.
 */
package com.android.launcher3.pixelmotion;

import android.graphics.Rect;
import android.graphics.RectF;
import android.view.View;
import android.view.ViewParent;
import android.view.WindowInsets;

import com.android.launcher3.BubbleTextView;
import com.android.launcher3.Hotseat;
import com.android.launcher3.Workspace;
import com.android.launcher3.allapps.ActivityAllAppsContainerView;

/** Identifies full-screen launcher icon opens eligible for Launcher 701 timing. */
public final class OpeningIconSource {
    private OpeningIconSource() {}

    public static boolean matches(View icon, Rect target, RectF source) {
        if (!(icon instanceof BubbleTextView) || icon.getWindowToken() == null || target == null
                || source == null || target.isEmpty() || source.isEmpty() || target.left != 0
                || target.top != 0
                || Math.min(target.width(), target.height())
                        <= Math.max(source.width(), source.height())) {
            return false;
        }
        View root = icon.getRootView();
        WindowInsets insets = root.getRootWindowInsets();
        int bottomInset = insets == null ? 0 : insets.getStableInsetBottom();
        if (root.getWidth() != target.width() || target.height() > root.getHeight()
                || root.getHeight() - target.height() > bottomInset) {
            return false;
        }
        for (ViewParent parent = icon.getParent(); parent instanceof View;
                parent = parent.getParent()) {
            if (parent instanceof Workspace || parent instanceof Hotseat
                    || parent instanceof ActivityAllAppsContainerView) {
                return true;
            }
        }
        return false;
    }
}
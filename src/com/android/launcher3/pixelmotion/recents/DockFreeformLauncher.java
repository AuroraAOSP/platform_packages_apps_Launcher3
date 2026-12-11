/*
 * SPDX-FileCopyrightText: 2026 AuroraOS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.pixelmotion.recents;

import android.app.ActivityOptions;
import android.app.WindowConfiguration;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.util.DisplayMetrics;
import android.util.Log;

import com.android.launcher3.pixelmotion.PixelMotionPrefs;

/**
 * Native replacement for PixelMotionSuite's external `NativeWindowBridge`:
 * launches Overview Dock apps in freeform mode when enabled and supported, and
 * falls back cleanly to standard fullscreen launch otherwise.
 */
public final class DockFreeformLauncher {
    private static final String TAG = "DockFreeformLauncher";

    private DockFreeformLauncher() {}

    public static void launch(Context context, Intent baseIntent) {
        if (context == null || baseIntent == null) return;
        Intent intent = new Intent(baseIntent);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        if (PixelMotionPrefs.recentsFloatEnabled(context)) {
            try {
                ActivityOptions options = ActivityOptions.makeBasic();
                options.setLaunchWindowingMode(WindowConfiguration.WINDOWING_MODE_FREEFORM);
                options.setLaunchBounds(computeFreeformBounds(context));
                context.startActivity(intent, options.toBundle());
                return;
            } catch (Throwable error) {
                Log.w(TAG, "Freeform launch unavailable, falling back to normal launch", error);
            }
        }
        try {
            Intent normal = new Intent(baseIntent);
            normal.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(normal);
        } catch (Throwable error) {
            Log.w(TAG, "Failed to launch dock app", error);
        }
    }

    private static Rect computeFreeformBounds(Context context) {
        DisplayMetrics dm = context.getResources().getDisplayMetrics();
        int w = dm.widthPixels;
        int h = dm.heightPixels;
        int targetW = Math.round(Math.min(w, h) * 0.78f);
        int targetH = Math.round(Math.max(w, h) * 0.56f);
        int left = Math.max(0, (w - targetW) / 2);
        int top = Math.max(0, (h - targetH) / 2);
        return new Rect(left, top, left + targetW, top + targetH);
    }
}

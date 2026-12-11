/*
 * SPDX-FileCopyrightText: 2026 AuroraOS
 * SPDX-License-Identifier: Apache-2.0
 *
 * Ported from PixelMotionSuite (PoweredBySaintDiana) @ a44acb2.
 */
package com.android.launcher3.pixelmotion.splash;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;

import androidx.annotation.Nullable;

import com.android.launcher3.BubbleTextView;
import com.android.launcher3.model.data.ItemInfo;
import com.android.launcher3.pixelmotion.PixelMotionPrefs;

/**
 * Extracts AdaptiveIconDrawable background dominant color & foreground pixels on a worker thread
 * when launching an eligible app icon, and sends them to WM Shell via a signature-protected intent.
 */
public final class HomeSplashSender {
    private static final String TAG = "HomeSplashSender";
    private static Handler sWorker;

    private HomeSplashSender() {}

    public static void maybeSend(Context context, @Nullable View v, @Nullable ItemInfo item) {
        if (context == null || !(v instanceof BubbleTextView) || item == null) return;
        if (!PixelMotionPrefs.splashLayersEnabled(context)) return;
        if (!Process.myUserHandle().equals(item.user)) return;
        if (!SplashPolicy.isEligibleLauncherApp(item.container, item.itemType)) return;
        ComponentName target = item.getTargetComponent();
        if (target == null) return;

        Drawable rawIcon = ((BubbleTextView) v).getIcon();
        if (!(rawIcon instanceof AdaptiveIconDrawable)) return;
        AdaptiveIconDrawable adaptive = (AdaptiveIconDrawable) rawIcon;
        Drawable bg = adaptive.getBackground();
        Drawable fg = adaptive.getForeground();
        if (bg == null || fg == null) return;

        Drawable.ConstantState bgState = bg.getConstantState();
        Drawable.ConstantState fgState = fg.getConstantState();
        if (bgState == null || fgState == null) return;

        final Context appContext = context.getApplicationContext();
        final String targetFlat = target.flattenToShortString();
        final long stamp = SystemClock.uptimeMillis();
        worker().post(() -> {
            try {
                Drawable bgCopy = bgState.newDrawable(appContext.getResources()).mutate();
                Drawable fgCopy = fgState.newDrawable(appContext.getResources()).mutate();
                int[] bgPixels = renderPixels(bgCopy, SplashPolicy.SIZE);
                int bgColor = SplashPolicy.dominantBackground(bgPixels);
                if ((bgColor >>> 24) != 255) return;

                int[] fgPixels = renderPixels(fgCopy, SplashPolicy.SIZE);
                if (!SplashPolicy.hasVisibleForeground(fgPixels)) return;

                Intent intent = new Intent(SplashPolicy.ACTION)
                        .setPackage(SplashPolicy.SHELL_PACKAGE)
                        .putExtra("target", targetFlat)
                        .putExtra("time", stamp)
                        .putExtra("background", bgColor)
                        .putExtra("foreground", fgPixels);
                appContext.sendBroadcast(intent, SplashPolicy.PERMISSION);
            } catch (Throwable error) {
                Log.w(TAG, "Splash layer extraction failed for " + targetFlat, error);
            }
        });
    }

    private static int[] renderPixels(Drawable drawable, int size) {
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        drawable.setBounds(0, 0, size, size);
        drawable.draw(canvas);
        int[] pixels = new int[size * size];
        bmp.getPixels(pixels, 0, size, 0, 0, size, size);
        bmp.recycle();
        return pixels;
    }

    private static synchronized Handler worker() {
        if (sWorker == null) {
            HandlerThread thread = new HandlerThread("PrismSplashSender");
            thread.start();
            sWorker = new Handler(thread.getLooper());
        }
        return sWorker;
    }
}

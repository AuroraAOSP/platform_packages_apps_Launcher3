/*
 * SPDX-FileCopyrightText: 2026 AuroraAOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.pixelmotion.recents;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;

import com.android.launcher3.glass.PrismKyantGlass;
import com.android.launcher3.pixelmotion.PrismMotionConfig;
import com.android.launcher3.pixelmotion.appearance.PrismCapsuleCorners;

import java.util.List;

/**
 * Capsule dock view rendered in Overview, parameterized by Prism `system.motion.v1`
 * (`recentsDock` + `appearance.continuousCorners`).
 */
public final class OverviewDockView extends LinearLayout {
    private int mEdge = DockEdge.EDGE_BOTTOM;

    public OverviewDockView(Context context) {
        super(context);
        setGravity(Gravity.CENTER);
        setClipToPadding(false);
        setClipChildren(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    public void bind(List<DockSelectionStore.Entry> entries, int edge,
            PrismMotionConfig.RecentsDock cfg) {
        mEdge = edge;
        setOrientation(DockEdge.isVerticalBar(edge) ? VERTICAL : HORIZONTAL);
        float density = getResources().getDisplayMetrics().density;
        int padH = Math.round(12f * density);
        int padV = Math.round(10f * density);
        setPadding(padH, padV, padH, padV);

        PrismMotionConfig.Appearance app = PrismMotionConfig.current(getContext()).appearance;
        float cornerPx = cfg.cornerRadiusDp * density;
        boolean night = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        Runnable applySolidFallback = () -> {
            GradientDrawable solid = new GradientDrawable();
            solid.setCornerRadius(cornerPx);
            solid.setColor(night ? Color.argb(232, 32, 33, 36) : Color.argb(238, 248, 249, 250));
            setBackground(solid);
        };
        PrismKyantGlass.ensureInitialized(getContext());
        if (cfg.useGlass && PrismKyantGlass.isEnabled(PrismKyantGlass.Scope.RECENTS_DOCK)) {
            setBackground(null);
            PrismKyantGlass.apply(this, PrismKyantGlass.Scope.RECENTS_DOCK, cornerPx,
                    applySolidFallback);
        } else {
            PrismKyantGlass.detach(this);
            applySolidFallback.run();
        }
        if (app.enabled && app.continuousCorners && app.applyToRecents) {
            PrismCapsuleCorners.applyOutline(this, cornerPx, app.smoothness);
        }
        setElevation(8f * density);

        removeAllViews();
        int iconPx = Math.round(cfg.iconSizeDp * density);
        int gapPx = Math.round(10f * density);
        for (int i = 0; i < entries.size(); i++) {
            DockSelectionStore.Entry entry = entries.get(i);
            ImageView iconView = new ImageView(getContext());
            iconView.setImageDrawable(entry.icon);
            iconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iconView.setContentDescription(entry.label);
            iconView.setFocusable(true);
            iconView.setClickable(true);
            LayoutParams lp = new LayoutParams(iconPx, iconPx);
            if (i > 0) {
                if (DockEdge.isVerticalBar(edge)) {
                    lp.topMargin = gapPx;
                } else {
                    lp.leftMargin = gapPx;
                }
            }
            iconView.setLayoutParams(lp);
            iconView.setOnTouchListener((v, ev) -> {
                if (ev.getAction() == MotionEvent.ACTION_DOWN) {
                    v.animate().scaleX(0.90f).scaleY(0.90f).setDuration(90).start();
                } else if (ev.getAction() == MotionEvent.ACTION_UP
                        || ev.getAction() == MotionEvent.ACTION_CANCEL) {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(140).start();
                }
                return false;
            });
            iconView.setOnClickListener(v -> DockFreeformLauncher.launch(getContext(), entry.launchIntent));
            addView(iconView);
        }
    }

    public int getEdge() {
        return mEdge;
    }

    public void applyRevealProgress(float rawProgress, PrismMotionConfig.RecentsDock cfg) {
        float clamped = Math.max(0f, Math.min(1f, rawProgress));
        float eased = cfg.entryCurve.getInterpolation(clamped);
        float density = getResources().getDisplayMetrics().density;
        float margin = Math.max(16f, cfg.bottomMarginDp + 12f) * density;
        float outX = DockEdge.slideOutX(mEdge, Math.max(getWidth(), 72f * density), margin);
        float outY = DockEdge.slideOutY(mEdge, Math.max(getHeight(), 72f * density), margin);
        setTranslationX(outX * (1f - eased));
        setTranslationY(outY * (1f - eased));
        setAlpha(Math.max(0f, Math.min(1f, clamped * 1.4f)));
        setVisibility(clamped > 0.01f ? View.VISIBLE : View.INVISIBLE);
    }
}

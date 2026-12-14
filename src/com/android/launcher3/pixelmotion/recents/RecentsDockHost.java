/*
 * SPDX-FileCopyrightText: 2026 AuroraAOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.pixelmotion.recents;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;

import androidx.annotation.Nullable;

import com.android.launcher3.DeviceProfile;
import com.android.launcher3.Launcher;
import com.android.launcher3.pixelmotion.PixelMotionPrefs;
import com.android.launcher3.pixelmotion.PrismMotionConfig;
import com.android.launcher3.views.BaseDragLayer;

import java.util.List;
import java.util.WeakHashMap;

/**
 * Manages the Overview Dock lifecycle attached to Launcher's DragLayer.
 *
 * Fixes abnormal dock positioning by:
 * 1. Using {@link BaseDragLayer.LayoutParams} with {@code ignoreInsets = true} so DragLayer
 *    never double-applies system insets or misaligns the dock.
 * 2. Reading exact {@link DeviceProfile#getInsets()} and Overview Actions spacing for all 4 edges
 *    (portrait bottom, landscape right/left/top via {@link DockEdge#resolve}).
 * 3. Deferring reveal slide-in until after first layout pass so {@code getWidth()}/{@code getHeight()}
 *    are real pixel dimensions rather than 0.
 */
public final class RecentsDockHost {
    private static final WeakHashMap<Launcher, RecentsDockHost> HOSTS = new WeakHashMap<>();

    private final Launcher mLauncher;
    @Nullable private OverviewDockView mDockView;
    @Nullable private ValueAnimator mAnimator;
    private float mProgress = 0f;
    private boolean mVisible = false;

    private RecentsDockHost(Launcher launcher) {
        mLauncher = launcher;
    }

    public static RecentsDockHost forLauncher(Launcher launcher) {
        RecentsDockHost host = HOSTS.get(launcher);
        if (host == null) {
            host = new RecentsDockHost(launcher);
            HOSTS.put(launcher, host);
        }
        return host;
    }

    /** Returns the total bottom shelf height (dp-scaled px) reserved for portrait Recents Dock. */
    public static int computePortraitShelfHeightPx(Context context, DeviceProfile dp) {
        PrismMotionConfig.RecentsDock cfg = PrismMotionConfig.current(context).recentsDock;
        float density = context.getResources().getDisplayMetrics().density;
        Rect insets = dp != null ? dp.getInsets() : null;
        int navBottom = insets != null ? Math.max(0, insets.bottom) : 0;
        int dockBarH = Math.round((cfg.iconSizeDp + 20f) * density);
        int bottomMargin = Math.round(cfg.bottomMarginDp * density) + navBottom;
        int cardGap = Math.round(cfg.cardGapDp * density);
        return dockBarH + bottomMargin + cardGap;
    }

    public void onOverviewStateChanged(boolean showOverview, int recentsRotation) {
        onOverviewStateChanged(showOverview, recentsRotation, 0);
    }

    public void onOverviewStateChanged(boolean showOverview, int touchRotation, int displayRotation) {
        Context context = mLauncher;
        if (!showOverview || !PixelMotionPrefs.recentsDockEnabled(context)) {
            hideAndDetach();
            return;
        }
        PrismMotionConfig.RecentsDock cfg = PrismMotionConfig.current(context).recentsDock;
        ViewGroup host = mLauncher.getDragLayer();
        if (host == null) return;

        int edge = DockEdge.resolve(
                cfg.edgeMode, touchRotation, displayRotation, host.getWidth(), host.getHeight());
        List<DockSelectionStore.Entry> entries = DockSelectionStore.loadEntries(context, cfg.maxIcons);
        if (entries.isEmpty()) {
            hideAndDetach();
            return;
        }

        if (mDockView == null) {
            mDockView = new OverviewDockView(context);
        }
        mDockView.bind(entries, edge, cfg);

        DeviceProfile dp = mLauncher.getDeviceProfile();
        Rect insets = dp != null ? dp.getInsets() : new Rect();
        float density = context.getResources().getDisplayMetrics().density;
        int edgeInsetPx = Math.round(cfg.edgeInsetDp * density);
        int bottomMarginPx = Math.round(cfg.bottomMarginDp * density);
        int safeEdgeInset = DockEdge.insetForEdge(edge, insets);

        BaseDragLayer.LayoutParams lp = new BaseDragLayer.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = DockEdge.layoutGravity(edge);
        lp.ignoreInsets = true;

        switch (edge) {
            case DockEdge.EDGE_RIGHT:
                lp.rightMargin = safeEdgeInset + edgeInsetPx;
                break;
            case DockEdge.EDGE_LEFT:
                lp.leftMargin = safeEdgeInset + edgeInsetPx;
                break;
            case DockEdge.EDGE_TOP:
                lp.topMargin = safeEdgeInset + edgeInsetPx;
                break;
            default: {
                // Portrait bottom: sit cleanly above the system gesture bar without colliding
                // with OverviewActionsView. When OverviewActions claims bottom space, position
                // cleanly at navBottom + configured bottomMarginDp.
                lp.bottomMargin = safeEdgeInset + bottomMarginPx;
                break;
            }
        }

        if (mDockView.getParent() != host) {
            if (mDockView.getParent() instanceof ViewGroup) {
                ((ViewGroup) mDockView.getParent()).removeView(mDockView);
            }
            host.addView(mDockView, lp);
        } else {
            mDockView.setLayoutParams(lp);
        }

        mVisible = true;
        final OverviewDockView dockView = mDockView;
        if (dockView.getWidth() <= 0 || dockView.getHeight() <= 0) {
            dockView.setVisibility(View.INVISIBLE);
            dockView.getViewTreeObserver().addOnPreDrawListener(
                    new ViewTreeObserver.OnPreDrawListener() {
                        @Override
                        public boolean onPreDraw() {
                            dockView.getViewTreeObserver().removeOnPreDrawListener(this);
                            if (mVisible && mDockView == dockView) {
                                animateTo(1f, cfg);
                            }
                            return true;
                        }
                    });
        } else {
            animateTo(1f, cfg);
        }
    }

    public void hideAndDetach() {
        mVisible = false;
        if (mAnimator != null) {
            mAnimator.cancel();
            mAnimator = null;
        }
        mProgress = 0f;
        if (mDockView != null) {
            mDockView.setVisibility(View.GONE);
            if (mDockView.getParent() instanceof ViewGroup) {
                ((ViewGroup) mDockView.getParent()).removeView(mDockView);
            }
        }
    }

    private void animateTo(float target, PrismMotionConfig.RecentsDock cfg) {
        if (mDockView == null) return;
        if (mAnimator != null) mAnimator.cancel();
        mAnimator = ValueAnimator.ofFloat(mProgress, target);
        mAnimator.setDuration(260L);
        mAnimator.addUpdateListener(anim -> {
            mProgress = (float) anim.getAnimatedValue();
            if (mDockView != null && mVisible) {
                mDockView.applyRevealProgress(mProgress, cfg);
            }
        });
        mAnimator.start();
    }
}

/*
 * SPDX-FileCopyrightText: 2026 AuroraAOSP
 * SPDX-License-Identifier: Apache-2.0
 *
 * Ported from PixelMotionSuite v2.4.2-test2 HomeAssistCorners,
 * parameterized by Prism Engine `system.motion.v1` (`assistCorners`).
 */
package com.android.launcher3.pixelmotion.assist;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.RoundedCorner;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

import androidx.annotation.Nullable;

import com.android.launcher3.Launcher;
import com.android.launcher3.LauncherState;
import com.android.launcher3.pixelmotion.PixelMotionPrefs;
import com.android.launcher3.pixelmotion.PrismMotionConfig;
import com.android.launcher3.views.BaseDragLayer;

/**
 * Non-interactive Android 10-style bottom corner assistant hints rendered inside Launcher's
 * DragLayer when on the normal Home screen, with 4-stage overshoot spring and Prism customization.
 */
public final class HomeAssistCornerOverlay extends View {
    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path mLeftArc = new Path();
    private final Path mRightArc = new Path();
    private final RectF mArcBounds = new RectF();
    @Nullable private AnimatorSet mEntryAnimator;
    private float mStrokePx;
    private float mLengthPx;
    private float mTargetAlpha = 0.85f;
    private float mCornerRadiusPx;
    private boolean mVisible;

    public HomeAssistCornerOverlay(Context context) {
        super(context);
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        mPaint.setStyle(Paint.Style.STROKE);
        mPaint.setStrokeCap(Paint.Cap.ROUND);
        setVisibility(GONE);
    }

    public static HomeAssistCornerOverlay attachTo(Launcher launcher) {
        ViewGroup dragLayer = launcher.getDragLayer();
        HomeAssistCornerOverlay existing = findIn(dragLayer);
        if (existing != null) return existing;
        HomeAssistCornerOverlay overlay = new HomeAssistCornerOverlay(launcher);
        BaseDragLayer.LayoutParams lp = new BaseDragLayer.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
        lp.ignoreInsets = true;
        dragLayer.addView(overlay, lp);
        return overlay;
    }

    @Nullable
    public static HomeAssistCornerOverlay findIn(@Nullable ViewGroup parent) {
        if (parent == null) return null;
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (child instanceof HomeAssistCornerOverlay) {
                return (HomeAssistCornerOverlay) child;
            }
        }
        return null;
    }

    public void updateVisibility(Launcher launcher, boolean isNormalHome, boolean hasWindowFocus) {
        PrismMotionConfig.AssistCorners cfg = PrismMotionConfig.current(launcher).assistCorners;
        boolean shouldShow = isNormalHome
                && hasWindowFocus
                && PixelMotionPrefs.assistCornersEnabled(launcher)
                && cfg.enabled
                && cfg.showOnHome
                && launcher.isInState(LauncherState.NORMAL);
        if (!shouldShow) {
            hide();
            return;
        }
        float density = getResources().getDisplayMetrics().density;
        mStrokePx = cfg.strokeWidthDp * density;
        mLengthPx = cfg.lengthDp * density;
        mTargetAlpha = cfg.alpha;
        mPaint.setStrokeWidth(mStrokePx);
        boolean night = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        mPaint.setColor(night ? Color.WHITE : Color.argb(230, 32, 33, 36));
        rebuildPaths(getWidth(), getHeight());
        if (!mVisible) {
            mVisible = true;
            setVisibility(VISIBLE);
            playEntrance();
        } else {
            invalidate();
        }
    }

    public void hide() {
        mVisible = false;
        if (mEntryAnimator != null) {
            mEntryAnimator.cancel();
            mEntryAnimator = null;
        }
        setAlpha(0f);
        setVisibility(GONE);
    }

    private void playEntrance() {
        if (mEntryAnimator != null) mEntryAnimator.cancel();
        setAlpha(0f);
        setScaleX(0.92f);
        setScaleY(0.92f);
        ObjectAnimator fade = ObjectAnimator.ofFloat(this, View.ALPHA, 0f, mTargetAlpha);
        fade.setDuration(240L);
        fade.setInterpolator(new AccelerateDecelerateInterpolator());
        ObjectAnimator sx = ObjectAnimator.ofFloat(this, View.SCALE_X, 0.92f, 1f);
        sx.setDuration(360L);
        sx.setInterpolator(new OvershootInterpolator(1.35f));
        ObjectAnimator sy = ObjectAnimator.ofFloat(this, View.SCALE_Y, 0.92f, 1f);
        sy.setDuration(360L);
        sy.setInterpolator(new OvershootInterpolator(1.35f));
        mEntryAnimator = new AnimatorSet();
        mEntryAnimator.playTogether(fade, sx, sy);
        mEntryAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mEntryAnimator == animation) mEntryAnimator = null;
            }
        });
        mEntryAnimator.start();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        rebuildPaths(w, h);
    }

    private void rebuildPaths(int w, int h) {
        mLeftArc.reset();
        mRightArc.reset();
        if (w <= 0 || h <= 0) return;
        float density = getResources().getDisplayMetrics().density;
        float radius = 32f * density;
        WindowInsets insets = getRootWindowInsets();
        if (insets != null) {
            RoundedCorner bl = insets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT);
            if (bl != null && bl.getRadius() > 0) {
                radius = bl.getRadius();
            }
        }
        mCornerRadiusPx = Math.max(18f * density, radius);
        float inset = mStrokePx * 0.5f + 2f * density;
        float r = Math.max(12f * density, mCornerRadiusPx - inset);
        float sweepDeg = (float) Math.min(58.0, Math.max(18.0,
                Math.toDegrees(mLengthPx / Math.max(1f, r))));
        float startOffset = (90f - sweepDeg) * 0.5f;

        // Bottom-left arc (90..180 deg)
        mArcBounds.set(inset, h - inset - 2f * r, inset + 2f * r, h - inset);
        mLeftArc.addArc(mArcBounds, 90f + startOffset, sweepDeg);

        // Bottom-right arc (0..90 deg)
        mArcBounds.set(w - inset - 2f * r, h - inset - 2f * r, w - inset, h - inset);
        mRightArc.addArc(mArcBounds, startOffset, sweepDeg);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (!mVisible || mLeftArc.isEmpty()) return;
        canvas.drawPath(mLeftArc, mPaint);
        canvas.drawPath(mRightArc, mPaint);
    }
}

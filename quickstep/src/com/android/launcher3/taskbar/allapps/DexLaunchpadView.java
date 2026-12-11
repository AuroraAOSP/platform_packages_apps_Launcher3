/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.taskbar.allapps;

import android.graphics.Rect;
import android.os.Process;
import android.view.MotionEvent;

import com.android.launcher3.AbstractFloatingView;
import com.android.launcher3.Insettable;
import com.android.launcher3.model.data.AppInfo;
import com.android.launcher3.taskbar.overlay.TaskbarOverlayContext;
import com.android.launcher3.views.BaseDragLayer;

import java.util.ArrayList;
import java.util.List;

import kotlin.Unit;

/** Hosts PenguinDex's Launchpad, a DeX desktop's app drawer, in the taskbar's overlay window. */
public class DexLaunchpadView extends AbstractFloatingView implements Insettable {

    private final TaskbarOverlayContext mContext;
    private final Launchpad mLaunchpad;
    private final Runnable mOnClosed;
    private boolean mClosing;

    private DexLaunchpadView(TaskbarOverlayContext context, Runnable onClosed) {
        super(context, null);
        mContext = context;
        mOnClosed = onClosed;
        mLaunchpad = new Launchpad(context);
        addView(mLaunchpad, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        mLaunchpad.setOnLaunch((app, view) -> {
            // The taskbar launches what the view's tag names.
            view.setTag(app.getTag());
            context.getItemOnClickListener().onClick(view);
            close(true);
            return Unit.INSTANCE;
        });
        mLaunchpad.setOnDismiss(() -> {
            close(true);
            return Unit.INSTANCE;
        });
    }

    void setApps(AppInfo[] apps) {
        List<LaunchpadApp> items = new ArrayList<>(apps.length);
        for (AppInfo app : apps) {
            if (Process.myUserHandle().equals(app.user) && !app.isDisabled()
                    && !app.isAppLockEnabled() && !app.isArchived() && !app.isPendingDownload()) {
                items.add(new LaunchpadApp(app.title, app.newIcon(mContext), app));
            }
        }
        mLaunchpad.setApps(items);
    }

    static DexLaunchpadView show(TaskbarOverlayContext context, AppInfo[] apps,
            boolean animate, boolean showKeyboard, Runnable onClosed) {
        DexLaunchpadView view = new DexLaunchpadView(context, onClosed);
        view.setApps(apps);
        BaseDragLayer.LayoutParams lp = new BaseDragLayer.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
        context.getDragLayer().addView(view, lp);
        view.mIsOpen = true;
        view.mLaunchpad.open(animate, showKeyboard);
        return view;
    }

    @Override
    public void setInsets(Rect insets) {
        mLaunchpad.setInsets(insets.top, insets.bottom);
    }

    @Override
    protected void handleClose(boolean animate) {
        if (mClosing && animate) return;
        mIsOpen = false;
        mClosing = true;
        if (animate) {
            mLaunchpad.animateOut(() -> mContext.getDragLayer().removeView(this));
        } else {
            mLaunchpad.animate().cancel();
            mContext.getDragLayer().removeView(this);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        mOnClosed.run();
    }

    @Override
    protected boolean isOfType(int type) {
        return (type & TYPE_TASKBAR_ALL_APPS) != 0;
    }

    @Override
    public boolean onControllerInterceptTouchEvent(MotionEvent ev) {
        return false;
    }
}

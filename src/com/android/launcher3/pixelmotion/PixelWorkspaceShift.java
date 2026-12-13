/*
 * SPDX-FileCopyrightText: 2026 AuroraOS
 * SPDX-License-Identifier: Apache-2.0
 *
 * Ported from PixelMotionSuite Motion.shiftWorkspace / settleShift @ a44acb2.
 * Checklist §2 desktop rise/sink.
 */
package com.android.launcher3.pixelmotion;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.AnimatorSet;
import android.content.Context;
import android.graphics.Rect;
import android.util.FloatProperty;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;

import com.android.launcher3.CellLayout;
import com.android.launcher3.Hotseat;
import com.android.launcher3.Launcher;
import com.android.launcher3.LauncherAnimUtils;
import com.android.launcher3.R;
import com.android.launcher3.Workspace;
import com.android.launcher3.anim.SpringAnimationBuilder;
import com.android.launcher3.celllayout.CellLayoutLayoutParams;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.WeakHashMap;

/** Staggered workspace/hotseat rise on launch and sink on return home. */
public final class PixelWorkspaceShift {
    /** Fixed strength shared by back-home sink and launch rise (checklist §2.1). */
    public static final float WORKSPACE_SHIFT_VELOCITY = 6f;

    private static final WeakHashMap<Launcher, AnimatorSet> RUNNING = new WeakHashMap<>();
    private static volatile boolean sDockLaunch;

    private PixelWorkspaceShift() {}

    public static void noteLaunchFromHotseat(boolean fromHotseat) {
        sDockLaunch = fromHotseat;
    }

    public static void shift(Launcher launcher, float velocity, boolean rising) {
        if (launcher == null || !PixelMotionPrefs.workspaceEnabled(launcher)) return;
        Workspace workspace = launcher.getWorkspace();
        Hotseat hotseat = launcher.getHotseat();
        if (workspace == null || hotseat == null || workspace.getWindowToken() == null) return;

        AnimatorSet previous = RUNNING.get(launcher);
        if (previous != null && previous.isRunning()) previous.cancel();

        List<View> targets = new ArrayList<>();
        List<Long> delays = new ArrayList<>();
        ViewGroup pageItems = null;
        CellLayout page = null;
        int current = workspace.getCurrentPage();
        if (current >= 0 && current < workspace.getChildCount()) {
            View child = workspace.getChildAt(current);
            if (child instanceof CellLayout) {
                page = (CellLayout) child;
                ViewGroup items = page.getShortcutsAndWidgets();
                targets.add(items != null ? items : page);
                delays.add(0L);
                pageItems = items;
            }
        }
        PrismMotionConfig.WorkspaceShift wsCfg = PrismMotionConfig.current(launcher).workspaceShift;
        long staggerDelay = wsCfg.staggerMs;
        final int hotseatIndex = targets.size();
        targets.add(hotseat);
        delays.add(staggerDelay);
        View qsb = launcher.findViewById(R.id.search_container_workspace);
        if (qsb != null && !isInside(qsb, hotseat)) {
            targets.add(qsb);
            delays.add(staggerDelay);
        }

        float density = workspace.getResources().getDisplayMetrics().density;
        float factor = .2f + .9f * Math.abs(velocity) / 22f;
        float distanceScale = wsCfg.dipDistanceDp / 24f;
        float offset = 60f * density * factor * distanceScale;
        if (offset < 1f) return;
        final float dockDistance = sDockLaunch ? offset * 1.45f : offset;

        final AnimatorSet animators = new AnimatorSet();
        final ClipGuard clipGuard = new ClipGuard();
        clipGuard.add(workspace);
        if (page != null) clipGuard.add(page);
        clipGuard.add(hotseat);
        addParentClipChain(clipGuard, workspace, 5);
        addParentClipChain(clipGuard, hotseat, 5);
        clipGuard.disable();

        Context context = launcher;
        FloatProperty<View> translateY = LauncherAnimUtils.VIEW_TRANSLATE_Y;
        for (int i = 0; i < targets.size(); i++) {
            final View view = targets.get(i);
            final float distance = i == hotseatIndex ? dockDistance : offset;
            playSpring(context, animators, view, translateY, distance, rising, delays.get(i));
        }
        if (pageItems != null && page != null) {
            int rows = page.getCountY();
            for (int i = 0; i < pageItems.getChildCount(); i++) {
                final View child = pageItems.getChildAt(i);
                int row = 1;
                if (child.getLayoutParams() instanceof CellLayoutLayoutParams) {
                    CellLayoutLayoutParams lp = (CellLayoutLayoutParams) child.getLayoutParams();
                    row = lp.getCellY() + lp.cellVSpan;
                }
                float height = Math.max(0f, Math.min(1f, (rows + 1 - row) / (float) Math.max(1, rows)));
                final float extra = offset * .35f * height;
                if (extra < 1f) continue;
                playSpring(context, animators, child, translateY, extra, rising, 0L);
            }
        }
        if (animators.getChildAnimations().isEmpty()) {
            clipGuard.restore();
            return;
        }
        animators.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                clipGuard.restore();
                if (RUNNING.get(launcher) == animators) RUNNING.remove(launcher);
            }
        });
        RUNNING.put(launcher, animators);
        animators.start();
    }

    /**
     * PixelMotionSuite v2.6 WorkspacePageInterruption: cancels any running vertical workspace
     * shift and snaps translationY cleanly to 0 when the user begins dragging horizontally
     * across workspace pages.
     */
    public static void interruptForPageSwipe(Launcher launcher) {
        if (launcher == null || !PixelMotionPrefs.pageInterruptEnabled(launcher)) return;
        AnimatorSet running = RUNNING.remove(launcher);
        if (running != null && running.isRunning()) {
            running.cancel();
        }
        Workspace workspace = launcher.getWorkspace();
        Hotseat hotseat = launcher.getHotseat();
        if (workspace != null) {
            int current = workspace.getCurrentPage();
            if (current >= 0 && current < workspace.getChildCount()) {
                View child = workspace.getChildAt(current);
                if (child instanceof CellLayout) {
                    ViewGroup items = ((CellLayout) child).getShortcutsAndWidgets();
                    if (items != null) {
                        if (items.getTranslationY() != 0f) items.setTranslationY(0f);
                        for (int i = 0; i < items.getChildCount(); i++) {
                            View item = items.getChildAt(i);
                            if (item.getTranslationY() != 0f) item.setTranslationY(0f);
                        }
                    } else if (child.getTranslationY() != 0f) {
                        child.setTranslationY(0f);
                    }
                }
            }
        }
        if (hotseat != null && hotseat.getTranslationY() != 0f) {
            hotseat.setTranslationY(0f);
        }
        View qsb = launcher.findViewById(R.id.search_container_workspace);
        if (qsb != null && qsb.getTranslationY() != 0f) {
            qsb.setTranslationY(0f);
        }
    }

    public static void settleIfRaised(Launcher launcher) {
        if (launcher == null || !PixelMotionPrefs.workspaceEnabled(launcher)) return;
        AnimatorSet running = RUNNING.get(launcher);
        if (running != null && running.isRunning()) return;
        Workspace workspace = launcher.getWorkspace();
        Hotseat hotseat = launcher.getHotseat();
        if (workspace == null || workspace.getWindowToken() == null) return;
        boolean raised = false;
        int current = workspace.getCurrentPage();
        if (current >= 0 && current < workspace.getChildCount()) {
            View child = workspace.getChildAt(current);
            if (child instanceof CellLayout) {
                View items = ((CellLayout) child).getShortcutsAndWidgets();
                View view = items != null ? items : child;
                raised |= Math.abs(view.getTranslationY()) > 1f;
            }
        }
        if (hotseat != null) {
            raised |= Math.abs(hotseat.getTranslationY()) > 1f;
        }
        if (raised) {
            shift(launcher, WORKSPACE_SHIFT_VELOCITY, false);
        }
    }

    private static void playSpring(Context context, AnimatorSet set, View view,
            FloatProperty<View> property, float distance, boolean rising, long delay) {
        final float end = rising ? -distance : 0f;
        float start;
        if (rising) {
            start = Math.min(view.getTranslationY(), 0f);
        } else {
            start = view.getTranslationY() < -1f ? view.getTranslationY() : -distance;
        }
        if (Math.abs(start - end) < 1f) return;
        view.setTranslationY(start);
        Animator animator = new SpringAnimationBuilder(context)
                .setStartValue(start)
                .setEndValue(end)
                .setStartVelocity(0f)
                .setStiffness(150f)
                .setDampingRatio(.7f)
                .setMinimumVisibleChange(1f)
                .build(view, property);
        animator.setStartDelay(delay);
        animator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                view.setTranslationY(end);
            }
        });
        set.play(animator);
    }

    private static boolean isInside(View view, ViewGroup ancestor) {
        for (ViewParent parent = view.getParent(); parent instanceof View;
                parent = parent.getParent()) {
            if (parent == ancestor) return true;
        }
        return false;
    }

    private static void addParentClipChain(ClipGuard guard, View view, int maxDepth) {
        ViewParent parent = view == null ? null : view.getParent();
        for (int depth = 0; depth < maxDepth && parent instanceof ViewGroup; depth++) {
            guard.add((ViewGroup) parent);
            parent = parent.getParent();
        }
    }

    private static final class ClipGuard {
        private final List<GroupClip> groups = new ArrayList<>();
        private final IdentityHashMap<ViewGroup, Boolean> seen = new IdentityHashMap<>();

        void add(ViewGroup group) {
            if (group != null && !seen.containsKey(group)) {
                seen.put(group, true);
                groups.add(new GroupClip(group));
            }
        }

        void disable() {
            for (GroupClip state : groups) {
                state.clipChildren = state.group.getClipChildren();
                state.clipToPadding = state.group.getClipToPadding();
                state.clipBounds = state.group.getClipBounds();
                state.group.setClipChildren(false);
                state.group.setClipToPadding(false);
                if (state.clipBounds != null) state.group.setClipBounds(null);
            }
        }

        void restore() {
            for (int i = groups.size() - 1; i >= 0; i--) groups.get(i).restore();
        }
    }

    private static final class GroupClip {
        final ViewGroup group;
        boolean clipChildren;
        boolean clipToPadding;
        Rect clipBounds;

        GroupClip(ViewGroup group) {
            this.group = group;
        }

        void restore() {
            group.setClipChildren(clipChildren);
            group.setClipToPadding(clipToPadding);
            group.setClipBounds(clipBounds);
        }
    }
}

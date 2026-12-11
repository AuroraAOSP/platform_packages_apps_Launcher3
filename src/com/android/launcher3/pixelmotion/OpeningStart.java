/*
 * SPDX-FileCopyrightText: 2026 AuroraOS
 * SPDX-License-Identifier: Apache-2.0
 *
 * Ported from PixelMotionSuite (PoweredBySaintDiana) @ a44acb2.
 */
package com.android.launcher3.pixelmotion;

import android.animation.Animator;
import android.animation.AnimatorSet;

import java.util.Map;

/** Aligns the root opening animator clock with the delayed icon leaf group (Launcher 701). */
public final class OpeningStart {
    private OpeningStart() {}

    // 907 nests the icon ValueAnimator directly in a group with a one-refresh
    // delay. Seek the running root once so its synchronized siblings keep the
    // same clock as the app surface. 701 started the set and sought to 16 ms.
    public static long advance(AnimatorSet root, Map<?, Boolean> iconAnimators) {
        if (root == null || !root.isStarted() || root.getStartDelay() != 0) return -1;
        for (Animator child : root.getChildAnimations()) {
            if (!(child instanceof AnimatorSet)) continue;
            for (Animator leaf : ((AnimatorSet) child).getChildAnimations()) {
                if (!Boolean.TRUE.equals(iconAnimators.get(leaf))) continue;
                long delay = child.getStartDelay();
                long advanceMs = PrismMotionConfig.current().opening.startAdvanceMs;
                if (advanceMs <= 0L) return -1;
                long firstFrame = delay + advanceMs;
                if (root.getCurrentPlayTime() >= firstFrame || root.getTotalDuration() < firstFrame) {
                    return -1;
                }
                root.setCurrentPlayTime(firstFrame);
                return delay;
            }
        }
        return -1;
    }
}
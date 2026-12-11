/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.taskbar

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.ViewRootImpl
import android.view.WindowManager
import com.android.internal.graphics.drawable.BackgroundBlurDrawable
import kotlin.math.roundToInt

/**
 * A DeX desktop's dock, as a Mac's: a rounded shelf of frosted glass just around the apps,
 * floating a little above the bottom of the screen, the desktop blurred behind it.
 */
internal class DexDock {
    private val rect = RectF()
    private val bounds = Rect()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var blur: BackgroundBlurDrawable? = null
    private var blurViewRoot: ViewRootImpl? = null
    private var lastBlurRadius = -1
    private var lastCornerRadius = -1f

    /**
     * Draws the dock around the taskbar icons against the bottom of its window.
     */
    fun draw(
        canvas: Canvas,
        host: View,
        left: Float,
        right: Float,
        height: Float,
        color: Int,
        alpha: Int,
        density: Float,
    ) {
        val margin = MARGIN_DP * density
        val padding = PADDING_DP * density
        if (height <= 2 * margin) {
            hide()
            return
        }
        rect.set(
            (left - padding).coerceAtLeast(0f),
            canvas.height - height + margin,
            (right + padding).coerceAtMost(canvas.width.toFloat()),
            canvas.height - margin,
        )
        val radius = RADIUS_DP * density

        val blur = blurFor(host, radius, density)
        if (blur != null) {
            rect.roundOut(bounds)
            blur.setVisible(true, false)
            blur.setBounds(bounds)
            blur.alpha = alpha
            blur.draw(canvas)
        }

        fill.color = color
        fill.alpha = alpha * (if (blur != null) FILL_ALPHA else FALLBACK_ALPHA) / 255
        canvas.drawRoundRect(rect, radius, radius, fill)
        edge.strokeWidth = density
        edge.color = Color.WHITE
        edge.alpha = alpha * EDGE_ALPHA / 255
        canvas.drawRoundRect(rect, radius, radius, edge)
    }

    fun hide() {
        blur?.setVisible(false, false)
    }

    private fun blurFor(host: View, radius: Float, density: Float): BackgroundBlurDrawable? {
        val windows = host.context.getSystemService(WindowManager::class.java)
        if (windows == null || !windows.isCrossWindowBlurEnabled) {
            hide()
            return null
        }
        val viewRoot = host.viewRootImpl ?: return null
        val blurRadius = (BLUR_DP * density).roundToInt()
        val existing = blur
        if (existing != null && blurViewRoot === viewRoot) {
            if (lastBlurRadius != blurRadius) {
                existing.setBlurRadius(blurRadius)
                lastBlurRadius = blurRadius
            }
            if (lastCornerRadius != radius) {
                existing.setCornerRadius(radius)
                lastCornerRadius = radius
            }
            return existing
        }
        existing?.setVisible(false, false)
        return viewRoot.createBackgroundBlurDrawable().apply {
            setBlurRadius(blurRadius)
            setCornerRadius(radius)
            setColor(Color.TRANSPARENT)
            blur = this
            blurViewRoot = viewRoot
            lastBlurRadius = blurRadius
            lastCornerRadius = radius
        }
    }

    private companion object {
        private const val MARGIN_DP = 4f
        private const val PADDING_DP = 10f
        private const val RADIUS_DP = 18f
        private const val BLUR_DP = 30
        // Lighter than the taskbar alone, so the blur shows through.
        private const val FILL_ALPHA = 105
        private const val FALLBACK_ALPHA = 190
        private const val EDGE_ALPHA = 46
    }
}

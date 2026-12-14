// SPDX-License-Identifier: Apache-2.0
package com.android.launcher3.prism

import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.util.TypedValue
import android.view.View
import com.android.launcher3.BubbleTextView
import com.android.launcher3.CellLayout
import com.android.launcher3.Hotseat
import com.android.launcher3.icons.DotRenderer
import kotlin.math.max

object PrismLauncherRenderer {
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val rectF = RectF()

    private fun isNight(view: View): Boolean =
        (view.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    @JvmStatic
    fun drawCellGrid(
        canvas: Canvas, cellLayout: CellLayout,
        countX: Int, countY: Int, cellWidth: Int, cellHeight: Int, gapX: Int, gapY: Int,
    ) {
        val spec = PrismLauncherTheme.spec() ?: return
        if (!spec.enabled) return
        val density = cellLayout.resources.displayMetrics.density
        val night = isNight(cellLayout)
        val w = cellLayout.width.toFloat()
        val h = cellLayout.height.toFloat()
        if (w <= 0f || h <= 0f || countX <= 0 || countY <= 0) return

        val bd = spec.backdrop
        val baseColor = if (night) bd.tintColorDark else bd.tintColorLight
        val endColor = if (night) bd.gradientEndDark else bd.gradientEndLight
        when (bd.mode) {
            "solid", "frosted_wallpaper" -> {
                if (Color.alpha(baseColor) > 0) {
                    fillPaint.shader = null
                    fillPaint.color = baseColor
                    canvas.drawRect(0f, 0f, w, h, fillPaint)
                }
            }
            "gradient", "procedural_linen", "procedural_wood" -> {
                if (endColor != null) {
                    fillPaint.shader = LinearGradient(0f, 0f, 0f, h, baseColor, endColor, Shader.TileMode.CLAMP)
                } else {
                    fillPaint.shader = null
                    fillPaint.color = baseColor
                }
                canvas.drawRect(0f, 0f, w, h, fillPaint)
                fillPaint.shader = null
                if (bd.mode == "procedural_linen" || bd.mode == "procedural_wood") {
                    drawProceduralWeave(canvas, w, h, density, bd.mode == "procedural_linen", bd.textureAlpha, bd.textureGrainDp)
                }
            }
        }

        val cf = spec.cellFrame
        if (!cf.enabled || cf.style == "none") return

        val padL = cellLayout.paddingLeft.toFloat()
        val padT = cellLayout.paddingTop.toFloat()
        val strideX = (cellWidth + gapX).toFloat()
        val strideY = (cellHeight + gapY).toFloat()
        val gridW = strideX * countX - gapX
        val gridH = strideY * countY - gapY
        val cellFill = if (night) cf.cellFillDark else cf.cellFillLight
        val radiusPx = cf.cornerRadiusDp * density
        val divW = max(1f, cf.dividerWidthDp * density)

        for (col in 0 until countX) {
            for (row in 0 until countY) {
                val left = padL + col * strideX
                val top = padT + row * strideY
                val right = left + cellWidth
                val bottom = top + cellHeight
                rectF.set(left, top, right, bottom)

                if (Color.alpha(cellFill) > 0) {
                    fillPaint.shader = null
                    fillPaint.color = cellFill
                    if (radiusPx > 0f) canvas.drawRoundRect(rectF, radiusPx, radiusPx, fillPaint)
                    else canvas.drawRect(rectF, fillPaint)
                }

                if (cf.recessLighting) {
                    val cx = (left + right) * 0.5f
                    val cy = (top + bottom) * 0.48f
                    val r = max(cellWidth, cellHeight) * 0.72f
                    val glow = Color.argb((cf.recessCenterGlowAlpha * 255).toInt().coerceIn(0, 255), 255, 255, 255)
                    val shade = Color.argb((cf.recessEdgeShadeAlpha * 255).toInt().coerceIn(0, 255), 0, 0, 0)
                    fillPaint.shader = RadialGradient(
                        cx, cy, max(1f, r),
                        intArrayOf(glow, Color.TRANSPARENT, shade),
                        floatArrayOf(0f, 0.58f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                    if (radiusPx > 0f) canvas.drawRoundRect(rectF, radiusPx, radiusPx, fillPaint)
                    else canvas.drawRect(rectF, fillPaint)
                    fillPaint.shader = null
                }

                if (cf.style == "card_tile") {
                    strokePaint.strokeWidth = divW
                    strokePaint.color = cf.dividerDarkColor
                    canvas.drawRoundRect(rectF, radiusPx, radiusPx, strokePaint)
                }
            }
        }

        if (cf.style == "beveled_plate" || cf.style == "flat_grid") {
            linePaint.strokeWidth = divW
            for (col in 1 until countX) {
                val x = padL + col * strideX - gapX * 0.5f
                linePaint.color = cf.dividerDarkColor
                canvas.drawLine(x, padT, x, padT + gridH, linePaint)
                if (cf.style == "beveled_plate" && Color.alpha(cf.dividerHighlightColor) > 0) {
                    linePaint.color = cf.dividerHighlightColor
                    canvas.drawLine(x + divW, padT, x + divW, padT + gridH, linePaint)
                }
            }
            for (row in 1 until countY) {
                val y = padT + row * strideY - gapY * 0.5f
                linePaint.color = cf.dividerDarkColor
                canvas.drawLine(padL, y, padL + gridW, y, linePaint)
                if (cf.style == "beveled_plate" && Color.alpha(cf.dividerHighlightColor) > 0) {
                    linePaint.color = cf.dividerHighlightColor
                    canvas.drawLine(padL, y + divW, padL + gridW, y + divW, linePaint)
                }
            }
        }
    }

    private fun drawProceduralWeave(
        canvas: Canvas, w: Float, h: Float, density: Float, isLinen: Boolean, alpha: Float, grainDp: Float,
    ) {
        val step = max(2f, grainDp * density)
        val a = (alpha * 255f).toInt().coerceIn(0, 128)
        linePaint.strokeWidth = max(1f, 0.5f * density)
        linePaint.color = Color.argb(a, 255, 255, 255)
        var x = 0f
        while (x < w) { canvas.drawLine(x, 0f, x, h, linePaint); x += step * 2f }
        if (isLinen) {
            linePaint.color = Color.argb((a * 0.7f).toInt(), 0, 0, 0)
            var y = 0f
            while (y < h) { canvas.drawLine(0f, y, w, y, linePaint); y += step * 2.5f }
        }
    }

    @JvmStatic
    fun drawDockSurface(canvas: Canvas, hotseat: Hotseat) {
        val dock = PrismLauncherTheme.dock() ?: return
        if (dock.style == "native") return
        val density = hotseat.resources.displayMetrics.density
        val night = isNight(hotseat)
        val w = hotseat.width.toFloat()
        val h = hotseat.height.toFloat()
        if (w <= 0f || h <= 0f) return

        val bg = if (night) dock.backgroundDark else dock.backgroundLight
        if (Color.alpha(bg) > 0) {
            fillPaint.shader = null
            fillPaint.color = bg
            if (dock.style == "floating_pill") {
                val inset = 12f * density
                rectF.set(inset, 6f * density, w - inset, h - 6f * density)
                canvas.drawRoundRect(rectF, 24f * density, 24f * density, fillPaint)
            } else {
                canvas.drawRect(0f, 0f, w, h, fillPaint)
            }
        }

        if (dock.topDividerWidthDp > 0f && dock.style != "floating_pill") {
            val divW = max(1f, dock.topDividerWidthDp * density)
            linePaint.strokeWidth = divW
            linePaint.color = dock.topDividerDarkColor
            canvas.drawLine(0f, divW * 0.5f, w, divW * 0.5f, linePaint)
            if (Color.alpha(dock.topDividerHighlightColor) > 0) {
                linePaint.color = dock.topDividerHighlightColor
                canvas.drawLine(0f, divW * 1.5f, w, divW * 1.5f, linePaint)
            }
        }
    }

    private fun isInsideHotseat(view: View): Boolean {
        var cur = view.parent
        var hops = 0
        while (cur != null && hops < 5) {
            if (cur is Hotseat) return true
            cur = cur.parent
            hops++
        }
        return false
    }

    @JvmStatic
    fun applyBubbleTextStyle(view: BubbleTextView) {
        val spec = PrismLauncherTheme.spec() ?: return
        if (!spec.enabled) return
        val density = view.resources.displayMetrics.density
        val night = isNight(view)
        val label = spec.icons.label
        val showText = if (isInsideHotseat(view)) spec.dock.showLabels else label.visible
        view.setContainerTextVisibility(showText)
        if (!showText) return

        label.textSizeSp?.let { sp ->
            val targetPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, view.resources.displayMetrics)
            if (kotlin.math.abs(view.textSize - targetPx) > 0.5f) view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        }
        val color = if (night) label.colorDark else label.colorLight
        if (color != null && view.currentTextColor != color) view.setTextColor(color)
        if (label.shadowRadiusDp > 0f && Color.alpha(label.shadowColor) > 0) {
            val targetRadius = label.shadowRadiusDp * density
            if (kotlin.math.abs(view.shadowRadius - targetRadius) > 0.25f || view.shadowColor != label.shadowColor) {
                view.setShadowLayer(targetRadius, 0f, label.shadowDyDp * density, label.shadowColor)
            }
        }
        if (view.maxLines != label.maxLines) view.maxLines = label.maxLines
    }

    @JvmStatic
    fun drawNotificationBadge(
        canvas: Canvas, dotParams: DotRenderer.DrawParams, notificationCount: Int, density: Float,
    ): Boolean {
        val badge = PrismLauncherTheme.badge() ?: return false
        if (badge.style == "native") return false
        if (dotParams.scale <= 0.01f) return true

        val bounds: Rect = dotParams.iconBounds
        val sizePx = badge.sizeDp * density * dotParams.scale
        val radius = sizePx * 0.5f
        val cx = if (badge.position == "top_start") bounds.left + radius * 0.35f else bounds.right - radius * 0.25f
        val cy = bounds.top + radius * 0.35f

        if (Color.alpha(badge.shadowColor) > 0) {
            fillPaint.shader = null
            fillPaint.color = badge.shadowColor
            canvas.drawCircle(cx, cy + 1.2f * density, radius + badge.borderWidthDp * density * 0.5f, fillPaint)
        }

        fillPaint.shader = null
        fillPaint.color = badge.backgroundColor
        canvas.drawCircle(cx, cy, radius, fillPaint)

        if (badge.borderWidthDp > 0f && Color.alpha(badge.borderColor) > 0) {
            strokePaint.strokeWidth = badge.borderWidthDp * density
            strokePaint.color = badge.borderColor
            canvas.drawCircle(cx, cy, radius, strokePaint)
        }

        if (badge.style == "numbered_circle" && notificationCount > 0) {
            val label = if (notificationCount > 99) "99+" else notificationCount.toString()
            textPaint.color = badge.textColor
            textPaint.textSize = badge.textSizeSp * density * dotParams.scale * (if (label.length > 2) 0.78f else 1f)
            val fm = textPaint.fontMetrics
            canvas.drawText(label, cx, cy - (fm.ascent + fm.descent) * 0.5f, textPaint)
        }
        return true
    }

    @JvmStatic
    fun drawFolderPlaque(
        canvas: Canvas, offsetX: Int, offsetY: Int, sizePx: Int, density: Float,
    ): Boolean {
        val folder = PrismLauncherTheme.folder() ?: return false
        if (folder.iconStyle == "native" || folder.iconStyle == "circle") return false

        val left = offsetX.toFloat()
        val top = offsetY.toFloat()
        val right = left + sizePx
        val bottom = top + sizePx
        val cr = folder.plaqueCornerRadiusDp * density

        rectF.set(left, top + 1.5f * density, right, bottom + 2.5f * density)
        fillPaint.shader = null
        fillPaint.color = 0x33000000
        canvas.drawRoundRect(rectF, cr, cr, fillPaint)

        rectF.set(left, top, right, bottom)
        fillPaint.color = folder.plaqueBackgroundColor
        canvas.drawRoundRect(rectF, cr, cr, fillPaint)

        if (Color.alpha(folder.plaqueBorderColor) > 0) {
            strokePaint.strokeWidth = max(1f, 1.0f * density)
            strokePaint.color = folder.plaqueBorderColor
            canvas.drawRoundRect(rectF, cr, cr, strokePaint)
        }

        if (folder.iconStyle == "shelf_plaque" && folder.shelfDividerWidthDp > 0f) {
            val rows = folder.previewColumns.coerceIn(2, 3)
            val inset = sizePx * 0.08f
            val divW = max(1f, folder.shelfDividerWidthDp * density)
            linePaint.strokeWidth = divW
            for (r in 1 until rows) {
                val y = top + (sizePx * r.toFloat() / rows)
                linePaint.color = folder.shelfDividerColor
                canvas.drawLine(left + inset, y, right - inset, y, linePaint)
                linePaint.color = 0x66FFFFFF
                canvas.drawLine(left + inset, y + divW, right - inset, y + divW, linePaint)
            }
        }
        return true
    }

    @JvmStatic
    fun applyBackdropBlur(target: View) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val bd = PrismLauncherTheme.backdrop()
        if (bd != null && bd.mode == "frosted_wallpaper" && bd.blurRadiusDp > 0f) {
            val px = bd.blurRadiusDp * target.resources.displayMetrics.density
            target.setRenderEffect(RenderEffect.createBlurEffect(px, px, Shader.TileMode.CLAMP))
        } else {
            target.setRenderEffect(null)
        }
    }
}

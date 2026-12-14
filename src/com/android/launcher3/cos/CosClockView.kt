/*
 * Copyright (C) 2026 The PenguinOS Project
 * Copyright (C) 2026 AuroraAOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.cos

import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.View
import android.view.ViewTreeObserver
import androidx.core.graphics.ColorUtils
import com.android.launcher3.glass.PrismLauncherClockGlass
import com.android.systemui.shared.clocks.FluidDigits
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import org.json.JSONObject

object CosClock {
    private val MOTION_PATHS = arrayOf(
        "/data/system/prism/active/motion.json",
        "/data/system/prism/active/system/motion.json",
    )
    private const val CHECK_INTERVAL_MS = 500L

    data class MotionParams(
        val enabled: Boolean = true,
        val clockResponse: Float = 0.42f,
        val clockDamping: Float = 0.92f,
        val iconResponse: Float = 0.40f,
        val iconBounce: Float = 0.06f,
        val homeStretch: Float = 330f,
    )

    @Volatile private var lastCheckMs = 0L
    @Volatile private var lastModified = -1L
    @Volatile private var cached = MotionParams()

    @JvmStatic
    fun invalidateConfig() {
        lastCheckMs = 0L
        lastModified = -1L
    }

    @JvmStatic
    fun motionParams(): MotionParams {
        val now = SystemClock.uptimeMillis()
        if (now - lastCheckMs < CHECK_INTERVAL_MS && lastModified != -1L) return cached
        lastCheckMs = now
        val file = MOTION_PATHS.map(::File).firstOrNull { it.isFile }
        if (file == null) {
            cached = MotionParams()
            lastModified = 0L
            return cached
        }
        val mtime = file.lastModified()
        if (mtime == lastModified) return cached
        cached = runCatching {
            val root = JSONObject(file.readText())
            val fc = root.optJSONObject("fluidClock") ?: return@runCatching MotionParams()
            MotionParams(
                enabled = fc.optBoolean("enabled", true),
                clockResponse = fc.optDouble("clockResponse", 0.42).toFloat().coerceIn(0.15f, 1f),
                clockDamping = fc.optDouble("clockDamping", 0.92).toFloat().coerceIn(0.5f, 1f),
                iconResponse = fc.optDouble("iconResponse", 0.40).toFloat().coerceIn(0.15f, 1f),
                iconBounce = fc.optDouble("iconBounce", 0.06).toFloat().coerceIn(0f, 0.4f),
                homeStretch = fc.optDouble("homeStretch", 330.0).toFloat().coerceIn(50f, 1000f),
            )
        }.getOrDefault(MotionParams())
        lastModified = mtime
        return cached
    }

    @JvmStatic
    fun isEnabled(context: Context): Boolean = motionParams().enabled

    fun heightEm(height: Float): Float = FluidDigits.heightEm(height)

    fun time(context: Context): String =
        DateFormat.format(
            if (DateFormat.is24HourFormat(context)) "HH:mm" else "hh:mm",
            System.currentTimeMillis(),
        ).toString()

    fun tint(context: Context): Int {
        val colors =
            runCatching {
                WallpaperManager.getInstance(context)
                    .getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
            }.getOrNull() ?: return 0xFFD9CCFF.toInt()
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(colors.primaryColor.toArgb(), hsl)
        hsl[1] = hsl[1].coerceAtMost(0.6f)
        hsl[2] = 0.84f
        return ColorUtils.HSLToColor(hsl)
    }

    fun draw(canvas: Canvas, paint: Paint, time: String, pose: Pose, tint: Int, alpha: Float): Float {
        val bottom = pose.top + pose.textSize * heightEm(pose.height)
        paint.shader =
            LinearGradient(0f, pose.top, 0f, bottom, -1, tint, Shader.TileMode.CLAMP)
        paint.alpha = (255 * alpha.coerceIn(0f, 1f)).roundToInt()
        FluidDigits.draw(canvas, time, pose.left, pose.top, pose.textSize, pose.height, paint)
        return FluidDigits.width(time, pose.textSize)
    }

    fun textSizeFor(paint: Paint, time: String, width: Float, height: Int): Float =
        width / FluidDigits.width(time, 1f)

    data class Pose(val left: Float, val top: Float, val textSize: Float, val height: Float) {
        fun lerp(to: Pose, f: Float) =
            Pose(
                left + (to.left - left) * f,
                top + (to.top - top) * f,
                textSize + (to.textSize - textSize) * f,
                height + (to.height - height) * f,
            )
    }
}

class CosClockView(context: Context) : View(context) {
    private val digitPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glass = PrismLauncherClockGlass()
    private val visibleRect = Rect()
    private var glassActive = false
    private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
        syncGlassTransform()
        true
    }
    private val datePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textAlign = Paint.Align.CENTER
            color = -1
            textSize = sp(17f)
        }
    private var time = CosClock.time(context)
    private var date = ""
    private var tint = CosClock.tint(context)

    var digitsShown = true
        set(value) {
            field = value
            if (!value) {
                glassActive = false
                glass.hideOnly()
            }
            invalidate()
        }

    var dateAlpha = 1f
        set(value) {
            field = value
            invalidate()
        }

    private val ticker =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = refresh()
        }

    init {
        refresh()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val filter =
            IntentFilter().apply {
                addAction(Intent.ACTION_TIME_TICK)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction("org.prismengine.action.THEME_CHANGED")
            }
        context.registerReceiver(ticker, filter, Context.RECEIVER_EXPORTED)
        viewTreeObserver.addOnPreDrawListener(preDrawListener)
        tint = CosClock.tint(context)
        refresh()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (isAttachedToWindow) syncGlassTransform()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus && isAttachedToWindow) syncGlassTransform()
    }

    override fun onDetachedFromWindow() {
        runCatching { viewTreeObserver.removeOnPreDrawListener(preDrawListener) }
        glassActive = false
        glass.release()
        context.unregisterReceiver(ticker)
        super.onDetachedFromWindow()
    }

    fun refreshGlassNow(takeOver: Boolean = false) {
        syncGlassTransform(takeOver)
        invalidate()
    }

    private fun syncGlassTransform(takeOver: Boolean = false): Boolean {
        val prev = glassActive
        if (!digitsShown || width <= 0 || height <= 0 || visibility != VISIBLE) {
            glassActive = false
            glass.hideOnly()
            if (prev) invalidate()
            return false
        }
        val active = renderGlassDigits(pose(), takeOver)
        glassActive = active
        // Critical: whenever glass switches off (drawer/edit/drag/fallback) or on, immediately
        // invalidate so the View's DisplayList redraws/hides Canvas digits on the very same frame.
        if (prev != active) invalidate()
        return active
    }

    private fun refresh() {
        CosClock.invalidateConfig()
        PrismLauncherClockGlass.invalidateConfig()
        time = CosClock.time(context)
        date = SimpleDateFormat("d MMM EEE", Locale.getDefault()).format(Date())
        if (isAttachedToWindow) syncGlassTransform()
        invalidate()
    }

    val currentTime: String
        get() = time

    val clockTint: Int
        get() = tint

    fun pose(): CosClock.Pose {
        val dateRow = sp(17f) + dp(10f)
        val size = minOf(dp(96f), width * 0.75f / FluidDigits.width(time, 1f))
        val room = height - dateRow
        val maxStretch = CosClock.motionParams().homeStretch
        val h = ((room / size - 0.742f) / 0.003456f).coerceIn(50f, maxStretch)
        val left = (width - FluidDigits.width(time, size)) / 2f
        val block = dateRow + size * CosClock.heightEm(h)
        val top = (height - block) / 2f + dateRow
        return CosClock.Pose(left, top, size, h)
    }

    fun digitsRect(): RectF {
        val pose = pose()
        val bottom = pose.top + pose.textSize * CosClock.heightEm(pose.height)
        return RectF(pose.left, pose.top, pose.left + FluidDigits.width(time, pose.textSize), bottom)
    }

    override fun onDraw(canvas: Canvas) {
        val pose = pose()
        datePaint.alpha = (230 * dateAlpha).roundToInt()
        canvas.drawText(date, width / 2f, pose.top - dp(10f), datePaint)
        if (!digitsShown) {
            glassActive = false
            glass.hideOnly()
            return
        }
        if (glassActive && glass.isActiveOwner()) return
        glassActive = false
        if (!syncGlassTransform()) {
            CosClock.draw(canvas, digitPaint, time, pose, tint, 1f)
        }
    }

    private fun renderGlassDigits(pose: CosClock.Pose, takeOver: Boolean = false): Boolean {
        val effAlpha = PrismLauncherClockGlass.effectiveAlpha(this)
        val isVis = effAlpha > 0.02f && getGlobalVisibleRect(visibleRect) &&
            visibleRect.width() >= 8 && visibleRect.height() >= 8
        val (sx, sy) = PrismLauncherClockGlass.effectiveScale(this)
        val loc = IntArray(2).also { getLocationInSurface(it) }
        val locWin = IntArray(2).also { getLocationInWindow(it) }
        val winToSurfX = loc[0] - locWin[0]
        val winToSurfY = loc[1] - locWin[1]
        val w = FluidDigits.width(time, pose.textSize)
        val h = pose.textSize * CosClock.heightEm(pose.height)
        val pad = (pose.textSize * 0.14f).coerceAtLeast(10f)
        val localLeftF = pose.left - pad
        val localTopF = pose.top - pad
        val bufW = ceil(w + pad * 2f).toInt()
        val bufH = ceil(h + pad * 2f).toInt()
        if (bufW < 8 || bufH < 8) {
            glass.hideOnly()
            return false
        }

        val surfLeft = floor(loc[0] + localLeftF * sx).toInt()
        val surfTop = floor(loc[1] + localTopF * sy).toInt()
        val rect = Rect(surfLeft, surfTop, surfLeft + bufW, surfTop + bufH)

        // Always publish Home clock screen rect for screen-off return-flight (even if glass is off).
        if (isVis && sx > 0.95f && sy > 0.95f && PrismLauncherClockGlass.shouldShowHomeClockGlass(this)) {
            val digitRect = Rect(
                floor(loc[0] + pose.left * sx).toInt(),
                floor(loc[1] + pose.top * sy).toInt(),
                ceil(loc[0] + (pose.left + w) * sx).toInt(),
                ceil(loc[1] + (pose.top + h) * sy).toInt(),
            )
            PrismLauncherClockGlass.publishSnapshot(this, digitRect)
        }

        if (!PrismLauncherClockGlass.isEnabled(context)) {
            glass.release()
            return false
        }
        if (!PrismLauncherClockGlass.shouldShowHomeClockGlass(this)) {
            glass.hideOnly()
            return false
        }
        if (!isVis || sx < 0.5f || sy < 0.5f) {
            glass.hideOnly()
            return false
        }

        val visSurfL = visibleRect.left + winToSurfX
        val visSurfT = visibleRect.top + winToSurfY
        val visSurfR = visibleRect.right + winToSurfX
        val visSurfB = visibleRect.bottom + winToSurfY
        val clipL = floor((visSurfL - surfLeft) / sx).toInt().coerceIn(0, bufW)
        val clipT = floor((visSurfT - surfTop) / sy).toInt().coerceIn(0, bufH)
        val clipR = ceil((visSurfR - surfLeft) / sx).toInt().coerceIn(clipL, bufW)
        val clipB = ceil((visSurfB - surfTop) / sy).toInt().coerceIn(clipT, bufH)
        if (clipR - clipL < 8 || clipB - clipT < 8) {
            glass.hideOnly()
            return false
        }
        val localClip = Rect(clipL, clipT, clipR, clipB)
        val localPose = CosClock.Pose(pad, pad, pose.textSize, pose.height)

        return glass.render(
            hostView = this,
            boundsInSurface = rect,
            alpha = effAlpha,
            contentKey = 31 * time.hashCode() + tint,
            layerZ = 1,
            takeOver = takeOver,
            scaleX = sx,
            scaleY = sy,
            clipRect = localClip,
        ) { maskCanvas ->
            val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            CosClock.draw(maskCanvas, maskPaint, time, localPose, Color.WHITE, 1f)
        }
    }

    private fun dp(v: Float) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    private fun sp(v: Float) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)
}

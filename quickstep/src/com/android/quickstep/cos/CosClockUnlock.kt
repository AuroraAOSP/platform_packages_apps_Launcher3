/*
 * Copyright (C) 2026 The PenguinOS Project
 * Copyright (C) 2026 AuroraAOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.quickstep.cos

import android.animation.ValueAnimator
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.android.launcher3.CellLayout
import com.android.launcher3.LauncherState
import com.android.launcher3.Utilities
import com.android.launcher3.cos.CosClock
import com.android.launcher3.cos.LockscreenClockWidgetView
import com.android.launcher3.glass.PrismLauncherClockGlass
import com.android.launcher3.uioverrides.QuickstepLauncher
import com.android.quickstep.SystemUiProxy
import com.android.systemui.shared.clocks.FluidDigits
import com.android.systemui.shared.system.smartspace.ILauncherUnlockAnimationController
import com.android.systemui.shared.system.smartspace.SmartspaceState
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

class CosClockUnlock(private val launcher: QuickstepLauncher) :
    ILauncherUnlockAnimationController.Stub() {
    private val main = Handler(Looper.getMainLooper())
    private val failSafe = Runnable { finish() }
    private var flight: Flight? = null
    private val springs = ArrayList<SpringAnimation>()
    private var dateAnimator: ValueAnimator? = null
    private var playing = false
    private var preparedAtMs = 0L
    private var playStartedAtMs = 0L

    override fun prepareForUnlock(animateClock: Boolean, clockBounds: Rect, fontHeight: Int) {
        val bounds = Rect(clockBounds)
        main.post {
            if (playing && flight != null) return@post
            prepare(if (animateClock) bounds else null, fontHeight)
        }
    }

    override fun setUnlockAmount(amount: Float, forceIfAnimating: Boolean) {
        main.post {
            if (amount < 1f) return@post
            val now = SystemClock.uptimeMillis()
            if (flight != null) {
                if (playing && now - playStartedAtMs < FLIGHT_PROTECT_MS) return@post
                if (!playing && now - preparedAtMs < PREPARE_PROTECT_MS) return@post
            }
            if (forceIfAnimating || !playing) finish()
        }
    }

    override fun playUnlockAnimation(unlocked: Boolean, duration: Long, startDelay: Long) {
        main.post {
            if (!unlocked) finish() else if (!playing) play()
        }
    }

    override fun setSmartspaceSelectedPage(selectedPage: Int) {}

    override fun setSmartspaceVisibility(visibility: Int) {}

    override fun dispatchSmartspaceStateToSysui() {
        main.post { dispatchClockState() }
    }

    fun dispatchClockState() {
        val widget = landingClock()
        val state = SmartspaceState()
        val rect = widget?.let { settledClock(it, launcher.dragLayer) }?.first
        if (rect != null) {
            val origin = IntArray(2).also { launcher.dragLayer.getLocationOnScreen(it) }
            rect.offset(origin[0].toFloat(), origin[1].toFloat())
            val screenRect = Rect().also { rect.roundOut(it) }
            state.boundsOnScreen = screenRect
            state.visibleOnScreen = true
            PrismLauncherClockGlass.publishScreenSnapshot(launcher, screenRect)
        } else {
            PrismLauncherClockGlass.publishScreenSnapshot(launcher, null)
        }
        SystemUiProxy.INSTANCE.get(launcher).notifySysuiSmartspaceStateUpdated(state)
    }

    fun clearClockState() {
        PrismLauncherClockGlass.clearSnapshot(launcher)
        val emptyState = SmartspaceState().apply { visibleOnScreen = false }
        SystemUiProxy.INSTANCE.get(launcher).notifySysuiSmartspaceStateUpdated(emptyState)
    }

    private fun content(): List<View> = listOfNotNull(launcher.workspace, launcher.hotseat)

    private fun sendStatusBarClockHidden(hidden: Boolean, fadeInMs: Long = 0L) {
        runCatching {
            launcher.sendBroadcast(
                Intent(ACTION_SET_STATUSBAR_CLOCK_HIDDEN)
                    .setPackage("com.android.systemui")
                    .addFlags(
                        Intent.FLAG_RECEIVER_REGISTERED_ONLY or Intent.FLAG_RECEIVER_FOREGROUND,
                    )
                    .putExtra(EXTRA_HIDDEN, hidden)
                    .putExtra(EXTRA_FADE_IN_MS, fadeInMs),
            )
        }
    }

    private fun prepare(bounds: Rect?, fontHeight: Int) {
        stop()
        playing = false
        preparedAtMs = SystemClock.uptimeMillis()
        content().forEach {
            it.scaleX = ZOOM
            it.scaleY = ZOOM
            it.alpha = 0f
        }
        flight?.restoreHost()
        flight?.remove()
        flight = null
        val widget = landingClock()
        if (bounds != null && !bounds.isEmpty) {
            flight =
                if (fontHeight == FONT_HEIGHT_FROM_STATUS_BAR) {
                    // Unlocking from PrimaryBouncer (lockscreen clock was hidden):
                    // fly from top-left StatusBar R.id.clock into the Home clock widget if present;
                    // if the active Home page has no clock widget, keep clock in StatusBar (no flight).
                    if (widget != null && (widget.fluid != null || widget.snapshot != null)) {
                        StatusBarToHomeFlight(widget, bounds)
                    } else {
                        null
                    }
                } else if (widget != null) {
                    if (fontHeight > 0 && widget.fluid != null) FluidFlight(widget, bounds, fontHeight)
                    else if (fontHeight <= 0 && widget.fluid == null && widget.snapshot != null) {
                        FaceFlight(widget, bounds, widget.snapshot!!, small = fontHeight < 0)
                    } else if (widget.fluid != null) {
                        FluidFlight(widget, bounds, if (fontHeight > 0) fontHeight else 330)
                    } else {
                        StatusBarFlight(bounds, fontHeight)
                    }
                } else {
                    StatusBarFlight(bounds, fontHeight)
                }
        }
        main.removeCallbacks(failSafe)
        main.postDelayed(failSafe, FAIL_SAFE_MS)
    }

    private fun play() {
        stop()
        playing = true
        playStartedAtMs = SystemClock.uptimeMillis()
        val params = CosClock.motionParams()
        val flight = flight
        val views = content()
        val iconForce = force(1f, params.iconResponse, params.iconBounce)
        val alphaForce = force(1f, ALPHA_RESPONSE, 0f)
        views.forEachIndexed { i, view ->
            springs += SpringAnimation(view, DynamicAnimation.SCALE_X, 1f).apply { spring = iconForce }
            springs += SpringAnimation(view, DynamicAnimation.SCALE_Y, 1f).apply { spring = iconForce }
            springs += SpringAnimation(view, DynamicAnimation.ALPHA, 1f).apply {
                spring = alphaForce
                if (flight == null && i == views.lastIndex) {
                    addEndListener { _, _, _, _ -> finish() }
                }
            }
        }
        if (flight == null) {
            if (views.isEmpty()) finish()
        } else {
            flight.flying = true
            val progress = FloatValueHolder(0f)
            springs +=
                SpringAnimation(progress).apply {
                    spring = forceWithDamping(1f, params.clockResponse, params.clockDamping)
                    setMinimumVisibleChange(0.002f)
                    addUpdateListener { _, value, _ -> flight.progress = value }
                    addEndListener { _, _, _, _ -> finish() }
                }
        }
        springs.forEach { it.start() }
    }

    private fun finish() {
        main.removeCallbacks(failSafe)
        stop()
        playing = false
        preparedAtMs = 0L
        playStartedAtMs = 0L
        content().forEach {
            it.scaleX = 1f
            it.scaleY = 1f
            it.alpha = 1f
        }
        flight?.land()
        flight = null
    }

    private fun stop() {
        dateAnimator?.cancel()
        dateAnimator = null
        springs.forEach { it.cancel() }
        springs.clear()
    }

    private fun settledClock(widget: LockscreenClockWidgetView, layer: ViewGroup): Pair<RectF, Float>? {
        val (rect, scale) = widget.clockRectIn(layer) ?: return null
        val page = launcher.workspace ?: return rect to scale
        val zoom = page.scaleX
        if (zoom == 1f || zoom == 0f) return rect to scale
        val pivot = floatArrayOf(page.pivotX, page.pivotY)
        Utilities.getDescendantCoordRelativeToAncestor(page, layer, pivot, false)
        fun settle(v: Float, c: Float) = c + (v - c) / zoom
        return RectF(
            settle(rect.left, pivot[0]),
            settle(rect.top, pivot[1]),
            settle(rect.right, pivot[0]),
            settle(rect.bottom, pivot[1]),
        ) to scale / zoom
    }

    private fun findWidgetOnPage(page: CellLayout?): LockscreenClockWidgetView? {
        val children = page?.shortcutsAndWidgets ?: return null
        for (i in 0 until children.childCount) {
            (children.getChildAt(i) as? LockscreenClockWidgetView)?.let { return it }
        }
        return null
    }

    private fun landingClock(): LockscreenClockWidgetView? {
        val workspace = launcher.workspace ?: return null
        val stateOk = launcher.isInState(LauncherState.NORMAL) ||
            launcher.stateManager?.targetState == LauncherState.NORMAL
        if (!stateOk) return null
        val activePage = if (workspace.nextPage != com.android.launcher3.PagedView.INVALID_PAGE) {
            workspace.nextPage
        } else {
            workspace.currentPage
        }
        if (activePage in 0 until workspace.pageCount) {
            findWidgetOnPage(workspace.getPageAt(activePage) as? CellLayout)?.let { return it }
        }
        return null
    }

    private abstract inner class Flight(protected val widget: LockscreenClockWidgetView?, bounds: Rect) :
        View(launcher) {
        protected val layer: ViewGroup = launcher.dragLayer
        protected val start = RectF(bounds)
        protected val flightGlass = PrismLauncherClockGlass()
        protected val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        protected val density: Float = launcher.resources.displayMetrics.density
        private var lastBlurSigma = 0f
        private var statusBarHiddenByThis = false

        var progress = 0f
            set(value) {
                field = value
                invalidate()
            }

        var flying = false
            set(value) {
                field = value
                invalidate()
            }

        private var announced = false

        override fun draw(canvas: Canvas) {
            if (!flying) {
                flightGlass.hideOnly()
                return
            }
            val save = canvas.save()
            canvas.translate(-left.toFloat(), -top.toFloat())
            super.draw(canvas)
            canvas.restoreToCount(save)
            if (!announced) {
                announced = true
                postOnAnimation { dispatchClockState() }
            }
        }

        init {
            val origin = IntArray(2).also { layer.getLocationOnScreen(it) }
            start.offset(-origin[0].toFloat(), -origin[1].toFloat())
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            layer.addView(
                this,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }

        abstract fun land()

        open fun restoreHost() {
            applyBlurEffect(0f)
            setStatusBarHidden(false)
        }

        protected fun setStatusBarHidden(hidden: Boolean, fadeInMs: Long = 0L) {
            if (hidden == statusBarHiddenByThis) return
            statusBarHiddenByThis = hidden
            sendStatusBarClockHidden(hidden, fadeInMs)
        }

        protected fun applyBlurEffect(sigmaPx: Float) {
            val quant = if (sigmaPx < 0.5f) 0f else (sigmaPx * 2f).roundToInt() / 2f
            if (quant == lastBlurSigma) return
            lastBlurSigma = quant
            setRenderEffect(
                if (quant >= 0.5f) {
                    RenderEffect.createBlurEffect(quant, quant, Shader.TileMode.DECAL)
                } else {
                    null
                },
            )
        }

        protected fun liveClock(): Pair<RectF, Float>? = widget?.clockRectIn(layer)

        protected fun renderFluidGlass(
            pose: CosClock.Pose,
            time: String,
            tint: Int,
            alpha: Float,
        ): Boolean {
            if (!PrismLauncherClockGlass.isEnabled(launcher)) return false
            val loc = IntArray(2).also { layer.getLocationInSurface(it) }
            val w = FluidDigits.width(time, pose.textSize)
            val h = pose.textSize * CosClock.heightEm(pose.height)
            val pad = (pose.textSize * 0.14f).coerceAtLeast(8f)
            val l = floor(loc[0] + pose.left - pad).toInt()
            val t = floor(loc[1] + pose.top - pad).toInt()
            val r = ceil(loc[0] + pose.left + w + pad).toInt()
            val b = ceil(loc[1] + pose.top + h + pad).toInt()
            if (r <= l || b <= t) return false
            val rect = Rect(l, t, r, b)
            val localPose = CosClock.Pose(
                loc[0] + pose.left - l,
                loc[1] + pose.top - t,
                pose.textSize,
                pose.height,
            )
            return flightGlass.render(
                hostView = this,
                boundsInSurface = rect,
                alpha = alpha,
                contentKey = 31 * time.hashCode() + tint,
                layerZ = 1,
                takeOver = true,
            ) { maskCanvas ->
                CosClock.draw(maskCanvas, maskPaint, time, localPose, Color.WHITE, 1f)
            }
        }

        protected fun renderFaceGlass(face: Bitmap, box: RectF, alpha: Float, paint: Paint): Boolean {
            if (alpha <= 0.02f || !PrismLauncherClockGlass.isEnabled(launcher)) return false
            val loc = IntArray(2).also { layer.getLocationInSurface(it) }
            val rect = Rect(
                floor(loc[0] + box.left).toInt(),
                floor(loc[1] + box.top).toInt(),
                ceil(loc[0] + box.right).toInt(),
                ceil(loc[1] + box.bottom).toInt(),
            )
            if (rect.width() < 4 || rect.height() < 4) return false
            val localDst = RectF(0f, 0f, rect.width().toFloat(), rect.height().toFloat())
            return flightGlass.render(
                hostView = this,
                boundsInSurface = rect,
                alpha = alpha,
                contentKey = System.identityHashCode(face),
                layerZ = 1,
                takeOver = true,
            ) { maskCanvas ->
                maskCanvas.drawBitmap(face, null, localDst, paint)
            }
        }

        /**
         * Shared per-character center-aligned Blur-Bridge drawing between FluidDigits and StatusBar
         * system font. Uses GPU `View.setRenderEffect` for crisp, artifact-free Gaussian blur.
         */
        protected fun drawFluidStatusBarPerChar(
            canvas: Canvas,
            time: String,
            curLeft: Float,
            curTop: Float,
            curW: Float,
            curH: Float,
            curStretch: Float,
            sbBaseHeight: Float,
            sbTextSizePx: Float,
            sbColor: Int,
            fluidTint: Int,
            mixT: Float,
            fromAlpha: Float,
            toAlpha: Float,
            fluidPaint: Paint,
            sbPaint: Paint,
        ) {
            val n = time.length
            if (n == 0) return
            val unitFluidW = FluidDigits.width(time, 1f).coerceAtLeast(0.1f)
            val fluidTextSize = (curW / unitFluidW).coerceAtLeast(4f)
            val fluidH = fluidTextSize * CosClock.heightEm(curStretch)
            val fluidTop = curTop + (curH - fluidH) / 2f

            val fluidCharW = FloatArray(n)
            val cxFrom = FloatArray(n)
            val gapW = (FluidDigits.width("00", fluidTextSize) - 2f * FluidDigits.width("0", fluidTextSize))
                .coerceAtLeast(0f)
            var fx = curLeft
            for (i in 0 until n) {
                if (i > 0) fx += gapW
                val cw = FluidDigits.width(time.substring(i, i + 1), fluidTextSize)
                fluidCharW[i] = cw
                cxFrom[i] = fx + cw / 2f
                fx += cw
            }

            val scaleRatio = (curH / sbBaseHeight.coerceAtLeast(1f)).coerceAtLeast(0.5f)
            sbPaint.typeface = STATUS_BAR_TYPEFACE
            sbPaint.textSize = (sbTextSizePx * scaleRatio).coerceAtLeast(8f)
            sbPaint.textAlign = Paint.Align.CENTER
            val sbCharW = FloatArray(n)
            var sbTotalW = 0f
            for (i in 0 until n) {
                val w = sbPaint.measureText(time, i, i + 1)
                sbCharW[i] = w
                sbTotalW += w
            }
            val sbStartX = curLeft + (curW - sbTotalW) / 2f
            val cxTo = FloatArray(n)
            var sx = sbStartX
            for (i in 0 until n) {
                cxTo[i] = sx + sbCharW[i] / 2f
                sx += sbCharW[i]
            }

            if (fromAlpha > 0.01f) {
                fluidPaint.shader = LinearGradient(
                    0f, fluidTop, 0f, fluidTop + fluidH, Color.WHITE, fluidTint, Shader.TileMode.CLAMP,
                )
                fluidPaint.alpha = (255f * fromAlpha).roundToInt().coerceIn(0, 255)
                for (i in 0 until n) {
                    val cx = cxFrom[i] + (cxTo[i] - cxFrom[i]) * mixT
                    FluidDigits.draw(
                        canvas,
                        time.substring(i, i + 1),
                        cx - fluidCharW[i] / 2f,
                        fluidTop,
                        fluidTextSize,
                        curStretch,
                        fluidPaint,
                    )
                }
            }

            if (toAlpha > 0.01f) {
                sbPaint.color = sbColor
                sbPaint.alpha = (255f * toAlpha).roundToInt().coerceIn(0, 255)
                val textBounds = Rect()
                sbPaint.getTextBounds(time, 0, n, textBounds)
                val baseline = curTop + curH / 2f - (textBounds.top + textBounds.bottom) / 2f
                for (i in 0 until n) {
                    val cx = cxFrom[i] + (cxTo[i] - cxFrom[i]) * mixT
                    canvas.drawText(time, i, i + 1, cx, baseline, sbPaint)
                }
            }
        }

        protected fun resolveStatusBarRectInLayer(time: String): Pair<RectF, StatusBarClockSnapshot?> {
            val snap = latestStatusBarSnapshot
            val origin = IntArray(2).also { layer.getLocationOnScreen(it) }
            if (snap != null && snap.rect.width() >= 8 && snap.rect.height() >= 8) {
                val r = RectF(snap.rect)
                r.offset(-origin[0].toFloat(), -origin[1].toFloat())
                return r to snap
            }
            val dm = launcher.resources.displayMetrics
            val insets = layer.rootWindowInsets
            val statusBarH = insets
                ?.getInsets(WindowInsets.Type.statusBars())?.top
                ?.takeIf { it > 0 }
                ?: TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 32f, dm).toInt()
            val targetTextSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f, dm)
            val targetH = targetTextSize * CosClock.heightEm(STATUS_BAR_STRETCH)
            val targetW = FluidDigits.width(time, targetTextSize)
            val basePad = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 20f, dm)
            val isRtl = layer.layoutDirection == View.LAYOUT_DIRECTION_RTL
            val cutoutInset = if (isRtl) {
                insets?.displayCutout?.safeInsetRight ?: 0
            } else {
                insets?.displayCutout?.safeInsetLeft ?: 0
            }
            val padStart = maxOf(basePad, cutoutInset.toFloat())
            val layerW = if (layer.width > 0) layer.width.toFloat() else dm.widthPixels.toFloat()
            val targetLeft = if (isRtl) {
                (layerW - padStart - targetW - origin[0]).coerceAtLeast(0f)
            } else {
                (padStart - origin[0]).coerceAtLeast(0f)
            }
            val targetTop = ((statusBarH - targetH) / 2f - origin[1]).coerceAtLeast(0f)
            return RectF(targetLeft, targetTop, targetLeft + targetW, targetTop + targetH) to null
        }

        fun remove() {
            applyBlurEffect(0f)
            setStatusBarHidden(false)
            flightGlass.release()
            (parent as? ViewGroup)?.removeView(this)
        }
    }

    private inner class FluidFlight(widget: LockscreenClockWidgetView, bounds: Rect, fontHeight: Int) :
        Flight(widget, bounds) {
        private val clock = widget.fluid!!
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val time = clock.currentTime
        private val from: CosClock.Pose

        init {
            val height = fontHeight.coerceIn(1, 1000)
            from =
                CosClock.Pose(
                    start.left,
                    start.top,
                    CosClock.textSizeFor(paint, time, start.width(), height),
                    height.toFloat(),
                )
            clock.digitsShown = false
            clock.dateAlpha = 0f
        }

        private fun end(): CosClock.Pose {
            val rest = clock.pose()
            val (rect, scale) = liveClock() ?: return from
            return CosClock.Pose(rect.left, rect.top, rest.textSize * scale, rest.height)
        }

        override fun onDraw(canvas: Canvas) {
            val pose = from.lerp(end(), progress)
            if (!renderFluidGlass(pose, time, clock.clockTint, 1f)) {
                CosClock.draw(canvas, paint, time, pose, clock.clockTint, 1f)
            }
        }

        override fun restoreHost() {
            super.restoreHost()
            clock.digitsShown = true
            clock.dateAlpha = 1f
        }

        override fun land() {
            flying = false
            clock.digitsShown = true
            clock.refreshGlassNow(takeOver = true)
            postOnAnimation { remove() }
            dateAnimator?.cancel()
            dateAnimator =
                ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = DATE_FADE_MS
                    addUpdateListener { clock.dateAlpha = it.animatedValue as Float }
                    start()
                }
        }
    }

    private inner class FaceFlight(
        widget: LockscreenClockWidgetView,
        bounds: Rect,
        private val face: Bitmap,
        private val small: Boolean,
    ) : Flight(widget, bounds) {
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val box = RectF()

        init {
            widget.setClockHidden(true)
        }

        override fun restoreHost() {
            super.restoreHost()
            widget?.setClockHidden(false)
        }

        override fun onDraw(canvas: Canvas) {
            val (end, _) = liveClock() ?: return
            val from =
                if (!small) start
                else {
                    val height = start.width() * face.height / face.width
                    RectF(start.left, start.centerY() - height / 2f, start.right, start.centerY() + height / 2f)
                }
            val p = progress
            box.set(
                from.left + (end.left - from.left) * p,
                from.top + (end.top - from.top) * p,
                from.right + (end.right - from.right) * p,
                from.bottom + (end.bottom - from.bottom) * p,
            )
            val alpha = if (small) (p * 2f).coerceAtMost(1f) else 1f
            if (renderFaceGlass(face, box, alpha, paint)) return
            paint.alpha = (255 * alpha).toInt()
            canvas.drawBitmap(face, null, box, paint)
        }

        override fun land() {
            flying = false
            widget?.setClockHidden(false)
            widget?.refreshGlassNow(takeOver = true)
            postOnAnimation { remove() }
        }
    }

    /**
     * Lockscreen -> StatusBar flight (when unlocking onto a Home page without the clock widget):
     * - Aligns pixel-precisely to SystemUI's synced `R.id.clock` screen rect.
     * - `0.00 -> 0.30`: exits liquid glass into solid 2D Canvas while converging FluidDigits
     *   stretch rapidly to `60f` via `easeOut(p / 0.35)`.
     * - `0.25 -> 0.55`: Blur-Bridge (2.5dp peak Gaussian) + per-character center alignment into
     *   system status bar typeface; hides real `R.id.clock` at `p >= 0.45` to prevent ghosting.
     * - `0.55 -> 0.90`: crisp status bar font docking pixel-aligned into `R.id.clock`.
     * - `0.90 -> 1.00`: zero-flicker handoff back to real `R.id.clock`.
     */
    private inner class StatusBarFlight(bounds: Rect, fontHeight: Int) : Flight(null, bounds) {
        private val fluidPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val sbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val time: String
        private val tint = CosClock.tint(launcher)
        private val fromStretch: Float
        private val targetRect: RectF
        private val sbTextSizePx: Float
        private val sbColor: Int

        init {
            fromStretch = (if (fontHeight > 0) fontHeight.coerceIn(1, 1000) else 330).toFloat()
            val (resolvedRect, snap) = resolveStatusBarRectInLayer(CosClock.time(launcher))
            targetRect = resolvedRect
            time = snap?.text?.takeIf { it.isNotBlank() } ?: CosClock.time(launcher)
            sbTextSizePx = snap?.textSizePx?.takeIf { it > 4f }
                ?: TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f, launcher.resources.displayMetrics)
            sbColor = snap?.textColor ?: Color.WHITE
        }

        override fun onDraw(canvas: Canvas) {
            val p = progress.coerceIn(0f, 1f)
            if (p >= 0.45f && p < 0.95f) {
                setStatusBarHidden(true)
            } else if (p >= 0.95f) {
                setStatusBarHidden(false)
            }

            val handoffAlpha = if (p <= 0.90f) 1f else (1f - (p - 0.90f) / 0.10f).coerceIn(0f, 1f)
            if (handoffAlpha <= 0.01f) {
                flightGlass.hideOnly()
                applyBlurEffect(0f)
                return
            }

            val sRaw = (p / 0.35f).coerceIn(0f, 1f)
            val sEaseOut = 1f - (1f - sRaw) * (1f - sRaw)
            val curStretch = fromStretch + (STATUS_BAR_STRETCH - fromStretch) * sEaseOut

            val curLeft = start.left + (targetRect.left - start.left) * p
            val curTop = start.top + (targetRect.top - start.top) * p
            val curW = (start.width() + (targetRect.width() - start.width()) * p).coerceAtLeast(8f)
            val curH = (start.height() + (targetRect.height() - start.height()) * p).coerceAtLeast(8f)

            val unitW = FluidDigits.width(time, 1f).coerceAtLeast(0.1f)
            val fluidTextSize = (curW / unitW).coerceAtLeast(4f)
            val fluidH = fluidTextSize * CosClock.heightEm(curStretch)
            val fluidTop = curTop + (curH - fluidH) / 2f
            val fluidPose = CosClock.Pose(curLeft, fluidTop, fluidTextSize, curStretch)

            val glassWeight = (1f - p / 0.30f).coerceIn(0f, 1f)
            val glassRendered = if (glassWeight > 0.02f) {
                renderFluidGlass(fluidPose, time, tint, (handoffAlpha * glassWeight).coerceIn(0f, 1f))
            } else {
                flightGlass.hideOnly()
                false
            }
            val solidRamp = if (glassRendered) (1f - glassWeight) else 1f

            val mixT = ((p - 0.25f) / 0.30f).coerceIn(0f, 1f)
            val blurSigma = if (mixT > 0.001f && mixT < 0.999f) {
                sin(mixT * PI).toFloat() * (BLUR_PEAK_DP * density)
            } else {
                0f
            }
            applyBlurEffect(blurSigma)

            val fromAlpha = ((1f - mixT) * solidRamp * handoffAlpha).coerceIn(0f, 1f)
            val toAlpha = (mixT * handoffAlpha).coerceIn(0f, 1f)

            drawFluidStatusBarPerChar(
                canvas = canvas,
                time = time,
                curLeft = curLeft,
                curTop = curTop,
                curW = curW,
                curH = curH,
                curStretch = curStretch,
                sbBaseHeight = targetRect.height(),
                sbTextSizePx = sbTextSizePx,
                sbColor = sbColor,
                fluidTint = tint,
                mixT = mixT,
                fromAlpha = fromAlpha,
                toAlpha = toAlpha,
                fluidPaint = fluidPaint,
                sbPaint = sbPaint,
            )
        }

        override fun land() {
            flying = false
            setStatusBarHidden(false)
            remove()
        }
    }

    /**
     * PrimaryBouncer unlock -> Home Clock Widget flight (`fontHeight == -2`):
     * Takes off from the real top-left StatusBar `R.id.clock` rect, hides the real status bar
     * clock during takeoff (`p < 0.20`), softly fades it back in (`120ms`) once the detached
     * clock leaves the top bar ("split-pull"), morphs via Blur-Bridge (`0.20 -> 0.55`) into
     * either `FluidDigits` or any of the 94 custom `ClockStyle` faces (`widget.snapshot`), and
     * ramps into live desktop liquid glass (`0.55 -> 1.00`) for a zero-flicker handoff.
     */
    private inner class StatusBarToHomeFlight(
        targetWidget: LockscreenClockWidgetView,
        bounds: Rect,
    ) : Flight(targetWidget, bounds) {
        private val fluidClock = targetWidget.fluid
        private val customFace: Bitmap? = if (fluidClock == null) targetWidget.snapshot else null
        private val fluidPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val sbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val facePaint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val box = RectF()
        private val textBounds = Rect()
        private val time: String
        private val tint: Int
        private val sbTextSizePx: Float
        private val sbColor: Int
        private var releasedStatusBarClock = false

        init {
            val snap = latestStatusBarSnapshot
            time = fluidClock?.currentTime
                ?: snap?.text?.takeIf { it.isNotBlank() }
                ?: CosClock.time(launcher)
            tint = fluidClock?.clockTint ?: CosClock.tint(launcher)
            sbTextSizePx = snap?.textSizePx?.takeIf { it > 4f }
                ?: TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f, launcher.resources.displayMetrics)
            sbColor = snap?.textColor ?: Color.WHITE

            if (fluidClock != null) {
                fluidClock.digitsShown = false
                fluidClock.dateAlpha = 0f
            } else {
                targetWidget.setClockHidden(true)
            }
            setStatusBarHidden(true)
        }

        override fun onDraw(canvas: Canvas) {
            val (endRect, scale) = liveClock() ?: return
            val p = progress.coerceIn(0f, 1f)

            // Once detached clock clears the top-left status bar region, fade real R.id.clock back in.
            if (!releasedStatusBarClock && p >= 0.20f) {
                releasedStatusBarClock = true
                setStatusBarHidden(false, fadeInMs = STATUS_BAR_FADE_BACK_MS)
            }

            box.set(
                start.left + (endRect.left - start.left) * p,
                start.top + (endRect.top - start.top) * p,
                start.right + (endRect.right - start.right) * p,
                start.bottom + (endRect.bottom - start.bottom) * p,
            )

            // Blur-Bridge crossfade window: p in [0.20, 0.55] (0 = pure StatusBar font, 1 = Home clock).
            val toHomeT = ((p - 0.20f) / 0.35f).coerceIn(0f, 1f)
            val blurSigma = if (toHomeT > 0.001f && toHomeT < 0.999f) {
                sin(toHomeT * PI).toFloat() * (BLUR_PEAK_DP * density)
            } else {
                0f
            }
            applyBlurEffect(blurSigma)

            // Liquid glass unfolds over p in [0.55, 1.00].
            val glassWeight = ((p - 0.55f) / 0.45f).coerceIn(0f, 1f)

            if (fluidClock != null) {
                val rest = fluidClock.pose()
                val stretchT = ((p - 0.20f) / 0.55f).coerceIn(0f, 1f)
                val stretchEase = 1f - (1f - stretchT) * (1f - stretchT)
                val curStretch = STATUS_BAR_STRETCH + (rest.height - STATUS_BAR_STRETCH) * stretchEase

                val curW = box.width().coerceAtLeast(8f)
                val curH = box.height().coerceAtLeast(8f)
                val unitW = FluidDigits.width(time, 1f).coerceAtLeast(0.1f)
                val fluidTextSize = (curW / unitW).coerceAtLeast(4f)
                val fluidH = fluidTextSize * CosClock.heightEm(curStretch)
                val fluidTop = box.top + (curH - fluidH) / 2f
                val fluidPose = CosClock.Pose(box.left, fluidTop, fluidTextSize, curStretch)

                val glassRendered = if (glassWeight > 0.02f) {
                    renderFluidGlass(fluidPose, time, tint, glassWeight)
                } else {
                    flightGlass.hideOnly()
                    false
                }
                val solidHomeWeight = if (glassRendered) (1f - glassWeight) else 1f
                val fluidAlpha = (toHomeT * solidHomeWeight).coerceIn(0f, 1f)
                val sbAlpha = (1f - toHomeT).coerceIn(0f, 1f)

                drawFluidStatusBarPerChar(
                    canvas = canvas,
                    time = time,
                    curLeft = box.left,
                    curTop = box.top,
                    curW = curW,
                    curH = curH,
                    curStretch = curStretch,
                    sbBaseHeight = start.height(),
                    sbTextSizePx = sbTextSizePx,
                    sbColor = sbColor,
                    fluidTint = tint,
                    mixT = 1f - toHomeT,
                    fromAlpha = fluidAlpha,
                    toAlpha = sbAlpha,
                    fluidPaint = fluidPaint,
                    sbPaint = sbPaint,
                )
            } else if (customFace != null) {
                val glassRendered = if (glassWeight > 0.02f) {
                    renderFaceGlass(customFace, box, glassWeight, facePaint)
                } else {
                    flightGlass.hideOnly()
                    false
                }
                val solidFaceAlpha = (toHomeT * (if (glassRendered) (1f - glassWeight) else 1f)).coerceIn(0f, 1f)
                val sbAlpha = (1f - toHomeT).coerceIn(0f, 1f)

                if (sbAlpha > 0.01f) {
                    val scaleRatio = (box.height() / start.height().coerceAtLeast(1f)).coerceAtLeast(0.5f)
                    sbPaint.typeface = STATUS_BAR_TYPEFACE
                    sbPaint.textSize = (sbTextSizePx * scaleRatio).coerceAtLeast(8f)
                    sbPaint.textAlign = Paint.Align.CENTER
                    sbPaint.color = sbColor
                    sbPaint.alpha = (255f * sbAlpha).roundToInt().coerceIn(0, 255)
                    sbPaint.getTextBounds(time, 0, time.length, textBounds)
                    val baseline = box.centerY() - (textBounds.top + textBounds.bottom) / 2f
                    canvas.drawText(time, box.centerX(), baseline, sbPaint)
                }
                if (solidFaceAlpha > 0.01f) {
                    facePaint.alpha = (255f * solidFaceAlpha).roundToInt().coerceIn(0, 255)
                    canvas.drawBitmap(customFace, null, box, facePaint)
                }
            }
        }

        override fun restoreHost() {
            super.restoreHost()
            if (fluidClock != null) {
                fluidClock.digitsShown = true
                fluidClock.dateAlpha = 1f
            } else {
                widget?.setClockHidden(false)
            }
        }

        override fun land() {
            flying = false
            applyBlurEffect(0f)
            setStatusBarHidden(false)
            if (fluidClock != null) {
                fluidClock.digitsShown = true
                fluidClock.refreshGlassNow(takeOver = true)
                postOnAnimation { remove() }
                dateAnimator?.cancel()
                dateAnimator =
                    ValueAnimator.ofFloat(0f, 1f).apply {
                        duration = DATE_FADE_MS
                        addUpdateListener { fluidClock.dateAlpha = it.animatedValue as Float }
                        start()
                    }
            } else {
                widget?.setClockHidden(false)
                widget?.refreshGlassNow(takeOver = true)
                postOnAnimation { remove() }
            }
        }
    }

    data class StatusBarClockSnapshot(
        val rect: Rect,
        val textSizePx: Float,
        val textColor: Int,
        val text: String,
    )

    companion object {
        const val ACTION_STATUS_BAR_CLOCK_SNAPSHOT = "org.prismengine.action.STATUS_BAR_CLOCK_SNAPSHOT"
        private const val ACTION_SET_STATUSBAR_CLOCK_HIDDEN = "org.prismengine.action.SET_STATUSBAR_CLOCK_HIDDEN"
        private const val EXTRA_LEFT = "left"
        private const val EXTRA_TOP = "top"
        private const val EXTRA_RIGHT = "right"
        private const val EXTRA_BOTTOM = "bottom"
        private const val EXTRA_TEXT_SIZE_PX = "text_size_px"
        private const val EXTRA_TEXT_COLOR = "text_color"
        private const val EXTRA_TEXT = "text"
        private const val EXTRA_HIDDEN = "hidden"
        private const val EXTRA_FADE_IN_MS = "fade_in_ms"

        private const val FONT_HEIGHT_FROM_STATUS_BAR = -2
        private const val STATUS_BAR_STRETCH = 60f
        private const val BLUR_PEAK_DP = 2.5f
        private const val STATUS_BAR_FADE_BACK_MS = 120L
        private val STATUS_BAR_TYPEFACE: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

        @Volatile
        private var latestStatusBarSnapshot: StatusBarClockSnapshot? = null

        @JvmStatic
        fun updateStatusBarClockSnapshot(intent: Intent) {
            val l = intent.getIntExtra(EXTRA_LEFT, 0)
            val t = intent.getIntExtra(EXTRA_TOP, 0)
            val r = intent.getIntExtra(EXTRA_RIGHT, 0)
            val b = intent.getIntExtra(EXTRA_BOTTOM, 0)
            if (r - l < 8 || b - t < 8) return
            val ts = intent.getFloatExtra(EXTRA_TEXT_SIZE_PX, 0f)
            val col = intent.getIntExtra(EXTRA_TEXT_COLOR, Color.WHITE)
            val txt = intent.getStringExtra(EXTRA_TEXT).orEmpty()
            latestStatusBarSnapshot = StatusBarClockSnapshot(Rect(l, t, r, b), ts, col, txt)
        }

        private const val ZOOM = 1.18f
        private const val ALPHA_RESPONSE = 0.2f
        private const val DATE_FADE_MS = 200L
        private const val FAIL_SAFE_MS = 2500L
        private const val PREPARE_PROTECT_MS = 400L
        private const val FLIGHT_PROTECT_MS = 600L

        private fun force(to: Float, response: Float, bounce: Float) =
            forceWithDamping(to, response, (1f - bounce).coerceIn(0.5f, 1f))

        private fun forceWithDamping(to: Float, response: Float, damping: Float) =
            SpringForce(to).apply {
                val omega = 2 * PI / response.coerceIn(0.15f, 1f)
                stiffness = (omega * omega).toFloat()
                dampingRatio = damping.coerceIn(0.5f, 1f)
            }
    }
}

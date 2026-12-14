/*
 * Copyright (C) 2026 The PenguinOS Project
 * Copyright (C) 2026 AuroraAOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.quickstep.cos

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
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
                if (widget != null) {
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

        open fun restoreHost() {}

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
                CosClock.draw(maskCanvas, maskPaint, time, localPose, tint, 1f)
            }
        }

        fun remove() {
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
            if (alpha > 0.02f && PrismLauncherClockGlass.isEnabled(launcher)) {
                val loc = IntArray(2).also { layer.getLocationInSurface(it) }
                val rect = Rect(
                    floor(loc[0] + box.left).toInt(),
                    floor(loc[1] + box.top).toInt(),
                    ceil(loc[0] + box.right).toInt(),
                    ceil(loc[1] + box.bottom).toInt(),
                )
                val localDst = RectF(0f, 0f, rect.width().toFloat(), rect.height().toFloat())
                val rendered = flightGlass.render(
                    hostView = this,
                    boundsInSurface = rect,
                    alpha = alpha,
                    contentKey = System.identityHashCode(face),
                    layerZ = 1,
                    takeOver = true,
                ) { maskCanvas ->
                    maskCanvas.drawBitmap(face, null, localDst, paint)
                }
                if (rendered) return
            }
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

    private inner class StatusBarFlight(bounds: Rect, fontHeight: Int) : Flight(null, bounds) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val time = CosClock.time(launcher)
        private val tint = CosClock.tint(launcher)
        private val from: CosClock.Pose
        private val target: CosClock.Pose

        init {
            val h = if (fontHeight > 0) fontHeight.coerceIn(1, 1000) else 330
            from = CosClock.Pose(
                start.left,
                start.top,
                CosClock.textSizeFor(paint, time, start.width(), h),
                h.toFloat(),
            )
            val dm = launcher.resources.displayMetrics
            val origin = IntArray(2).also { layer.getLocationOnScreen(it) }
            val insets = layer.rootWindowInsets
            val statusBarH = insets
                ?.getInsets(WindowInsets.Type.statusBars())?.top
                ?.takeIf { it > 0 }
                ?: TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 32f, dm).toInt()
            val targetTextSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f, dm)
            val targetStretch = 60f
            val targetH = targetTextSize * CosClock.heightEm(targetStretch)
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
            target = CosClock.Pose(targetLeft, targetTop, targetTextSize, targetStretch)
        }

        override fun onDraw(canvas: Canvas) {
            val p = progress.coerceIn(0f, 1f)
            val pose = from.lerp(target, p)
            val alpha = if (p <= 0.65f) 1f else (1f - (p - 0.65f) / 0.35f).coerceIn(0f, 1f)
            if (alpha <= 0.02f) {
                flightGlass.hideOnly()
                return
            }
            // Crossfade out of liquid glass as the digits shrink toward 14sp status-bar size,
            // avoiding refraction artifacts on tiny glyphs while smoothly matching the solid
            // status-bar clock at landing.
            val glassAlpha = ((1f - p / 0.55f) * alpha).coerceIn(0f, 1f)
            if (glassAlpha > 0.05f && renderFluidGlass(pose, time, tint, glassAlpha)) {
                val solidAlpha = ((p / 0.55f).coerceIn(0f, 1f) * alpha).coerceIn(0f, 1f)
                if (solidAlpha > 0.02f) {
                    CosClock.draw(canvas, paint, time, pose, tint, solidAlpha)
                }
            } else {
                flightGlass.hideOnly()
                CosClock.draw(canvas, paint, time, pose, tint, alpha)
            }
        }

        override fun land() {
            flying = false
            remove()
        }
    }

    private companion object {
        const val ZOOM = 1.18f
        const val ALPHA_RESPONSE = 0.2f
        const val DATE_FADE_MS = 200L
        const val FAIL_SAFE_MS = 2500L
        const val PREPARE_PROTECT_MS = 400L
        const val FLIGHT_PROTECT_MS = 600L

        fun force(to: Float, response: Float, bounce: Float) =
            forceWithDamping(to, response, (1f - bounce).coerceIn(0.5f, 1f))

        fun forceWithDamping(to: Float, response: Float, damping: Float) =
            SpringForce(to).apply {
                val omega = 2 * PI / response.coerceIn(0.15f, 1f)
                stiffness = (omega * omega).toFloat()
                dampingRatio = damping.coerceIn(0.5f, 1f)
            }
    }
}

// SPDX-License-Identifier: Apache-2.0
/*
 * ROM-native single-pass dual-style (Kyant0 + QS-aligned HyperLight) liquid glass for Launcher3
 * Home Clock Widget & Unlock Flight (`CosClockView`, `LockscreenClockWidgetView.FaceView`,
 * `CosClockUnlock`).
 */
package com.android.launcher3.glass

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Rect
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Surface
import android.view.SurfaceControl
import android.view.View
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import org.json.JSONObject

class PrismLauncherClockGlass {
    private var attachedView: View? = null
    private var parent: SurfaceControl? = null
    private var glyphLayer: SurfaceControl? = null
    private var glyphSurface: Surface? = null
    private var shader: IBinder? = null
    private var bufferW = 0
    private var bufferH = 0
    private var consecutiveFailures = 0

    private val giveUp: Boolean
        get() = consecutiveFailures >= MAX_CONSECUTIVE_FAILURES

    /**
     * Renders the clock as real-scene liquid glass (Kyant0 or QS-aligned HyperLight).
     * Pass [takeOver] = true during unlock landing handoff so the home clock atomically takes over
     * the glass layer before the flight glass is removed (zero-frame gap).
     */
    fun render(
        hostView: View,
        boundsInSurface: Rect,
        alpha: Float,
        @Suppress("UNUSED_PARAMETER") contentKey: Int,
        layerZ: Int = -1,
        takeOver: Boolean = false,
        scaleX: Float = 1f,
        scaleY: Float = 1f,
        clipRect: Rect? = null,
        drawMask: (Canvas) -> Unit,
    ): Boolean {
        val a = alpha.coerceIn(0f, 1f)
        if (!isEnabled(hostView.context) || !hostView.isAttachedToWindow || a <= 0.02f) {
            hideOnly()
            return false
        }
        val opt = loadLockClockOptics(hostView.context) ?: run {
            release()
            return false
        }
        if (giveUp) {
            hideOnly()
            return false
        }
        val owner = activeInstance
        if (owner != null && owner !== this && !takeOver) {
            hideOnly()
            return false
        }
        val parentSc = hostView.viewRootImpl?.surfaceControl ?: run {
            hideOnly()
            return false
        }
        if (!parentSc.isValid) {
            hideOnly()
            return false
        }
        val w = boundsInSurface.width()
        val h = boundsInSurface.height()
        if (w < 8 || h < 8) {
            hideOnly()
            return false
        }
        if (!ensureLayer(parentSc, w, h)) {
            hideOnly()
            return false
        }
        val surface = glyphSurface ?: run {
            hideOnly()
            return false
        }
        val maskOk = runCatching {
            val canvas = surface.lockCanvas(null)
            try {
                canvas.drawColor(0, PorterDuff.Mode.CLEAR)
                drawMask(canvas)
            } finally {
                surface.unlockCanvasAndPost(canvas)
            }
            true
        }.onFailure {
            Log.w(TAG, "Launcher clock mask render failed", it)
        }.getOrDefault(false)
        if (!maskOk) {
            noteFailure("mask render")
            hideOnly()
            return false
        }
        val darkMode = (hostView.context.resources.configuration.uiMode
            and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val applied = applyLayer(
            boundsInSurface,
            a,
            opt,
            hostView.resources.displayMetrics.density,
            layerZ,
            darkMode,
            scaleX.coerceAtLeast(0.01f),
            scaleY.coerceAtLeast(0.01f),
            clipRect,
        )
        if (!applied) {
            noteFailure("layer transaction")
            hideOnly()
            return false
        }
        consecutiveFailures = 0
        val previous = activeInstance
        if (previous != null && previous !== this) previous.hideOnly()
        activeInstance = this
        attachedView = hostView
        return true
    }

    fun hideOnly() {
        glyphLayer?.let { sc ->
            runCatching {
                val tx = SurfaceControl.Transaction()
                tx.hide(sc).apply()
            }
        }
    }

    fun release() {
        releaseSurfaceOnly()
        shader?.let { token ->
            runCatching { SurfaceControl.unregisterShader(token) }
                .onFailure { Log.w(TAG, "Could not unregister launcher clock shader", it) }
        }
        shader = null
        attachedView = null
        consecutiveFailures = 0
        if (activeInstance === this) activeInstance = null
    }

    private fun noteFailure(what: String) {
        consecutiveFailures++
        Log.w(TAG, "launcher clock glass failure ($what) count=$consecutiveFailures")
    }

    private fun ensureLayer(parentSc: SurfaceControl, w: Int, h: Int): Boolean {
        val needW = quantize(w)
        val needH = quantize(h)
        if (parent === parentSc && glyphLayer != null && bufferW >= needW && bufferH >= needH) return true
        releaseSurfaceOnly()
        return runCatching {
            val sc = SurfaceControl.Builder()
                .setName(NAME)
                .setParent(parentSc)
                .setBufferSize(needW, needH)
                .setFormat(PixelFormat.TRANSLUCENT)
                .setHidden(true)
                .build()
            glyphLayer = sc
            glyphSurface = Surface(sc)
            parent = parentSc
            bufferW = needW
            bufferH = needH
            true
        }.onFailure {
            Log.w(TAG, "Launcher clock layer creation failed", it)
            noteFailure("layer creation")
        }.getOrDefault(false)
    }

    private fun quantize(value: Int): Int {
        if (value <= 0) return BUFFER_QUANTUM
        val q = ((value + BUFFER_QUANTUM - 1) / BUFFER_QUANTUM) * BUFFER_QUANTUM
        return q.coerceIn(BUFFER_QUANTUM, MAX_BUFFER_SIZE)
    }

    private fun applyLayer(
        bounds: Rect,
        alpha: Float,
        opt: PrismKyantGlass.Optics,
        density: Float,
        layerZ: Int,
        darkMode: Boolean,
        scaleX: Float,
        scaleY: Float,
        clipRect: Rect?,
    ): Boolean {
        val sc = glyphLayer ?: return false
        val token = shader ?: SurfaceControl.registerShader(NAME, GLYPH_SHADER)?.also { shader = it }
            ?: return false
        return runCatching {
            val w = bounds.width()
            val h = bounds.height()
            val crop = if (clipRect != null) {
                Rect(
                    clipRect.left.coerceIn(0, w),
                    clipRect.top.coerceIn(0, h),
                    clipRect.right.coerceIn(0, w),
                    clipRect.bottom.coerceIn(0, h),
                )
            } else {
                Rect(0, 0, w, h)
            }
            if (crop.width() < 2 || crop.height() < 2) {
                hideOnly()
                return false
            }
            val blurPx = (opt.blurRadiusDp * density * 0.65f).roundToInt().coerceAtLeast(0)
            val refractionHeight = (opt.refractionHeightDp * density * 0.5f)
                .coerceIn(4f * density, 22f * density)
            val refractionPx = (22f * density * opt.refraction).coerceIn(0f, 32f * density)
            val stepPx = (2.0f * density).coerceIn(1.5f, 6.0f)
            val angleRad = Math.toRadians(opt.lightAngleDeg.toDouble())
            val isHl = opt.isHyperLight
            val tint = opt.tint
            val tintAlpha = if (tint == null) {
                if (isHl) 0f else 0.10f
            } else {
                (Color.alpha(tint) / 255f).coerceIn(0f, 0.45f)
            }
            val tintR = if (tint == null) 1f else Color.red(tint) / 255f
            val tintG = if (tint == null) 1f else Color.green(tint) / 255f
            val tintB = if (tint == null) 1f else Color.blue(tint) / 255f
            val inner = if (isHl) opt.innerTint else null
            val innerAlpha = if (inner == null) 0f else (Color.alpha(inner) / 255f).coerceIn(0f, 1f)
            val innerR = if (inner == null) 1f else Color.red(inner) / 255f
            val innerG = if (inner == null) 1f else Color.green(inner) / 255f
            val innerB = if (inner == null) 1f else Color.blue(inner) / 255f
            val borderThicknessPx = (if (isHl) opt.borderThicknessDp else 0.75f) * density

            // 8 float4 uniforms = 128 bytes matching SystemUI PrismClockGlyphGlass.GLYPH_SHADER.
            val uniforms = ByteBuffer.allocate(128).order(ByteOrder.nativeOrder())
                // geometry (0..3)
                .putFloat(w.toFloat())
                .putFloat(h.toFloat())
                .putFloat(refractionHeight)
                .putFloat(if (isHl) 1f else 0f)
                // optics (4..7)
                .putFloat(refractionPx)
                .putFloat(stepPx)
                .putFloat(opt.depthEffect.coerceIn(0f, 1f))
                .putFloat(opt.chromatic.coerceIn(0f, 0.35f))
                // lightSat (8..11)
                .putFloat(cos(angleRad).toFloat())
                .putFloat(sin(angleRad).toFloat())
                .putFloat(opt.saturation.coerceIn(0.5f, 2f))
                .putFloat(opt.brightness.coerceIn(0.6f, 1.6f))
                // tintColor (12..15)
                .putFloat(tintR)
                .putFloat(tintG)
                .putFloat(tintB)
                .putFloat(tintAlpha)
                // hlCore (16..19)
                .putFloat(opt.softGlow.coerceIn(0f, 1f))
                .putFloat(opt.reflection.coerceIn(0f, 1f))
                .putFloat(opt.directionalLight.coerceIn(0f, 1f))
                .putFloat(opt.burn.coerceIn(0f, 1f))
                // hlBorder (20..23)
                .putFloat(opt.edgeHighlight.coerceIn(0f, 1f))
                .putFloat(borderThicknessPx)
                .putFloat(if (opt.dynamicBorder) 1f else 0f)
                .putFloat(innerAlpha)
                // innerTint (24..27)
                .putFloat(innerR)
                .putFloat(innerG)
                .putFloat(innerB)
                .putFloat(innerAlpha)
                // misc (28..31)
                .putFloat(if (darkMode) 1f else 0f)
                .putFloat(borderThicknessPx)
                .putFloat(0.8f * density)
                .putFloat(if (isHl) opt.blendStrength.coerceIn(0f, 1f) else 0f)
                .array()

            val tx = SurfaceControl.Transaction()
            tx.setLayer(sc, layerZ)
                .setPosition(sc, bounds.left.toFloat(), bounds.top.toFloat())
                .setMatrix(sc, scaleX, 0f, 0f, scaleY)
                .setCrop(sc, crop)
                .setBackgroundBlurRadius(sc, blurPx)
                .setPostProcess(sc, token, uniforms, SurfaceControl.Transaction.SAMPLE_BEHIND)
                .setAlpha(sc, alpha)
                .show(sc)
                .apply()
            true
        }.onFailure {
            Log.w(TAG, "Launcher clock layer transaction failed", it)
        }.getOrDefault(false)
    }

    private fun releaseSurfaceOnly() {
        glyphSurface?.release()
        glyphSurface = null
        glyphLayer?.let { sc ->
            runCatching {
                if (sc.isValid) {
                    val tx = SurfaceControl.Transaction()
                    tx.remove(sc).apply()
                }
            }
            sc.release()
        }
        glyphLayer = null
        parent = null
        bufferW = 0
        bufferH = 0
    }

    companion object {
        private const val TAG = "PrismLauncherClockGlass"
        private const val NAME = "PrismLauncherClockGlass"
        private const val KEY_CLOCK_LIQUID_GLASS = "lock_screen_clock_liquid_glass"
        private const val SECURE_GLASS_KEY = "prism_glass_json"
        private const val MAX_CONSECUTIVE_FAILURES = 3
        private const val BUFFER_QUANTUM = 128
        private const val MAX_BUFFER_SIZE = 4096

        @Volatile private var activeInstance: PrismLauncherClockGlass? = null

        private const val ACTION_CLOCK_SNAPSHOT = "org.prismengine.action.CLOCK_SNAPSHOT"
        private const val SNAPSHOT_INTERVAL_MS = 400L
        @Volatile private var lastSnapshotMs = 0L
        private val lastSnapshotRect = Rect()

        /**
         * Returns true only when it is safe to show the `z = 1` clock glass overlay on top of the
         * Launcher window: Launcher must be in [LauncherState.NORMAL] (not AllApps, Overview, or
         * SpringLoaded widget-edit mode), with no floating view open (folders, popups, resize
         * frames) and no active drag operation. Otherwise the clock falls back cleanly to in-view
         * canvas drawing so drawers/folders/resize handles naturally cover it.
         */
        @JvmStatic
        fun shouldShowHomeClockGlass(view: View): Boolean {
            if (!view.isAttachedToWindow || !view.isShown) return false
            val launcher = runCatching { Launcher.getLauncher(view.context) }.getOrNull() ?: return true
            if (!launcher.isInState(LauncherState.NORMAL)) return false
            if (AbstractFloatingView.getTopOpenView(launcher) != null) return false
            if (launcher.dragController?.isDragging == true) return false
            return true
        }

        /** Returns the accumulated `(scaleX, scaleY)` of [view] and all its ancestor views. */
        @JvmStatic
        fun effectiveScale(view: View): Pair<Float, Float> {
            var sx = 1f
            var sy = 1f
            var v: View? = view
            while (v != null) {
                sx *= v.scaleX
                sy *= v.scaleY
                v = v.parent as? View
            }
            return sx.coerceAtLeast(0.01f) to sy.coerceAtLeast(0.01f)
        }

        @JvmStatic
        fun publishSnapshot(view: View, rectInSurface: Rect) {
            if (rectInSurface.width() < 8 || rectInSurface.height() < 8) return
            val surfaceLoc = IntArray(2).also { view.getLocationInSurface(it) }
            val screenLoc = IntArray(2).also { view.getLocationOnScreen(it) }
            val dx = screenLoc[0] - surfaceLoc[0]
            val dy = screenLoc[1] - surfaceLoc[1]
            val screenRect = Rect(
                rectInSurface.left + dx,
                rectInSurface.top + dy,
                rectInSurface.right + dx,
                rectInSurface.bottom + dy,
            )
            val now = SystemClock.uptimeMillis()
            if (now - lastSnapshotMs < SNAPSHOT_INTERVAL_MS && screenRect == lastSnapshotRect) return
            lastSnapshotMs = now
            lastSnapshotRect.set(screenRect)
            runCatching {
                view.context.sendBroadcast(
                    Intent(ACTION_CLOCK_SNAPSHOT)
                        .setPackage("com.android.systemui")
                        .putExtra("left", screenRect.left)
                        .putExtra("top", screenRect.top)
                        .putExtra("right", screenRect.right)
                        .putExtra("bottom", screenRect.bottom),
                )
            }.onFailure { Log.w(TAG, "Could not publish clock snapshot", it) }
        }

        private val PATHS = arrayOf(
            "/data/system/prism/active/glass.json",
            "/data/system/prism/active/system/glass.json",
        )
        private const val CHECK_INTERVAL_MS = 500L

        @Volatile private var lastCheckMs = 0L
        @Volatile private var lastModified = -1L
        @Volatile private var lastSecure: String? = null
        @Volatile private var cachedOptics: PrismKyantGlass.Optics? = PrismKyantGlass.Optics()

        @JvmStatic
        fun invalidateConfig() {
            lastCheckMs = 0L
            lastModified = -1L
            lastSecure = null
        }

        @JvmStatic
        fun isEnabled(context: Context): Boolean {
            val toggle = runCatching {
                Settings.Secure.getInt(context.contentResolver, KEY_CLOCK_LIQUID_GLASS, 1) != 0
            }.getOrDefault(true)
            return toggle && loadLockClockOptics(context) != null
        }

        @JvmStatic
        fun effectiveAlpha(view: View): Float {
            if (!view.isShown) return 0f
            var a = view.alpha
            var p = view.parent
            while (p is View && a > 0.01f) {
                if (p.visibility != View.VISIBLE) return 0f
                a *= p.alpha
                p = p.parent
            }
            return a.coerceIn(0f, 1f)
        }

        private fun parseColor(obj: JSONObject?, key: String): Int? {
            if (obj == null || !obj.has(key) || obj.isNull(key)) return null
            val raw = obj.optString(key, "").trim()
            if (raw.isEmpty()) return null
            return runCatching { Color.parseColor(raw) }.getOrNull()
        }

        private fun parseLockClockOptics(json: JSONObject): PrismKyantGlass.Optics? {
            if (!json.optBoolean("enabled", true) || !json.optBoolean("lock", true)) return null
            val ov = json.optJSONObject("lockClockOverride")
            fun str(k: String, d: String) =
                if (ov != null && ov.has(k) && !ov.isNull(k)) ov.optString(k, d) else json.optString(k, d)
            fun flt(k: String, d: Double) =
                (if (ov != null && ov.has(k) && !ov.isNull(k)) ov.optDouble(k, d) else json.optDouble(k, d)).toFloat()
            fun bool(k: String, d: Boolean) =
                if (ov != null && ov.has(k) && !ov.isNull(k)) ov.optBoolean(k, d) else json.optBoolean(k, d)
            return PrismKyantGlass.Optics(
                style = str("style", "hyperlight"),
                refraction = flt("refraction", 0.85).coerceIn(0f, 1f),
                refractionHeightDp = flt("refractionHeightDp", 22.0).coerceIn(4f, 64f),
                depthEffect = flt("depthEffect", 0.45).coerceIn(0f, 1f),
                blurRadiusDp = flt("blurRadiusDp", 14.0).coerceIn(0f, 48f),
                edgeHighlight = flt("edgeHighlight", 0.50).coerceIn(0f, 1f),
                chromatic = flt("chromatic", 0.08).coerceIn(0f, 0.5f),
                saturation = flt("saturation", 1.35).coerceIn(0.5f, 2f),
                lightAngleDeg = flt("lightAngleDeg", 235.0).coerceIn(0f, 360f),
                tint = parseColor(ov, "tint") ?: parseColor(json, "tint"),
                softGlow = flt("softGlow", 0.25).coerceIn(0f, 1f),
                brightness = flt("brightness", 1.05).coerceIn(0.6f, 1.6f),
                reflection = flt("reflection", 0.35).coerceIn(0f, 1f),
                directionalLight = flt("directionalLight", 0.55).coerceIn(0f, 1f),
                innerTint = parseColor(ov, "innerTint") ?: parseColor(json, "innerTint"),
                burn = flt("burn", 0.10).coerceIn(0f, 1f),
                borderThicknessDp = flt("borderThicknessDp", 0.85).coerceIn(0.25f, 2.5f),
                dynamicBorder = bool("dynamicBorder", true),
                blendStrength = flt("blendStrength", 0.35).coerceIn(0f, 1f),
            )
        }

        private fun loadLockClockOptics(context: Context? = null): PrismKyantGlass.Optics? {
            val now = SystemClock.uptimeMillis()
            if (now - lastCheckMs < CHECK_INTERVAL_MS && (lastModified != -1L || lastSecure != null)) {
                return cachedOptics
            }
            lastCheckMs = now
            val secure = runCatching {
                context?.contentResolver?.let { Settings.Secure.getString(it, SECURE_GLASS_KEY) }
            }.getOrNull()
            if (!secure.isNullOrEmpty()) {
                if (secure != lastSecure) {
                    cachedOptics = runCatching { parseLockClockOptics(JSONObject(secure)) }.getOrNull()
                    lastSecure = secure
                    lastModified = -1L
                }
                return cachedOptics
            }
            lastSecure = null
            val file = PATHS.map(::File).firstOrNull { it.isFile }
            if (file == null) {
                cachedOptics = PrismKyantGlass.Optics()
                lastModified = 0L
                return cachedOptics
            }
            val mtime = file.lastModified()
            if (mtime == lastModified) return cachedOptics
            cachedOptics = runCatching {
                parseLockClockOptics(JSONObject(file.readText()))
            }.getOrNull()
            lastModified = mtime
            return cachedOptics
        }

        // Dual-style (Kyant0 + QS-aligned HyperLight) glyph shader matching SystemUI 1:1.
        private val GLYPH_SHADER = """
            uniform shader inLayer;
            uniform shader inMask;
            uniform float4 geometry;
            uniform float4 optics;
            uniform float4 lightSat;
            uniform float4 tintColor;
            uniform float4 hlCore;
            uniform float4 hlBorder;
            uniform float4 innerTint;
            uniform float4 misc;

            float3 blendOverlay(float3 b, float3 s) {
                return float3(
                    b.r < 0.5 ? 2.0 * b.r * s.r : 1.0 - 2.0 * (1.0 - b.r) * (1.0 - s.r),
                    b.g < 0.5 ? 2.0 * b.g * s.g : 1.0 - 2.0 * (1.0 - b.g) * (1.0 - s.g),
                    b.b < 0.5 ? 2.0 * b.b * s.b : 1.0 - 2.0 * (1.0 - b.b) * (1.0 - s.b));
            }
            float3 blendColorDodge(float3 b, float3 s) {
                return float3(
                    b.r <= 0.0 ? 0.0 : (s.r >= 1.0 ? 1.0 : min(1.0, b.r / (1.0 - s.r))),
                    b.g <= 0.0 ? 0.0 : (s.g >= 1.0 ? 1.0 : min(1.0, b.g / (1.0 - s.g))),
                    b.b <= 0.0 ? 0.0 : (s.b >= 1.0 ? 1.0 : min(1.0, b.b / (1.0 - s.b))));
            }
            float3 blendColorBurn(float3 b, float3 s) {
                return float3(
                    b.r >= 1.0 ? 1.0 : (s.r <= 0.0 ? 0.0 : 1.0 - min(1.0, (1.0 - b.r) / s.r)),
                    b.g >= 1.0 ? 1.0 : (s.g <= 0.0 ? 0.0 : 1.0 - min(1.0, (1.0 - b.g) / s.g)),
                    b.b >= 1.0 ? 1.0 : (s.b <= 0.0 ? 0.0 : 1.0 - min(1.0, (1.0 - b.b) / s.b)));
            }
            float3 applyBlendLayer(float3 base, float4 color, int mode) {
                float3 blended = color.rgb;
                if (mode == 1) blended = blendOverlay(base, color.rgb);
                else if (mode == 2) blended = blendColorDodge(base, color.rgb);
                else if (mode == 3) blended = blendColorBurn(base, color.rgb);
                return mix(base, blended, color.a);
            }
            float3 hyperLightPalette(float3 base, float darkMode, float strength) {
                float3 c = base;
                if (darkMode >= 0.5) {
                    c = applyBlendLayer(c, float4(0.80, 0.80, 0.80, 0.78 * strength), 3);
                    c = applyBlendLayer(c, float4(0.322, 0.322, 0.322, 0.18 * strength), 0);
                } else {
                    c = applyBlendLayer(c, float4(0.455, 0.455, 0.455, 0.90 * strength), 1);
                    c = applyBlendLayer(c, float4(0.322, 0.322, 0.322, 0.60 * strength), 2);
                    c = applyBlendLayer(c, float4(0.82, 0.82, 0.82, 0.20 * strength), 0);
                }
                return c;
            }

            half4 main(float2 coord) {
                float2 size = max(geometry.xy, float2(2.0));
                float styleMode = geometry.w;
                float centerA = float(inMask.eval(coord).a);
                if (centerA < 0.006) {
                    return half4(0.0);
                }
                float stepPx = max(optics.y, 1.0);
                float aL = float(inMask.eval(clamp(coord - float2(stepPx, 0.0), float2(0.0), size - 1.0)).a);
                float aR = float(inMask.eval(clamp(coord + float2(stepPx, 0.0), float2(0.0), size - 1.0)).a);
                float aT = float(inMask.eval(clamp(coord - float2(0.0, stepPx), float2(0.0), size - 1.0)).a);
                float aB = float(inMask.eval(clamp(coord + float2(0.0, stepPx), float2(0.0), size - 1.0)).a);
                float2 grad = float2(aL - aR, aT - aB);
                float gradLen = length(grad);
                float2 normal = gradLen > 0.002 ? (grad / gradLen) : float2(0.0, -1.0);
                float edgeFactor = clamp(gradLen * 1.65, 0.0, 1.0);

                float refractionPx = optics.x;
                float chromatic = optics.w;
                float2 refracted = clamp(
                    coord - normal * refractionPx * (0.30 + 0.70 * edgeFactor),
                    float2(0.0), size - 1.0
                );
                float3 bg;
                if (chromatic > 0.002 && edgeFactor > 0.08) {
                    float2 disp = normal * refractionPx * chromatic * 0.55 * edgeFactor;
                    float r = float(inLayer.eval(clamp(refracted + disp, float2(0.0), size - 1.0)).r);
                    float g = float(inLayer.eval(refracted).g);
                    float b = float(inLayer.eval(clamp(refracted - disp, float2(0.0), size - 1.0)).b);
                    bg = float3(r, g, b);
                } else {
                    bg = float3(inLayer.eval(refracted).rgb);
                }

                float2 lightDir = normalize(lightSat.xy);
                float saturation = lightSat.z;
                float brightness = lightSat.w;

                float3 c = mix(float3(dot(bg, float3(0.213, 0.715, 0.072))), bg, saturation);

                if (styleMode >= 0.5) {
                    float darkMode = misc.x;
                    float blendStrength = clamp(misc.w, 0.0, 1.0);
                    float dynamicBorder = hlBorder.z;

                    c = hyperLightPalette(c, darkMode, blendStrength);
                    c = clamp(c * brightness, float3(0.0), float3(1.0));

                    float2 normPos = (coord - size * 0.5) / max(size * 0.5, float2(1.0));
                    float radialGlow = clamp(1.0 - length(normPos * float2(0.85, 1.0)) * 0.72, 0.0, 1.0);
                    c += float3(0.10 * hlCore.x * radialGlow);

                    float sheen = clamp(dot(normPos, -lightDir) * 0.5 + 0.5, 0.0, 1.0);
                    c += float3(0.10 * hlCore.y * smoothstep(0.25, 1.0, sheen));

                    c = mix(c, float3(tintColor.rgb), clamp(tintColor.a, 0.0, 1.0));
                    float centerMask = clamp(1.0 - length(normPos), 0.0, 1.0);
                    c = mix(c, float3(innerTint.rgb),
                            clamp(innerTint.a, 0.0, 1.0) * (0.35 + 0.65 * centerMask));

                    float burn = clamp(hlCore.w, 0.0, 1.0);
                    c = clamp(c + float3(burn * 0.35 * smoothstep(0.38, 1.0, c)),
                              float3(0.0), float3(1.0));

                    float2 light2 = dynamicBorder >= 0.5
                        ? float2(lightDir.x * 0.85 - lightDir.y * 0.53,
                                 lightDir.x * 0.53 + lightDir.y * 0.85)
                        : float2(0.47, 0.88);
                    float lobe1 = pow(max(dot(normal, lightDir), 0.0), 1.2) * 0.60;
                    float lobe2 = pow(max(dot(normal, light2), 0.0), 1.6) * 0.35;
                    float rimIntensity = clamp(hlCore.z, 0.0, 1.0)
                        * (edgeFactor * (lobe1 + lobe2) + 0.04);
                    c += float3(rimIntensity);
                } else {
                    c = mix(c, float3(tintColor.rgb), clamp(tintColor.a, 0.0, 1.0));
                    float lobe = pow(abs(dot(normal, lightDir)), 1.0);
                    c += float3(clamp(hlBorder.x, 0.0, 1.0) * lobe * edgeFactor * 0.72);
                }

                c = clamp(c, float3(0.0), float3(1.0));
                float outA = clamp(centerA, 0.0, 1.0);
                return half4(half3(c) * half(outA), half(outA));
            }
        """.trimIndent()
    }
}

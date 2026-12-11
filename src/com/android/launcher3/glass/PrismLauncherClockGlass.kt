// SPDX-License-Identifier: Apache-2.0
/*
 * ROM-native single-pass liquid glass for Launcher3 Home Clock Widget & Unlock Flight
 * (`CosClockView`, `LockscreenClockWidgetView.FaceView`, `CosClockUnlock`):
 *   - A dedicated SurfaceControl child at z=1 with SAMPLE_BEHIND samples the REAL composited
 *     scene behind the clock (Launcher workspace/wallpaper, not a stale wallpaper bitmap).
 *   - The host draws its clock glyphs/face into the layer mask buffer; the 2-child glass shader
 *     refracts/colors the live backdrop. The host skips its own glyph draw while the layer is up.
 *   - Supports dual styles: Kyant0 ("kyant") and HyperLight ("hyperlight").
 */
package com.android.launcher3.glass

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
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
     * Renders the clock as real-scene liquid glass. Returns true when the dedicated glass layer
     * is drawing, so the host must skip its own glyph/face draw to avoid double composition.
     *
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
        // Another instance currently owns the single glass layer (e.g. the unlock flight took over
        // from the home clock). Unless explicitly handing off via `takeOver = true`, do not fight
        // it; fall back to the host's own drawing until the owner releases.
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
        val applied = applyLayer(boundsInSurface, a, opt, hostView.resources.displayMetrics.density, layerZ)
        if (!applied) {
            noteFailure("layer transaction")
            hideOnly()
            return false
        }
        consecutiveFailures = 0
        // Only one glass layer may be on screen: taking over hides the previous owner's layer so
        // the unlock handoff never shows two refracting layers in the same frame.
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

    /**
     * Keeps the layer alive across size changes: the buffer is allocated on a coarse grid and only
     * grows, while the live clock size is applied through `setCrop`. The unlock flight and the
     * stretch animation therefore never destroy and recreate the SurfaceControl per frame.
     */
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
    ): Boolean {
        val sc = glyphLayer ?: return false
        val token = shader ?: SurfaceControl.registerShader(NAME, GLYPH_SHADER)?.also { shader = it }
            ?: return false
        return runCatching {
            val w = bounds.width()
            val h = bounds.height()
            val blurPx = (opt.blurRadiusDp * density * 0.65f).roundToInt().coerceAtLeast(0)
            val refractionPx = (14f * density * opt.refraction).coerceIn(2f * density, 22f * density)
            val stepPx = (2.0f * density).coerceIn(1.5f, 6.0f)
            val angleRad = Math.toRadians(opt.lightAngleDeg.toDouble())
            val uniforms = ByteBuffer.allocate(80).order(ByteOrder.nativeOrder())
                .putFloat(w.toFloat())
                .putFloat(h.toFloat())
                .putFloat(0f)
                .putFloat(0f)
                .putFloat(refractionPx)
                .putFloat(stepPx)
                .putFloat(opt.depthEffect)
                .putFloat(opt.chromatic.coerceIn(0f, 0.5f))
                .putFloat(cos(angleRad).toFloat())
                .putFloat(sin(angleRad).toFloat())
                .putFloat(opt.saturation)
                .putFloat(opt.brightness)
                .putFloat(opt.softGlow)
                .putFloat(opt.reflection)
                .putFloat(opt.directionalLight)
                .putFloat(opt.burn)
                .putFloat(if (opt.isHyperLight) 1f else 0f)
                .putFloat(opt.edgeHighlight)
                .putFloat(1f)
                .putFloat(0f)
                .array()
            val tx = SurfaceControl.Transaction()
            tx.setLayer(sc, layerZ)
                .setPosition(sc, bounds.left.toFloat(), bounds.top.toFloat())
                .setMatrix(sc, 1f, 0f, 0f, 1f)
                .setCrop(sc, Rect(0, 0, w, h))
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
        /** Consecutive real failures before the glass gives up until the next release. */
        private const val MAX_CONSECUTIVE_FAILURES = 3
        private const val BUFFER_QUANTUM = 128
        private const val MAX_BUFFER_SIZE = 4096

        /** The single instance currently allowed to own a visible glass layer. */
        @Volatile private var activeInstance: PrismLauncherClockGlass? = null

        private const val ACTION_CLOCK_SNAPSHOT = "org.prismengine.action.CLOCK_SNAPSHOT"
        private const val SNAPSHOT_INTERVAL_MS = 400L
        @Volatile private var lastSnapshotMs = 0L
        private val lastSnapshotRect = Rect()

        /**
         * Publishes the on-screen rectangle of the visible home clock so SystemUI can fly the AOD
         * clock back from that position on screen-off. Throttled and change-gated: it is called on
         * every rendered frame.
         */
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
                softGlow = flt("softGlow", 0.25).coerceIn(0f, 1f),
                brightness = flt("brightness", 1.05).coerceIn(0.6f, 1.6f),
                reflection = flt("reflection", 0.35).coerceIn(0f, 1f),
                directionalLight = flt("directionalLight", 0.55).coerceIn(0f, 1f),
                burn = flt("burn", 0.10).coerceIn(0f, 1f),
                borderThicknessDp = flt("borderThicknessDp", 0.85).coerceIn(0.25f, 2.5f),
                dynamicBorder = bool("dynamicBorder", true),
            )
        }

        private fun loadLockClockOptics(context: Context? = null): PrismKyantGlass.Optics? {
            val now = SystemClock.uptimeMillis()
            if (now - lastCheckMs < CHECK_INTERVAL_MS && (lastModified != -1L || lastSecure != null)) {
                return cachedOptics
            }
            lastCheckMs = now
            // Mirror SystemUI's PrismGlassConfig priority: Settings.Secure.prism_glass_json wins
            // over file fallback so live changes from Settings take effect immediately.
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

        private val GLYPH_SHADER = """
            uniform shader inLayer;
            uniform shader inMask;
            uniform float4 geometry;
            uniform float4 optics;
            uniform float4 lightSat;
            uniform float4 hlCore;
            uniform float4 glassMeta;

            half4 main(float2 coord) {
                float2 size = max(geometry.xy, float2(1.0));
                half4 glyph = inMask.eval(coord);
                if (glyph.a <= 0.002) {
                    return half4(0.0);
                }
                half3 origRgb = clamp(glyph.rgb / half(max(glyph.a, 0.001)), half3(0.0), half3(1.0));

                float refractionPx = optics.x;
                float stepPx = optics.y;
                float chromatic = optics.w;
                float2 lightNormal = normalize(lightSat.xy);
                float saturation = lightSat.z;
                float brightness = lightSat.w;
                float styleMode = glassMeta.x;
                float edgeHighlight = glassMeta.y;

                float aL = inMask.eval(clamp(coord - float2(stepPx, 0.0), float2(0.0), size - 1.0)).a;
                float aR = inMask.eval(clamp(coord + float2(stepPx, 0.0), float2(0.0), size - 1.0)).a;
                float aT = inMask.eval(clamp(coord - float2(0.0, stepPx), float2(0.0), size - 1.0)).a;
                float aB = inMask.eval(clamp(coord + float2(0.0, stepPx), float2(0.0), size - 1.0)).a;
                float2 grad = float2(aL - aR, aT - aB);
                float gradLen = length(grad);
                float2 normal = gradLen > 0.002 ? (grad / gradLen) : float2(0.0, -1.0);
                float edgeFactor = clamp(gradLen * 1.65, 0.0, 1.0);

                float2 refracted = clamp(
                    coord - normal * refractionPx * (0.30 + 0.70 * edgeFactor),
                    float2(0.0),
                    size - 1.0
                );

                half3 bgRgb;
                if (chromatic > 0.002 && edgeFactor > 0.08) {
                    float2 disp = normal * refractionPx * chromatic * 0.55 * edgeFactor;
                    half r = inLayer.eval(clamp(refracted + disp, float2(0.0), size - 1.0)).r;
                    half g = inLayer.eval(refracted).g;
                    half b = inLayer.eval(clamp(refracted - disp, float2(0.0), size - 1.0)).b;
                    bgRgb = half3(r, g, b);
                } else {
                    bgRgb = inLayer.eval(refracted).rgb;
                }

                half lum = dot(bgRgb, half3(0.213, 0.715, 0.072));
                half3 glassRgb = clamp(mix(half3(lum), bgRgb, half(saturation)), half3(0.0), half3(1.0));
                glassRgb = mix(glassRgb, origRgb, half(0.40 * (1.0 - 0.35 * edgeFactor)));

                if (styleMode >= 0.5) {
                    glassRgb = clamp(glassRgb * half(brightness) + half3(hlCore.x * 0.14), half3(0.0), half3(1.0));
                    float bevel = clamp(dot(normal, lightNormal), 0.0, 1.0);
                    glassRgb = clamp(
                        glassRgb + half3(bevel * hlCore.z * edgeFactor * 0.55 + hlCore.y * 0.12),
                        half3(0.0),
                        half3(1.0)
                    );
                    if (hlCore.w > 0.005) {
                        glassRgb = clamp(glassRgb * half(1.0 + hlCore.w * 0.28), half3(0.0), half3(1.0));
                    }
                } else {
                    float bevel = clamp(dot(normal, lightNormal), 0.0, 1.0);
                    float backBevel = clamp(dot(normal, -lightNormal), 0.0, 1.0);
                    glassRgb *= half(1.0 + 0.65 * edgeHighlight * edgeFactor * bevel);
                    glassRgb *= half(1.0 + 0.45 * edgeHighlight * edgeFactor * backBevel);
                }

                return half4(clamp(glassRgb, half3(0.0), half3(1.0)) * glyph.a, glyph.a);
            }
        """.trimIndent()
    }
}

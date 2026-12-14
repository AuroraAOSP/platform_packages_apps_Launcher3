// SPDX-License-Identifier: Apache-2.0
/*
 * ROM-native single-pass HyperLight & Kyant0 Region Glass for Launcher3 surfaces:
 *   - Cross-window surfaces (Home QSB, Recents Dock) use native HWUI BackgroundBlurDrawable +
 *     SkiaRenderEngine single-pass Region Glass (160B v2 contract aligned 1:1 with SystemUI QS,
 *     with Adreno-safe pow() guards and automatic pre-draw SurfaceControl binding retry).
 *   - Same-window surfaces (All Apps search bar) use View.setBackdropRenderEffect with dual-style
 *     Kyant0 / HyperLight AGSL shader.
 */
package com.android.launcher3.glass

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.Outline
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.InsetDrawable
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.SurfaceControl
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import com.android.internal.graphics.drawable.BackgroundBlurDrawable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.WeakHashMap
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import org.json.JSONObject

object PrismKyantGlass {
    private const val TAG = "PrismKyantGlass"
    private const val ACTION_THEME_CHANGED = "org.prismengine.action.THEME_CHANGED"
    private const val SECURE_GLASS_KEY = "prism_glass_json"
    private const val REGION_GLASS_MAGIC = 170184.0f
    private val PATHS = arrayOf(
        "/data/system/prism/active/glass.json",
        "/data/system/prism/active/system/glass.json",
    )
    private const val CHECK_INTERVAL_MS = 500L

    enum class Scope {
        LAUNCHER_SEARCH,
        RECENTS_DOCK,
    }

    data class Optics(
        val style: String = "hyperlight",
        val refraction: Float = 0.85f,
        val refractionHeightDp: Float = 22f,
        val depthEffect: Float = 0.45f,
        val blurRadiusDp: Float = 14f,
        val edgeHighlight: Float = 0.50f,
        val chromatic: Float = 0.08f,
        val saturation: Float = 1.35f,
        val lightAngleDeg: Float = 235f,
        val cornerRadiusDp: Float = 28f,
        val tint: Int? = null,
        val softGlow: Float = 0.25f,
        val brightness: Float = 1.05f,
        val reflection: Float = 0.35f,
        val directionalLight: Float = 0.55f,
        val innerTint: Int? = null,
        val burn: Float = 0.10f,
        val borderThicknessDp: Float = 0.85f,
        val dynamicBorder: Boolean = true,
        val blendStrength: Float = 0.35f,
    ) {
        val isHyperLight: Boolean
            get() = style.equals("hyperlight", ignoreCase = true)
    }

    private data class ParsedConfig(
        val enabled: Boolean,
        val base: Optics,
        val launcherSearch: Boolean,
        val recentsDock: Boolean,
        val searchOptics: Optics,
        val dockOptics: Optics,
    )

    private class Binding(
        val scope: Scope,
        val cornerRadiusPx: Float,
        val crossWindow: Boolean,
        val verticalInsetPx: Int,
        val fallbackApplier: (() -> Unit)?,
        val layoutListener: View.OnLayoutChangeListener,
        val attachListener: View.OnAttachStateChangeListener,
        val preDrawListener: ViewTreeObserver.OnPreDrawListener,
        var blurDrawable: BackgroundBlurDrawable? = null,
    ) {
        fun clearBlurDrawable(view: View) {
            blurDrawable?.let { bd ->
                bd.setBlurRadius(0)
                bd.setVisible(false, false)
                bd.alpha = 0
                if (view.background === bd || (view.background is InsetDrawable && (view.background as InsetDrawable).drawable === bd)) {
                    view.background = null
                }
            }
            blurDrawable = null
        }
    }

    @Volatile private var appContext: Context? = null
    @Volatile private var lastSecure: String? = null
    @Volatile private var lastCheckMs = 0L
    @Volatile private var lastModified = -1L
    @Volatile private var cached: ParsedConfig? = null
    @Volatile private var receiverRegistered = false
    @Volatile private var sfShaderToken: IBinder? = null
    private val windowStamps = WeakHashMap<SurfaceControl, Long>()
    private val bindings = WeakHashMap<View, Binding>()

    // 160B v2 Region Glass shader aligned 1:1 with SystemUI PRISM_REGION_GLASS_SHADER (Adreno-safe).
    private val REGION_SHADER = """
        uniform shader inLayer;
        uniform float4 regionRect;
        uniform float4 regionMeta;
        uniform float4 optics;
        uniform float4 lightSat;
        uniform float4 tintColor;
        uniform float4 hlCore;
        uniform float4 hlBorder;
        uniform float4 innerTint;
        uniform float4 misc;
        uniform float4 reserved;

        float sdRoundedRect(float2 coord, float2 halfSize, float radius) {
            float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
            float outside = length(max(cornerCoord, 0.0)) - radius;
            float inside = min(max(cornerCoord.x, cornerCoord.y), 0.0);
            return outside + inside;
        }

        float2 gradSdRoundedRect(float2 coord, float2 halfSize, float radius) {
            float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
            float2 sgn = float2(coord.x >= 0.0 ? 1.0 : -1.0, coord.y >= 0.0 ? 1.0 : -1.0);
            if (cornerCoord.x >= 0.0 || cornerCoord.y >= 0.0) {
                float2 clamped = max(cornerCoord, 0.0);
                float len = length(clamped);
                return sgn * (len > 0.0001 ? (clamped / len) : float2(0.0, 1.0));
            } else {
                float t = smoothstep(-2.5, 2.5, cornerCoord.x - cornerCoord.y);
                float2 g = float2(t, 1.0 - t);
                float len = length(g);
                return sgn * (len > 0.0001 ? (g / len) : float2(0.7071, 0.7071));
            }
        }

        float circleMap(float x) {
            float c = clamp(x, 0.0, 0.9995);
            return 1.0 - sqrt(1.0 - c * c);
        }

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
            float2 origin = regionRect.xy;
            float2 size = max(regionRect.zw, float2(2.0));
            float2 halfSize = max(size * 0.5, float2(1.0));
            float radius = min(regionMeta.x, min(halfSize.x, halfSize.y));
            float styleMode = regionMeta.w;

            float refractionAmount = optics.x;
            float refractionHeight = clamp(optics.y, 4.0, min(halfSize.x, halfSize.y) * 0.92);
            float depthEffect = clamp(optics.z, 0.0, 1.0);
            float chromatic = clamp(optics.w, 0.0, 1.0);

            float2 lightNormal = normalize(lightSat.xy);
            float saturation = lightSat.z;
            float brightness = lightSat.w;

            float2 localCoord = coord - origin;
            float2 centeredCoord = localCoord - halfSize;
            float sd = sdRoundedRect(centeredCoord, halfSize, radius);
            float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
            float2 sdGrad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius);
            float insideDist = max(-sd, 0.0);

            float2 sampleCoord = coord;
            float displacement = 0.0;
            float2 radial = length(centeredCoord) > 0.001
                ? (centeredCoord / length(centeredCoord)) : float2(0.0, -1.0);
            float2 rawGrad = sdGrad + depthEffect * radial;
            float2 refractionGrad = length(rawGrad) > 0.0001 ? normalize(rawGrad) : sdGrad;
            if (-sd < refractionHeight && abs(refractionAmount) >= 0.1) {
                displacement = circleMap(1.0 - insideDist / refractionHeight) * refractionAmount;
                sampleCoord = coord + displacement * refractionGrad;
            }

            half4 backdrop;
            if (chromatic > 0.002 && abs(displacement) > 0.25) {
                float dispersionIntensity = chromatic
                    * ((centeredCoord.x * centeredCoord.y) / max(halfSize.x * halfSize.y, 1.0));
                float2 disp = displacement * refractionGrad * dispersionIntensity;
                half4 red    = inLayer.eval(sampleCoord + disp);
                half4 orange = inLayer.eval(sampleCoord + disp * (2.0 / 3.0));
                half4 yellow = inLayer.eval(sampleCoord + disp * (1.0 / 3.0));
                half4 green  = inLayer.eval(sampleCoord);
                half4 cyan   = inLayer.eval(sampleCoord - disp * (1.0 / 3.0));
                half4 blue   = inLayer.eval(sampleCoord - disp * (2.0 / 3.0));
                half4 purple = inLayer.eval(sampleCoord - disp);
                backdrop = half4(0.0);
                backdrop.r = (red.r + orange.r + yellow.r) / half(3.5) + purple.r / half(7.0);
                backdrop.g = orange.g / half(7.0) + (yellow.g + green.g + cyan.g) / half(3.5);
                backdrop.b = (cyan.b + blue.b + purple.b) / half(3.0);
                backdrop.a = half(1.0);
            } else {
                backdrop = inLayer.eval(sampleCoord);
            }

            float3 color = float3(backdrop.rgb);
            color = mix(float3(dot(color, float3(0.213, 0.715, 0.072))), color, saturation);

            float darkMode = misc.x;
            float normalWidth = max(misc.y, 1.0);
            float bloomWidth = max(misc.z, 0.8);
            float blendStrength = clamp(misc.w, 0.0, 1.0);
            float dynamicBorder = hlBorder.z;
            float edgeHighlight = clamp(hlBorder.x, 0.0, 1.0);

            if (styleMode >= 0.5) {
                color = hyperLightPalette(color, darkMode, blendStrength);
                color = clamp(color * brightness, float3(0.0), float3(1.0));

                float2 normPos = centeredCoord / max(halfSize, float2(1.0));
                float radialGlow = clamp(1.0 - length(normPos * float2(0.85, 1.0)) * 0.72, 0.0, 1.0);
                color += float3(0.10 * hlCore.x * radialGlow);

                float sheen = clamp(dot(normPos, -lightNormal) * 0.5 + 0.5, 0.0, 1.0);
                color += float3(0.10 * hlCore.y * smoothstep(0.25, 1.0, sheen));

                color = mix(color, float3(tintColor.rgb), clamp(tintColor.a, 0.0, 1.0));
                float centerMask = clamp(1.0 - length(normPos), 0.0, 1.0);
                color = mix(color, float3(innerTint.rgb),
                            clamp(innerTint.a, 0.0, 1.0) * (0.35 + 0.65 * centerMask));

                float burn = clamp(hlCore.w, 0.0, 1.0);
                color = clamp(color + burn * 0.35 * smoothstep(0.38, 1.0, color),
                              float3(0.0), float3(1.0));

                float2 light2 = dynamicBorder >= 0.5
                    ? float2(lightNormal.x * 0.85 - lightNormal.y * 0.53,
                             lightNormal.x * 0.53 + lightNormal.y * 0.85)
                    : float2(0.47, 0.88);
                float rim = 1.0 - smoothstep(0.0, normalWidth * 1.35, insideDist);
                float bloom = 1.0 - smoothstep(0.0, max(bloomWidth * 4.0, normalWidth * 1.8), insideDist);
                float d1 = max(dot(sdGrad, lightNormal), 0.0);
                float d2 = max(dot(sdGrad, light2), 0.0);
                float lobe1 = (d1 > 0.0001 ? pow(d1, 1.2) : 0.0) * 0.60;
                float lobe2 = (d2 > 0.0001 ? pow(d2, 1.6) : 0.0) * 0.35;
                float rimIntensity = clamp(hlCore.z, 0.0, 1.0)
                    * (rim * (lobe1 + lobe2) + bloom * 0.05);
                color += float3(rimIntensity);
                color += float3(reserved.x * 0.02 * rim);
            } else {
                color = mix(color, float3(tintColor.rgb), clamp(tintColor.a, 0.0, 1.0));
                float rim = 1.0 - smoothstep(0.0, max(normalWidth * 1.9, 2.0), insideDist);
                float lobe = abs(dot(sdGrad, lightNormal));
                color += float3(edgeHighlight * lobe * rim * 0.72);
            }

            color = clamp(color, float3(0.0), float3(1.0));
            return half4(half3(color), half(1.0));
        }
    """.trimIndent()

    private val VIEW_BACKDROP_SHADER = """
        uniform shader content;
        uniform float4 geometry;
        uniform float4 optics;
        uniform float4 lightSat;
        uniform float4 tintColor;
        uniform float4 hlCore;
        uniform float4 hlBorder;

        float sdRoundedRect(float2 coord, float2 halfSize, float radius) {
            float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
            float outside = length(max(cornerCoord, 0.0)) - radius;
            float inside = min(max(cornerCoord.x, cornerCoord.y), 0.0);
            return outside + inside;
        }

        float2 gradSdRoundedRect(float2 coord, float2 halfSize, float radius) {
            float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
            float2 sgn = float2(coord.x >= 0.0 ? 1.0 : -1.0, coord.y >= 0.0 ? 1.0 : -1.0);
            if (cornerCoord.x >= 0.0 || cornerCoord.y >= 0.0) {
                float2 clamped = max(cornerCoord, 0.0);
                float len = length(clamped);
                return sgn * (len > 0.0001 ? (clamped / len) : float2(0.0, 1.0));
            } else {
                float t = smoothstep(-2.5, 2.5, cornerCoord.x - cornerCoord.y);
                float2 g = float2(t, 1.0 - t);
                float len = length(g);
                return sgn * (len > 0.0001 ? (g / len) : float2(0.7071, 0.7071));
            }
        }

        float circleMap(float x) {
            float c = clamp(x, 0.0, 0.9995);
            return 1.0 - sqrt(1.0 - c * c);
        }

        half4 main(float2 coord) {
            float2 size = geometry.xy;
            float2 halfSize = max(size * 0.5, float2(1.0));
            float radius = min(geometry.z, min(halfSize.x, halfSize.y));
            float refractionHeight = max(geometry.w, 4.0);
            float refractionAmount = optics.x;
            float depthEffect = optics.y;
            float styleMode = optics.z;
            float chromatic = optics.w;
            float2 lightNormal = normalize(lightSat.xy);
            float saturation = lightSat.z;
            float brightness = lightSat.w;

            float2 centeredCoord = coord - halfSize;
            float sd = sdRoundedRect(centeredCoord, halfSize, radius);
            float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
            float2 sdGrad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius);

            half4 color;
            if (-sd >= refractionHeight || abs(refractionAmount) < 0.1) {
                color = content.eval(coord);
            } else {
                float clampedSd = min(sd, 0.0);
                float d = circleMap(1.0 - -clampedSd / refractionHeight) * refractionAmount;
                float centerLen = length(centeredCoord);
                float2 radial = centerLen > 0.001 ? (centeredCoord / centerLen) : float2(0.0, -1.0);
                float2 rawGrad = sdGrad + depthEffect * radial;
                float rawLen = length(rawGrad);
                float2 grad = rawLen > 0.0001 ? (rawGrad / rawLen) : sdGrad;
                float2 refractedCoord = clamp(coord + d * grad, float2(0.0), size - 1.0);
                color = content.eval(refractedCoord);
            }

            half lum = dot(color.rgb, half3(0.213, 0.715, 0.072));
            color.rgb = clamp(mix(half3(lum), color.rgb, half(saturation)), half3(0.0), half3(1.0));
            float insideDist = max(-sd, 0.0);
            if (styleMode >= 0.5) {
                color.rgb = clamp(color.rgb * half(brightness), half3(0.0), half3(1.0));
                float2 normPos = centeredCoord / max(halfSize, float2(1.0));
                float radialGlow = clamp(1.0 - length(normPos * float2(0.85, 1.0)) * 0.72, 0.0, 1.0);
                color.rgb = clamp(color.rgb + half3(hlCore.x * 0.16 * radialGlow), half3(0.0), half3(1.0));
                color.rgb = mix(color.rgb, tintColor.rgb, half(max(tintColor.a, 0.12)));
                float rimMask = 1.0 - smoothstep(0.0, max(hlBorder.y, 1.0) * 1.6, insideDist);
                float dirFactor = hlBorder.z >= 0.5 ? (0.28 + 0.72 * abs(dot(sdGrad, lightNormal))) : 0.65;
                color.rgb = clamp(color.rgb + half3(dirFactor * hlCore.z * rimMask * 0.75), half3(0.0), half3(1.0));
            } else {
                color.rgb = mix(color.rgb, tintColor.rgb, half(max(tintColor.a, 0.10)));
                float rimMask = 1.0 - smoothstep(0.0, 2.0, insideDist);
                float hIntensity = abs(dot(sdGrad, lightNormal)) * hlBorder.x * rimMask;
                color.rgb = clamp(color.rgb + half3(hIntensity), half3(0.0), half3(1.0));
            }

            float maskA = 1.0 - smoothstep(-1.0, 0.5, sd);
            float outA = clamp(max(color.a, 0.24) * maskA, 0.0, 1.0);
            return half4(color.rgb * half(outA), half(outA));
        }
    """.trimIndent()

    @JvmStatic
    fun ensureInitialized(context: Context) {
        val app = context.applicationContext ?: context
        if (appContext == null) {
            appContext = app
            // Reset any pre-init fallback cache so Settings.Secure is read immediately.
            lastCheckMs = 0L
            lastModified = -1L
            lastSecure = null
        }
        ensureReceiver(app)
    }

    @JvmStatic
    fun isEnabled(scope: Scope): Boolean = opticsFor(scope) != null

    @JvmStatic
    fun opticsFor(scope: Scope): Optics? {
        val cfg = loadConfig() ?: return null
        if (!cfg.enabled) return null
        return when (scope) {
            Scope.LAUNCHER_SEARCH -> if (cfg.launcherSearch) cfg.searchOptics else null
            Scope.RECENTS_DOCK -> if (cfg.recentsDock) cfg.dockOptics else null
        }
    }

    @JvmStatic
    @JvmOverloads
    fun apply(
        view: View,
        scope: Scope,
        cornerRadiusPx: Float = -1f,
        onDisabledFallback: Runnable? = null,
        crossWindow: Boolean = true,
        verticalInsetPx: Int = 0,
    ): Boolean {
        val app = view.context.applicationContext
        if (appContext == null) appContext = app
        ensureReceiver(app)
        detach(view)
        val optics = opticsFor(scope)
        if (optics == null) {
            onDisabledFallback?.run()
            return false
        }
        lateinit var binding: Binding
        val layoutListener = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            applyEffectNow(v, binding)
        }
        val preDrawListener = ViewTreeObserver.OnPreDrawListener {
            if (binding.crossWindow && view.isAttachedToWindow) {
                val opt = opticsFor(binding.scope)
                if (opt != null) {
                    if (binding.blurDrawable == null) {
                        applyWindowRegionGlass(view, binding, opt)
                    } else {
                        syncWindowRegionShader(view, opt)
                    }
                }
            }
            true
        }
        val attachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                runCatching { v.viewTreeObserver.addOnPreDrawListener(preDrawListener) }
                applyEffectNow(v, binding)
            }

            override fun onViewDetachedFromWindow(v: View) {
                runCatching {
                    if (v.viewTreeObserver.isAlive) v.viewTreeObserver.removeOnPreDrawListener(preDrawListener)
                }
                binding.clearBlurDrawable(v)
                v.setBackdropRenderEffect(null)
            }
        }
        binding = Binding(
            scope = scope,
            cornerRadiusPx = cornerRadiusPx,
            crossWindow = crossWindow,
            verticalInsetPx = verticalInsetPx,
            fallbackApplier = onDisabledFallback?.let { r -> { r.run() } },
            layoutListener = layoutListener,
            attachListener = attachListener,
            preDrawListener = preDrawListener,
        )
        bindings[view] = binding
        view.addOnLayoutChangeListener(layoutListener)
        view.addOnAttachStateChangeListener(attachListener)
        if (view.isAttachedToWindow) {
            runCatching { view.viewTreeObserver.addOnPreDrawListener(preDrawListener) }
        }
        return applyEffectNow(view, binding)
    }

    @JvmStatic
    fun detach(view: View) {
        bindings.remove(view)?.let { old ->
            view.removeOnLayoutChangeListener(old.layoutListener)
            view.removeOnAttachStateChangeListener(old.attachListener)
            runCatching {
                if (view.viewTreeObserver.isAlive) {
                    view.viewTreeObserver.removeOnPreDrawListener(old.preDrawListener)
                }
            }
            old.clearBlurDrawable(view)
        }
        view.setBackdropRenderEffect(null)
    }

    private fun applyEffectNow(view: View, binding: Binding): Boolean {
        val optics = opticsFor(binding.scope)
        if (optics == null) {
            binding.clearBlurDrawable(view)
            view.setBackdropRenderEffect(null)
            binding.fallbackApplier?.invoke()
            return false
        }
        if (binding.crossWindow) {
            view.setBackdropRenderEffect(null)
            return applyWindowRegionGlass(view, binding, optics)
        }
        binding.clearBlurDrawable(view)
        return applyViewBackdropGlass(view, binding, optics)
    }

    private fun syncWindowRegionShader(view: View, optics: Optics) {
        if (!view.isAttachedToWindow) return
        val windowSc = view.viewRootImpl?.surfaceControl ?: return
        if (!windowSc.isValid) return
        val density = view.resources.displayMetrics.density
        val darkMode = (view.context.resources.configuration.uiMode
            and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val stamp = 31L * optics.hashCode() + (density * 100f).roundToInt() +
            (if (darkMode) 7L else 0L)
        synchronized(windowStamps) {
            if (windowStamps[windowSc] == stamp) return
        }
        val token = sfShaderToken ?: synchronized(this) {
            sfShaderToken ?: runCatching {
                SurfaceControl.registerShader("PrismLauncherRegionGlass", REGION_SHADER)
            }.onFailure {
                Log.e(TAG, "Failed to register PrismLauncherRegionGlass", it)
            }.getOrNull()?.also { sfShaderToken = it }
        } ?: return

        val isHl = optics.isHyperLight
        val refractionHeightPx = (optics.refractionHeightDp * density).coerceIn(6f * density, 64f * density)
        val refractionAmountPx = -(48f * density * optics.refraction).coerceIn(0f, 64f * density)
        val angleRad = Math.toRadians(optics.lightAngleDeg.toDouble())
        val baseTint = optics.tint
        val tintAlpha = if (baseTint == null) {
            if (isHl) 0f else 0.05f
        } else {
            (Color.alpha(baseTint) / 255f).coerceIn(0f, 0.45f)
        }
        val tintR = if (baseTint == null) 1f else Color.red(baseTint) / 255f
        val tintG = if (baseTint == null) 1f else Color.green(baseTint) / 255f
        val tintB = if (baseTint == null) 1f else Color.blue(baseTint) / 255f
        val inner = if (isHl) optics.innerTint else null
        val innerAlpha = if (inner == null) 0f else (Color.alpha(inner) / 255f).coerceIn(0f, 1f)
        val innerR = if (inner == null) 1f else Color.red(inner) / 255f
        val innerG = if (inner == null) 1f else Color.green(inner) / 255f
        val innerB = if (inner == null) 1f else Color.blue(inner) / 255f
        val borderWidthPx = (if (isHl) optics.borderThicknessDp else 0.75f) * density

        val uniforms = ByteBuffer.allocate(160).order(ByteOrder.nativeOrder())
            .putFloat(REGION_GLASS_MAGIC)
            .putFloat(0f)
            .putFloat(0f)
            .putFloat(0f)
            .putFloat(0f)
            .putFloat(1f)
            .putFloat(0f)
            .putFloat(if (isHl) 1f else 0f)
            .putFloat(refractionAmountPx)
            .putFloat(refractionHeightPx)
            .putFloat(optics.depthEffect.coerceIn(0f, 1f))
            .putFloat(optics.chromatic.coerceIn(0f, 0.5f))
            .putFloat(cos(angleRad).toFloat())
            .putFloat(sin(angleRad).toFloat())
            .putFloat(optics.saturation.coerceIn(0.5f, 2f))
            .putFloat(optics.brightness.coerceIn(0.6f, 1.6f))
            .putFloat(tintR)
            .putFloat(tintG)
            .putFloat(tintB)
            .putFloat(tintAlpha)
            .putFloat(optics.softGlow.coerceIn(0f, 1f))
            .putFloat(optics.reflection.coerceIn(0f, 1f))
            .putFloat(optics.directionalLight.coerceIn(0f, 1f))
            .putFloat(optics.burn.coerceIn(0f, 1f))
            .putFloat(optics.edgeHighlight.coerceIn(0f, 1f))
            .putFloat(borderWidthPx)
            .putFloat(if (optics.dynamicBorder) 1f else 0f)
            .putFloat(innerAlpha)
            .putFloat(innerR)
            .putFloat(innerG)
            .putFloat(innerB)
            .putFloat(innerAlpha)
            .putFloat(if (darkMode) 1f else 0f)
            .putFloat(borderWidthPx)
            .putFloat(0.8f * density)
            .putFloat(if (isHl) optics.blendStrength.coerceIn(0f, 1f) else 0f)
            .putFloat(0f)
            .putFloat(0f)
            .putFloat(0f)
            .putFloat(0f)
            .array()

        runCatching {
            SurfaceControl.Transaction().use { tx ->
                tx.setPostProcess(windowSc, token, uniforms, SurfaceControl.Transaction.SAMPLE_BEHIND)
                    .apply()
            }
            synchronized(windowStamps) { windowStamps[windowSc] = stamp }
        }.onFailure {
            Log.w(TAG, "Failed to bind Launcher Region Glass on window SurfaceControl", it)
        }
    }

    private fun applyWindowRegionGlass(view: View, binding: Binding, optics: Optics): Boolean {
        if (!view.isAttachedToWindow) return true
        syncWindowRegionShader(view, optics)
        val density = view.resources.displayMetrics.density
        val h = (view.height - binding.verticalInsetPx * 2).coerceAtLeast(1)
        val w = view.width.coerceAtLeast(1)
        val radius = if (binding.cornerRadiusPx > 0f) {
            min(binding.cornerRadiusPx, min(w, h) * 0.5f)
        } else {
            min(optics.cornerRadiusDp * density, min(w, h) * 0.5f)
        }
        val blurPx = (optics.blurRadiusDp * density).roundToInt().coerceIn(1, 64)
        val bd = binding.blurDrawable ?: runCatching {
            view.viewRootImpl?.createBackgroundBlurDrawable()
        }.getOrNull()?.also { binding.blurDrawable = it } ?: return false

        val wasHidden = !bd.isVisible || bd.alpha == 0
        bd.setColor(Color.TRANSPARENT)
        bd.setVisible(true, false)
        bd.alpha = 255
        bd.setBlurRadius(blurPx)
        bd.setCornerRadius(radius)
        val targetBg = if (binding.verticalInsetPx > 0) {
            InsetDrawable(bd, 0, binding.verticalInsetPx, 0, binding.verticalInsetPx)
        } else {
            bd
        }
        if (view.background !== targetBg) {
            view.background = targetBg
        }
        if (wasHidden) {
            view.postInvalidateOnAnimation()
        }
        return true
    }

    private fun applyViewBackdropGlass(view: View, binding: Binding, optics: Optics): Boolean {
        val w = view.width.toFloat()
        val h = view.height.toFloat()
        if (w <= 2f || h <= 2f) return true
        val density = view.resources.displayMetrics.density
        val insetY = binding.verticalInsetPx.coerceIn(0, (view.height / 4).coerceAtLeast(0))
        val pillH = (h - insetY * 2f).coerceAtLeast(2f)
        val radius = if (binding.cornerRadiusPx > 0f) {
            min(binding.cornerRadiusPx, min(w, pillH) * 0.5f)
        } else {
            min(optics.cornerRadiusDp * density, min(w, pillH) * 0.5f)
        }
        view.clipToOutline = true
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                outline.setRoundRect(0, insetY, v.width, v.height - insetY, radius)
            }
        }
        return runCatching {
            val isHl = optics.isHyperLight
            val shader = RuntimeShader(VIEW_BACKDROP_SHADER)
            val refractionHeight = (optics.refractionHeightDp * density).coerceIn(6f * density, min(w, pillH) * 0.45f)
            val refractionAmount = -(36f * density * optics.refraction).coerceIn(0f, 52f * density)
            val angleRad = Math.toRadians(optics.lightAngleDeg.toDouble())
            val activeTint = if (isHl) (optics.innerTint ?: optics.tint) else optics.tint
            val tintAlpha = if (activeTint == null) 0.10f else (Color.alpha(activeTint) / 255f).coerceIn(0f, 0.45f)
            val tintR = if (activeTint == null) 1f else Color.red(activeTint) / 255f
            val tintG = if (activeTint == null) 1f else Color.green(activeTint) / 255f
            val tintB = if (activeTint == null) 1f else Color.blue(activeTint) / 255f

            shader.setFloatUniform("geometry", w, h, radius, refractionHeight)
            shader.setFloatUniform("optics", refractionAmount, optics.depthEffect, if (isHl) 1f else 0f, optics.chromatic)
            shader.setFloatUniform("lightSat", cos(angleRad).toFloat(), sin(angleRad).toFloat(), optics.saturation, optics.brightness)
            shader.setFloatUniform("tintColor", tintR, tintG, tintB, tintAlpha)
            shader.setFloatUniform("hlCore", optics.softGlow, optics.reflection, optics.directionalLight, optics.burn)
            shader.setFloatUniform("hlBorder", optics.edgeHighlight, optics.borderThicknessDp * density, if (optics.dynamicBorder) 1f else 0f, tintAlpha)

            var effect = RenderEffect.createRuntimeShaderEffect(shader, "content")
            val blurPx = (optics.blurRadiusDp * density).coerceIn(0f, 36f)
            if (blurPx > 0.5f) {
                effect = RenderEffect.createChainEffect(
                    effect,
                    RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP),
                )
            }
            view.setBackdropRenderEffect(effect)
            true
        }.getOrElse {
            view.setBackdropRenderEffect(null)
            false
        }
    }

    private fun ensureReceiver(appContext: Context) {
        if (receiverRegistered) return
        synchronized(this) {
            if (receiverRegistered) return
            receiverRegistered = true
            runCatching {
                appContext.registerReceiver(
                    object : BroadcastReceiver() {
                        override fun onReceive(context: Context?, intent: Intent?) {
                            reloadAll()
                        }
                    },
                    IntentFilter(ACTION_THEME_CHANGED),
                    Context.RECEIVER_EXPORTED,
                )
            }
            runCatching {
                appContext.contentResolver.registerContentObserver(
                    Settings.Secure.getUriFor(SECURE_GLASS_KEY),
                    false,
                    object : ContentObserver(Handler(Looper.getMainLooper())) {
                        override fun onChange(selfChange: Boolean) {
                            reloadAll()
                        }
                    },
                )
            }
        }
    }

    @JvmStatic
    fun reloadAll() {
        lastCheckMs = 0L
        lastModified = -1L
        lastSecure = null
        PrismLauncherClockGlass.invalidateConfig()
        val entries = synchronized(bindings) { bindings.entries.map { it.key to it.value } }
        entries.forEach { (view, binding) ->
            view.post { applyEffectNow(view, binding) }
        }
    }

    private fun parseConfig(json: JSONObject): ParsedConfig {
        val base = parseOptics(json, Optics())
        return ParsedConfig(
            enabled = json.optBoolean("enabled", true),
            base = base,
            launcherSearch = json.optBoolean("launcherSearch", true),
            recentsDock = json.optBoolean("recentsDock", true),
            searchOptics = parseOptics(json.optJSONObject("launcherSearchOverride"), base),
            dockOptics = parseOptics(json.optJSONObject("recentsDockOverride"), base),
        )
    }

    private fun loadConfig(): ParsedConfig? {
        val now = SystemClock.uptimeMillis()
        if (now - lastCheckMs < CHECK_INTERVAL_MS && (lastModified != -1L || lastSecure != null)) return cached
        lastCheckMs = now
        val secure = runCatching {
            appContext?.contentResolver?.let { Settings.Secure.getString(it, SECURE_GLASS_KEY) }
        }.getOrNull()
        if (!secure.isNullOrEmpty()) {
            if (secure != lastSecure) {
                cached = runCatching { parseConfig(JSONObject(secure)) }.onFailure {
                    Log.w(TAG, "Invalid secure glass config in Launcher3", it)
                }.getOrNull()
                lastSecure = secure
                lastModified = -1L
            }
            return cached
        }
        lastSecure = null
        val file = PATHS.map(::File).firstOrNull { it.isFile }
        if (file == null) {
            val base = Optics()
            cached = ParsedConfig(true, base, true, true, base, base)
            lastModified = 0L
            return cached
        }
        val mtime = file.lastModified()
        if (mtime == lastModified) return cached
        cached = runCatching {
            parseConfig(JSONObject(file.readText()))
        }.onFailure {
            Log.w(TAG, "Invalid glass.json in Launcher3", it)
        }.getOrNull()
        lastModified = mtime
        return cached
    }

    private fun parseOptics(obj: JSONObject?, base: Optics): Optics {
        if (obj == null) return base
        return Optics(
            style = if (obj.has("style") && !obj.isNull("style")) obj.optString("style", base.style).trim().ifEmpty { base.style } else base.style,
            refraction = if (obj.has("refraction") && !obj.isNull("refraction")) obj.optDouble("refraction").toFloat().coerceIn(0f, 1f) else base.refraction,
            refractionHeightDp = if (obj.has("refractionHeightDp") && !obj.isNull("refractionHeightDp")) obj.optDouble("refractionHeightDp").toFloat().coerceIn(4f, 64f) else base.refractionHeightDp,
            depthEffect = if (obj.has("depthEffect") && !obj.isNull("depthEffect")) obj.optDouble("depthEffect").toFloat().coerceIn(0f, 1f) else base.depthEffect,
            blurRadiusDp = if (obj.has("blurRadiusDp") && !obj.isNull("blurRadiusDp")) obj.optDouble("blurRadiusDp").toFloat().coerceIn(0f, 48f) else base.blurRadiusDp,
            edgeHighlight = if (obj.has("edgeHighlight") && !obj.isNull("edgeHighlight")) obj.optDouble("edgeHighlight").toFloat().coerceIn(0f, 1f) else base.edgeHighlight,
            chromatic = if (obj.has("chromatic") && !obj.isNull("chromatic")) obj.optDouble("chromatic").toFloat().coerceIn(0f, 0.5f) else base.chromatic,
            saturation = if (obj.has("saturation") && !obj.isNull("saturation")) obj.optDouble("saturation").toFloat().coerceIn(0.5f, 2f) else base.saturation,
            lightAngleDeg = if (obj.has("lightAngleDeg") && !obj.isNull("lightAngleDeg")) obj.optDouble("lightAngleDeg").toFloat().coerceIn(0f, 360f) else base.lightAngleDeg,
            cornerRadiusDp = if (obj.has("cornerRadiusDp") && !obj.isNull("cornerRadiusDp")) obj.optDouble("cornerRadiusDp").toFloat().coerceIn(0f, 48f) else base.cornerRadiusDp,
            tint = parseColor(obj, "tint") ?: base.tint,
            softGlow = if (obj.has("softGlow") && !obj.isNull("softGlow")) obj.optDouble("softGlow").toFloat().coerceIn(0f, 1f) else base.softGlow,
            brightness = if (obj.has("brightness") && !obj.isNull("brightness")) obj.optDouble("brightness").toFloat().coerceIn(0.6f, 1.6f) else base.brightness,
            reflection = if (obj.has("reflection") && !obj.isNull("reflection")) obj.optDouble("reflection").toFloat().coerceIn(0f, 1f) else base.reflection,
            directionalLight = if (obj.has("directionalLight") && !obj.isNull("directionalLight")) obj.optDouble("directionalLight").toFloat().coerceIn(0f, 1f) else base.directionalLight,
            innerTint = parseColor(obj, "innerTint") ?: base.innerTint,
            burn = if (obj.has("burn") && !obj.isNull("burn")) obj.optDouble("burn").toFloat().coerceIn(0f, 1f) else base.burn,
            borderThicknessDp = if (obj.has("borderThicknessDp") && !obj.isNull("borderThicknessDp")) obj.optDouble("borderThicknessDp").toFloat().coerceIn(0.25f, 2.5f) else base.borderThicknessDp,
            dynamicBorder = if (obj.has("dynamicBorder") && !obj.isNull("dynamicBorder")) obj.optBoolean("dynamicBorder") else base.dynamicBorder,
            blendStrength = if (obj.has("blendStrength") && !obj.isNull("blendStrength")) obj.optDouble("blendStrength").toFloat().coerceIn(0f, 1f) else base.blendStrength,
        )
    }

    private fun parseColor(obj: JSONObject, key: String): Int? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val raw = obj.optString(key, "").trim()
        if (raw.isEmpty()) return null
        return runCatching { Color.parseColor(raw) }.getOrNull()
    }
}

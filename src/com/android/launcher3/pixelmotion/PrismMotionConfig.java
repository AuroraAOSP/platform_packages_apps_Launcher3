/*
 * SPDX-FileCopyrightText: 2026 AuroraOS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.pixelmotion;

import android.content.Context;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.animation.Interpolator;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;

/**
 * Lightweight, zero-dependency Launcher3 reader for Prism Engine's `system.motion.v1` channel
 * (`/data/system/prism/active/motion.json`) layered with live user customization from
 * {@code Settings.Secure.aurora_prism_motion_json}.
 *
 * Priority:
 * 1. `safe_mode.flag` (bypasses external pack & user override immediately when armed).
 * 2. Live user customization in `Settings.Secure.aurora_prism_motion_json` (deep-merged over pack).
 * 3. Active Prism theme pack `/data/system/prism/active/motion.json` (or `system/motion.json`).
 * 4. Built-in PixelMotionSuite v2.6 defaults.
 */
public final class PrismMotionConfig {
    private static final String TAG = "PrismMotionConfig";
    public static final String SECURE_MOTION_JSON = "aurora_prism_motion_json";

    private static final String ROOT = "/data/system/prism";
    private static final String ACTIVE = ROOT + "/active";
    private static final File SAFE_MODE_FLAG = new File(ROOT, "safe_mode.flag");
    private static final File GENERATION_FILE = new File(ROOT, "generation.txt");
    private static final File MOTION_FILE_PRIMARY = new File(ACTIVE, "motion.json");
    private static final File MOTION_FILE_ALT = new File(ACTIVE, "system/motion.json");
    private static final long POLL_MS = 500L;

    private static volatile Snapshot sCached = Snapshot.DEFAULT;
    private static volatile long sGeneration = Long.MIN_VALUE;
    private static volatile String sLastOverrideRaw = "";
    private static volatile long sLastCheckMs = 0L;

    private PrismMotionConfig() {}

    @NonNull
    public static Snapshot current() {
        return current(null);
    }

    @NonNull
    public static Snapshot current(@Nullable Context context) {
        maybeRefresh(context);
        return sCached;
    }

    public static void invalidate() {
        sLastCheckMs = 0L;
        sGeneration = Long.MIN_VALUE;
        sLastOverrideRaw = null;
    }

    private static void maybeRefresh(@Nullable Context context) {
        long now = SystemClock.uptimeMillis();
        if (sLastCheckMs != 0L && now - sLastCheckMs < POLL_MS) {
            return;
        }
        synchronized (PrismMotionConfig.class) {
            now = SystemClock.uptimeMillis();
            if (sLastCheckMs != 0L && now - sLastCheckMs < POLL_MS) {
                return;
            }
            sLastCheckMs = now;
            if (SAFE_MODE_FLAG.exists()) {
                sGeneration = Long.MIN_VALUE;
                sLastOverrideRaw = "";
                sCached = Snapshot.DEFAULT;
                return;
            }
            long gen = readGeneration();
            String overrideRaw = readSecureOverride(context);
            if (gen == sGeneration && TextUtils.equals(overrideRaw, sLastOverrideRaw)) {
                return;
            }
            sGeneration = gen;
            sLastOverrideRaw = overrideRaw;

            JSONObject merged = null;
            boolean fromPack = false;
            if (gen != Long.MIN_VALUE) {
                File src = MOTION_FILE_PRIMARY.isFile() ? MOTION_FILE_PRIMARY
                        : (MOTION_FILE_ALT.isFile() ? MOTION_FILE_ALT : null);
                if (src != null) {
                    try {
                        merged = new JSONObject(readText(src));
                        fromPack = true;
                    } catch (Throwable error) {
                        Log.w(TAG, "Invalid motion.json; ignoring pack motion", error);
                    }
                }
            }
            if (!TextUtils.isEmpty(overrideRaw)) {
                try {
                    JSONObject userObj = new JSONObject(overrideRaw);
                    merged = merged == null ? userObj : deepMerge(merged, userObj);
                    fromPack = true;
                } catch (Throwable error) {
                    Log.w(TAG, "Invalid aurora_prism_motion_json override", error);
                }
            }
            if (merged == null) {
                sCached = Snapshot.DEFAULT;
                return;
            }
            try {
                sCached = Snapshot.parse(merged, fromPack);
                Log.i(TAG, "Loaded system.motion.v1 gen=" + gen
                        + " override=" + (!TextUtils.isEmpty(overrideRaw))
                        + " preset=" + sCached.preset);
            } catch (Throwable error) {
                Log.w(TAG, "Failed to parse merged motion config; falling back to defaults", error);
                sCached = Snapshot.DEFAULT;
            }
        }
    }

    private static String readSecureOverride(@Nullable Context context) {
        if (context == null) return sLastOverrideRaw != null ? sLastOverrideRaw : "";
        try {
            String raw = Settings.Secure.getString(
                    context.getApplicationContext().getContentResolver(), SECURE_MOTION_JSON);
            return raw == null ? "" : raw.trim();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static JSONObject deepMerge(JSONObject base, JSONObject overlay) {
        JSONObject out = new JSONObject();
        try {
            Iterator<String> baseKeys = base.keys();
            while (baseKeys.hasNext()) {
                String k = baseKeys.next();
                out.put(k, base.get(k));
            }
            Iterator<String> overKeys = overlay.keys();
            while (overKeys.hasNext()) {
                String k = overKeys.next();
                Object val = overlay.get(k);
                Object existing = out.opt(k);
                if (val instanceof JSONObject && existing instanceof JSONObject) {
                    out.put(k, deepMerge((JSONObject) existing, (JSONObject) val));
                } else {
                    out.put(k, val);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static long readGeneration() {
        if (!GENERATION_FILE.isFile()) return Long.MIN_VALUE;
        try {
            return Long.parseLong(readText(GENERATION_FILE).trim());
        } catch (Throwable ignored) {
            return Long.MIN_VALUE;
        }
    }

    private static String readText(File file) throws Exception {
        long len = file.length();
        if (len <= 0 || len > 128 * 1024) {
            throw new IllegalArgumentException("Unexpected file size: " + len);
        }
        byte[] buf = new byte[(int) len];
        try (FileInputStream in = new FileInputStream(file)) {
            int offset = 0;
            while (offset < buf.length) {
                int read = in.read(buf, offset, buf.length - offset);
                if (read < 0) break;
                offset += read;
            }
            return new String(buf, 0, offset, StandardCharsets.UTF_8);
        }
    }

    static float clamp(double value, float min, float max, float fallback) {
        if (!Double.isFinite(value)) return fallback;
        float f = (float) value;
        return Math.max(min, Math.min(max, f));
    }

    static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    public static final class ZoneTiming {
        public final int dxMs;
        public final int dyMs;
        public final int iconFadeDelayMs;
        public final int iconFadeMs;

        public ZoneTiming(int dxMs, int dyMs, int iconFadeDelayMs, int iconFadeMs) {
            this.dxMs = clampInt(dxMs, 50, 1200);
            this.dyMs = clampInt(dyMs, 50, 1200);
            this.iconFadeDelayMs = clampInt(iconFadeDelayMs, 0, 300);
            this.iconFadeMs = clampInt(iconFadeMs, 16, 400);
        }

        static ZoneTiming parse(@Nullable JSONObject o, ZoneTiming def) {
            if (o == null) return def;
            return new ZoneTiming(
                    o.optInt("dxMs", def.dxMs),
                    o.optInt("dyMs", def.dyMs),
                    o.optInt("iconFadeDelayMs", def.iconFadeDelayMs),
                    o.optInt("iconFadeMs", def.iconFadeMs));
        }
    }

    public static final class Opening {
        public static final Opening DEFAULT = new Opening(
                true, 450, 1.27f,
                new ZoneTiming(250, 450, 25, 50),
                new ZoneTiming(360, 200, 25, 40),
                450, 375, 16,
                MotionCurve.a11Aggressive(),
                MotionCurve.a10ExaggeratedBase(),
                MotionCurve.a10ExaggeratedBase());

        public final boolean enabled;
        public final int a10TotalMs;
        public final float fallbackDurationScale;
        public final ZoneTiming lowerOrNearCenter;
        public final ZoneTiming upper;
        public final int scaleMs;
        public final int cropRadiusMs;
        public final int startAdvanceMs;
        public final Interpolator positionCurve;
        public final Interpolator scaleCurve;
        public final Interpolator cropCurve;

        Opening(boolean enabled, int a10TotalMs, float fallbackDurationScale,
                ZoneTiming lowerOrNearCenter, ZoneTiming upper,
                int scaleMs, int cropRadiusMs, int startAdvanceMs,
                Interpolator positionCurve, Interpolator scaleCurve, Interpolator cropCurve) {
            this.enabled = enabled;
            this.a10TotalMs = clampInt(a10TotalMs, 80, 1200);
            this.fallbackDurationScale = clamp(fallbackDurationScale, 0.4f, 2.5f, 1.27f);
            this.lowerOrNearCenter = lowerOrNearCenter;
            this.upper = upper;
            this.scaleMs = clampInt(scaleMs, 80, 1200);
            this.cropRadiusMs = clampInt(cropRadiusMs, 80, 1200);
            this.startAdvanceMs = clampInt(startAdvanceMs, 0, 64);
            this.positionCurve = positionCurve;
            this.scaleCurve = scaleCurve;
            this.cropCurve = cropCurve;
        }

        static Opening parse(@Nullable JSONObject o) {
            if (o == null) return DEFAULT;
            return new Opening(
                    o.optBoolean("enabled", DEFAULT.enabled),
                    o.optInt("a10TotalMs", DEFAULT.a10TotalMs),
                    clamp(o.optDouble("fallbackDurationScale", DEFAULT.fallbackDurationScale), 0.4f, 2.5f, 1.27f),
                    ZoneTiming.parse(o.optJSONObject("lowerOrNearCenter"), DEFAULT.lowerOrNearCenter),
                    ZoneTiming.parse(o.optJSONObject("upper"), DEFAULT.upper),
                    o.optInt("scaleMs", DEFAULT.scaleMs),
                    o.optInt("cropRadiusMs", DEFAULT.cropRadiusMs),
                    o.optInt("startAdvanceMs", DEFAULT.startAdvanceMs),
                    compileCurve(o.optJSONObject("positionCurve"), DEFAULT.positionCurve),
                    compileCurve(o.optJSONObject("scaleCurve"), DEFAULT.scaleCurve),
                    compileCurve(o.optJSONObject("cropCurve"), DEFAULT.cropCurve));
        }
    }

    public static final class IconLayerSpring {
        public static final IconLayerSpring DEFAULT = new IconLayerSpring(true, 200f, 0.75f, 200f, 0.55f);

        public final boolean enabled;
        public final float openingStiffness;
        public final float openingDamping;
        public final float landingStiffness;
        public final float landingDamping;

        IconLayerSpring(boolean enabled, float openingStiffness, float openingDamping,
                float landingStiffness, float landingDamping) {
            this.enabled = enabled;
            this.openingStiffness = clamp(openingStiffness, 50f, 2000f, 200f);
            this.openingDamping = clamp(openingDamping, 0.2f, 2f, 0.75f);
            this.landingStiffness = clamp(landingStiffness, 50f, 2000f, 200f);
            this.landingDamping = clamp(landingDamping, 0.2f, 0.99f, 0.55f);
        }

        static IconLayerSpring parse(@Nullable JSONObject o) {
            if (o == null) return DEFAULT;
            return new IconLayerSpring(
                    o.optBoolean("enabled", DEFAULT.enabled),
                    clamp(o.optDouble("openingStiffness", DEFAULT.openingStiffness), 50f, 2000f, 200f),
                    clamp(o.optDouble("openingDamping", DEFAULT.openingDamping), 0.2f, 2f, 0.75f),
                    clamp(o.optDouble("landingStiffness", DEFAULT.landingStiffness), 50f, 2000f, 200f),
                    clamp(o.optDouble("landingDamping", DEFAULT.landingDamping), 0.2f, 0.99f, 0.55f));
        }
    }

    public static final class HomeLanding {
        public static final HomeLanding DEFAULT = new HomeLanding(
                true, 200f, 0.8f, 1.0f, true, true, 15f,
                true, 1.0f, 1.0f, IconLayerSpring.DEFAULT);

        public final boolean enabled;
        public final float stiffness;
        public final float dampingRatio;
        public final float settleDampingRatio;
        public final boolean forceTopTracking;
        public final boolean redirectFling;
        public final float diagonalMinAngleDeg;
        public final float diagonalSlope;
        public final boolean interruptOnPageSwipe;
        public final float wallpaperZoomScale;
        public final float openingContentScale;
        public final IconLayerSpring iconLayerSpring;

        HomeLanding(boolean enabled, float stiffness, float dampingRatio, float settleDampingRatio,
                boolean forceTopTracking, boolean redirectFling, float diagonalMinAngleDeg,
                boolean interruptOnPageSwipe, float wallpaperZoomScale, float openingContentScale,
                IconLayerSpring iconLayerSpring) {
            this.enabled = enabled;
            this.stiffness = clamp(stiffness, 50f, 2000f, 200f);
            this.dampingRatio = clamp(dampingRatio, 0.2f, 2f, 0.8f);
            this.settleDampingRatio = clamp(settleDampingRatio, 0.2f, 2f, 1.0f);
            this.forceTopTracking = forceTopTracking;
            this.redirectFling = redirectFling;
            this.diagonalMinAngleDeg = clamp(diagonalMinAngleDeg, 5f, 60f, 15f);
            this.diagonalSlope = (float) Math.tan(Math.toRadians(this.diagonalMinAngleDeg));
            this.interruptOnPageSwipe = interruptOnPageSwipe;
            this.wallpaperZoomScale = clamp(wallpaperZoomScale, 0.5f, 2.0f, 1.0f);
            this.openingContentScale = clamp(openingContentScale, 0.85f, 1.15f, 1.0f);
            this.iconLayerSpring = iconLayerSpring;
        }

        static HomeLanding parse(@Nullable JSONObject o) {
            if (o == null) return DEFAULT;
            return new HomeLanding(
                    o.optBoolean("enabled", DEFAULT.enabled),
                    clamp(o.optDouble("stiffness", DEFAULT.stiffness), 50f, 2000f, 200f),
                    clamp(o.optDouble("dampingRatio", DEFAULT.dampingRatio), 0.2f, 2f, 0.8f),
                    clamp(o.optDouble("settleDampingRatio", DEFAULT.settleDampingRatio), 0.2f, 2f, 1.0f),
                    o.optBoolean("forceTopTracking", DEFAULT.forceTopTracking),
                    o.optBoolean("redirectFling", DEFAULT.redirectFling),
                    clamp(o.optDouble("diagonalMinAngleDeg", DEFAULT.diagonalMinAngleDeg), 5f, 60f, 15f),
                    o.optBoolean("interruptOnPageSwipe", DEFAULT.interruptOnPageSwipe),
                    clamp(o.optDouble("wallpaperZoomScale", DEFAULT.wallpaperZoomScale), 0.5f, 2.0f, 1.0f),
                    clamp(o.optDouble("openingContentScale", DEFAULT.openingContentScale), 0.85f, 1.15f, 1.0f),
                    IconLayerSpring.parse(o.optJSONObject("iconLayerSpring")));
        }
    }

    public static final class WorkspaceShift {
        public static final WorkspaceShift DEFAULT = new WorkspaceShift(true, 24f, 15, 320);

        public final boolean enabled;
        public final float dipDistanceDp;
        public final int staggerMs;
        public final int durationMs;

        WorkspaceShift(boolean enabled, float dipDistanceDp, int staggerMs, int durationMs) {
            this.enabled = enabled;
            this.dipDistanceDp = clamp(dipDistanceDp, 0f, 96f, 24f);
            this.staggerMs = clampInt(staggerMs, 0, 120);
            this.durationMs = clampInt(durationMs, 80, 1000);
        }

        static WorkspaceShift parse(@Nullable JSONObject o) {
            if (o == null) return DEFAULT;
            return new WorkspaceShift(
                    o.optBoolean("enabled", DEFAULT.enabled),
                    clamp(o.optDouble("dipDistanceDp", DEFAULT.dipDistanceDp), 0f, 96f, 24f),
                    o.optInt("staggerMs", DEFAULT.staggerMs),
                    o.optInt("durationMs", DEFAULT.durationMs));
        }
    }

    public static final class PageRecoil {
        public static final PageRecoil DEFAULT = new PageRecoil(true, 1.0f, 0.12f, 260);

        public final boolean enabled;
        public final float overshootTension;
        public final float maxOvershootFraction;
        public final int settleDurationMs;

        PageRecoil(boolean enabled, float overshootTension, float maxOvershootFraction,
                int settleDurationMs) {
            this.enabled = enabled;
            this.overshootTension = clamp(overshootTension, 0f, 3f, 1.0f);
            this.maxOvershootFraction = clamp(maxOvershootFraction, 0f, 0.35f, 0.12f);
            this.settleDurationMs = clampInt(settleDurationMs, 80, 800);
        }

        static PageRecoil parse(@Nullable JSONObject o) {
            if (o == null) return DEFAULT;
            return new PageRecoil(
                    o.optBoolean("enabled", DEFAULT.enabled),
                    clamp(o.optDouble("overshootTension", DEFAULT.overshootTension), 0f, 3f, 1.0f),
                    clamp(o.optDouble("maxOvershootFraction", DEFAULT.maxOvershootFraction), 0f, 0.35f, 0.12f),
                    o.optInt("settleDurationMs", DEFAULT.settleDurationMs));
        }
    }

    public static final class RecentsDock {
        public static final RecentsDock DEFAULT = new RecentsDock(
                true, "auto", 5, 52, 28, 14f, 16f, 14f, 1.2f,
                createOverviewOvershoot(1.2f), true, 1.0f, true, true);

        public final boolean enabled;
        public final String edgeMode;
        public final int maxIcons;
        public final int iconSizeDp;
        public final int cornerRadiusDp;
        public final float edgeInsetDp;
        public final float bottomMarginDp;
        public final float cardGapDp;
        public final float entryOvershoot;
        public final Interpolator entryCurve;
        public final boolean fitTaskAboveShelf;
        public final float cardScale;
        public final boolean floatLaunchEnabled;
        public final boolean useGlass;

        RecentsDock(boolean enabled, String edgeMode, int maxIcons, int iconSizeDp,
                int cornerRadiusDp, float edgeInsetDp, float bottomMarginDp, float cardGapDp,
                float entryOvershoot, Interpolator entryCurve,
                boolean fitTaskAboveShelf, float cardScale, boolean floatLaunchEnabled,
                boolean useGlass) {
            this.enabled = enabled;
            if ("bottom".equals(edgeMode) || "right".equals(edgeMode)
                    || "left".equals(edgeMode) || "top".equals(edgeMode)) {
                this.edgeMode = edgeMode;
            } else {
                this.edgeMode = "auto";
            }
            this.maxIcons = clampInt(maxIcons, 3, 8);
            this.iconSizeDp = clampInt(iconSizeDp, 36, 72);
            this.cornerRadiusDp = clampInt(cornerRadiusDp, 0, 48);
            this.edgeInsetDp = clamp(edgeInsetDp, 0f, 48f, 14f);
            this.bottomMarginDp = clamp(bottomMarginDp, 0f, 64f, 16f);
            this.cardGapDp = clamp(cardGapDp, 4f, 48f, 14f);
            this.entryOvershoot = clamp(entryOvershoot, 0f, 3f, 1.2f);
            this.entryCurve = entryCurve;
            this.fitTaskAboveShelf = fitTaskAboveShelf;
            this.cardScale = clamp(cardScale, 0.7f, 1.15f, 1.0f);
            this.floatLaunchEnabled = floatLaunchEnabled;
            this.useGlass = useGlass;
        }

        static RecentsDock parse(@Nullable JSONObject o) {
            if (o == null) return DEFAULT;
            float overshoot = clamp(o.optDouble("entryOvershoot", DEFAULT.entryOvershoot), 0f, 3f, 1.2f);
            Interpolator fallbackCurve = createOverviewOvershoot(overshoot);
            return new RecentsDock(
                    o.optBoolean("enabled", DEFAULT.enabled),
                    o.optString("edgeMode", DEFAULT.edgeMode),
                    o.optInt("maxIcons", DEFAULT.maxIcons),
                    o.optInt("iconSizeDp", DEFAULT.iconSizeDp),
                    o.optInt("cornerRadiusDp", DEFAULT.cornerRadiusDp),
                    clamp(o.optDouble("edgeInsetDp", DEFAULT.edgeInsetDp), 0f, 48f, 14f),
                    clamp(o.optDouble("bottomMarginDp", DEFAULT.bottomMarginDp), 0f, 64f, 16f),
                    clamp(o.optDouble("cardGapDp", DEFAULT.cardGapDp), 4f, 48f, 14f),
                    overshoot,
                    compileCurve(o.optJSONObject("entryCurve"), fallbackCurve),
                    o.optBoolean("fitTaskAboveShelf", DEFAULT.fitTaskAboveShelf),
                    clamp(o.optDouble("cardScale", DEFAULT.cardScale), 0.7f, 1.15f, 1.0f),
                    o.optBoolean("floatLaunchEnabled", DEFAULT.floatLaunchEnabled),
                    o.optBoolean("useGlass", DEFAULT.useGlass));
        }
    }

    public static final class Appearance {
        public static final Appearance DEFAULT = new Appearance(
                true, true, 0.6f, 24f, true, true, true, true, true);

        public final boolean enabled;
        public final boolean continuousCorners;
        public final float smoothness;
        public final float cornerRadiusDp;
        public final boolean applyToRecents;
        public final boolean applyToIcons;
        public final boolean applyToNotifications;
        public final boolean applyToQs;
        public final boolean applyToVolume;

        Appearance(boolean enabled, boolean continuousCorners, float smoothness,
                float cornerRadiusDp, boolean applyToRecents, boolean applyToIcons,
                boolean applyToNotifications, boolean applyToQs, boolean applyToVolume) {
            this.enabled = enabled;
            this.continuousCorners = continuousCorners;
            this.smoothness = clamp(smoothness, 0f, 1f, 0.6f);
            this.cornerRadiusDp = clamp(cornerRadiusDp, 0f, 48f, 24f);
            this.applyToRecents = applyToRecents;
            this.applyToIcons = applyToIcons;
            this.applyToNotifications = applyToNotifications;
            this.applyToQs = applyToQs;
            this.applyToVolume = applyToVolume;
        }

        static Appearance parse(@Nullable JSONObject o) {
            if (o == null) return DEFAULT;
            return new Appearance(
                    o.optBoolean("enabled", DEFAULT.enabled),
                    o.optBoolean("continuousCorners", DEFAULT.continuousCorners),
                    clamp(o.optDouble("smoothness", DEFAULT.smoothness), 0f, 1f, 0.6f),
                    clamp(o.optDouble("cornerRadiusDp", DEFAULT.cornerRadiusDp), 0f, 48f, 24f),
                    o.optBoolean("applyToRecents", DEFAULT.applyToRecents),
                    o.optBoolean("applyToIcons", DEFAULT.applyToIcons),
                    o.optBoolean("applyToNotifications", DEFAULT.applyToNotifications),
                    o.optBoolean("applyToQs", DEFAULT.applyToQs),
                    o.optBoolean("applyToVolume", DEFAULT.applyToVolume));
        }
    }

    public static final class AssistCorners {
        public static final AssistCorners DEFAULT = new AssistCorners(
                true, true, true, 3.0f, 22f, 0.72f);

        public final boolean enabled;
        public final boolean showOnHome;
        public final boolean showOnLockscreen;
        public final float strokeWidthDp;
        public final float lengthDp;
        public final float alpha;

        AssistCorners(boolean enabled, boolean showOnHome, boolean showOnLockscreen,
                float strokeWidthDp, float lengthDp, float alpha) {
            this.enabled = enabled;
            this.showOnHome = showOnHome;
            this.showOnLockscreen = showOnLockscreen;
            this.strokeWidthDp = clamp(strokeWidthDp, 1.5f, 6f, 3.0f);
            this.lengthDp = clamp(lengthDp, 12f, 44f, 22f);
            this.alpha = clamp(alpha, 0.15f, 1f, 0.72f);
        }

        static AssistCorners parse(@Nullable JSONObject o) {
            if (o == null) return DEFAULT;
            return new AssistCorners(
                    o.optBoolean("enabled", DEFAULT.enabled),
                    o.optBoolean("showOnHome", DEFAULT.showOnHome),
                    o.optBoolean("showOnLockscreen", DEFAULT.showOnLockscreen),
                    clamp(o.optDouble("strokeWidthDp", DEFAULT.strokeWidthDp), 1.5f, 6f, 3.0f),
                    clamp(o.optDouble("lengthDp", DEFAULT.lengthDp), 12f, 44f, 22f),
                    clamp(o.optDouble("alpha", DEFAULT.alpha), 0.15f, 1f, 0.72f));
        }
    }

    public static final class Navigation {
        public static final Navigation DEFAULT = new Navigation(
                true, true, 72f, 2f, 6f, true);

        public final boolean enabled;
        public final boolean classicPill;
        public final float pillWidthDp;
        public final float pillHeightDp;
        public final float pillBottomMarginDp;
        public final boolean minInset1Px;

        Navigation(boolean enabled, boolean classicPill, float pillWidthDp,
                float pillHeightDp, float pillBottomMarginDp, boolean minInset1Px) {
            this.enabled = enabled;
            this.classicPill = classicPill;
            this.pillWidthDp = clamp(pillWidthDp, 40f, 160f, 72f);
            this.pillHeightDp = clamp(pillHeightDp, 1.5f, 6f, 2f);
            this.pillBottomMarginDp = clamp(pillBottomMarginDp, 2f, 18f, 6f);
            this.minInset1Px = minInset1Px;
        }

        static Navigation parse(@Nullable JSONObject o) {
            if (o == null) return DEFAULT;
            return new Navigation(
                    o.optBoolean("enabled", DEFAULT.enabled),
                    o.optBoolean("classicPill", DEFAULT.classicPill),
                    clamp(o.optDouble("pillWidthDp", DEFAULT.pillWidthDp), 40f, 160f, 72f),
                    clamp(o.optDouble("pillHeightDp", DEFAULT.pillHeightDp), 1.5f, 6f, 2f),
                    clamp(o.optDouble("pillBottomMarginDp", DEFAULT.pillBottomMarginDp), 2f, 18f, 6f),
                    o.optBoolean("minInset1Px", DEFAULT.minInset1Px));
        }
    }

    public static final class PortraitVolume {
        public static final PortraitVolume DEFAULT = new PortraitVolume(false, 0f, 0f);

        public final boolean enabled;
        public final float offsetDp;
        public final float lengthDp;

        PortraitVolume(boolean enabled, float offsetDp, float lengthDp) {
            this.enabled = enabled;
            this.offsetDp = clamp(offsetDp, -160f, 160f, 0f);
            this.lengthDp = clamp(lengthDp, 0f, 360f, 0f);
        }

        static PortraitVolume parse(@Nullable JSONObject o) {
            if (o == null) return DEFAULT;
            return new PortraitVolume(
                    o.optBoolean("enabled", DEFAULT.enabled),
                    clamp(o.optDouble("offsetDp", DEFAULT.offsetDp), -160f, 160f, 0f),
                    clamp(o.optDouble("lengthDp", DEFAULT.lengthDp), 0f, 360f, 0f));
        }
    }

    public static final class SplashLayers {
        public static final SplashLayers DEFAULT = new SplashLayers(true, "dominant", null, 1.0f, 1200);

        public final boolean enabled;
        public final String backgroundMode;
        @Nullable public final String customBackgroundColor;
        public final float foregroundScale;
        public final int lifetimeMs;

        SplashLayers(boolean enabled, String backgroundMode, @Nullable String customBackgroundColor,
                float foregroundScale, int lifetimeMs) {
            this.enabled = enabled;
            this.backgroundMode = ("solid".equals(backgroundMode) || "custom".equals(backgroundMode))
                    ? backgroundMode : "dominant";
            this.customBackgroundColor = customBackgroundColor;
            this.foregroundScale = clamp(foregroundScale, 0.5f, 1.5f, 1.0f);
            this.lifetimeMs = clampInt(lifetimeMs, 200, 5000);
        }

        static SplashLayers parse(@Nullable JSONObject o) {
            if (o == null) return DEFAULT;
            String custom = o.isNull("customBackgroundColor") ? null : o.optString("customBackgroundColor", null);
            return new SplashLayers(
                    o.optBoolean("enabled", DEFAULT.enabled),
                    o.optString("backgroundMode", DEFAULT.backgroundMode),
                    custom,
                    clamp(o.optDouble("foregroundScale", DEFAULT.foregroundScale), 0.5f, 1.5f, 1.0f),
                    o.optInt("lifetimeMs", DEFAULT.lifetimeMs));
        }
    }

    public static final class Snapshot {
        public static final Snapshot DEFAULT = new Snapshot(
                false, "pixel_a10",
                Opening.DEFAULT, HomeLanding.DEFAULT, WorkspaceShift.DEFAULT,
                PageRecoil.DEFAULT, RecentsDock.DEFAULT, SplashLayers.DEFAULT,
                Appearance.DEFAULT, AssistCorners.DEFAULT, Navigation.DEFAULT,
                PortraitVolume.DEFAULT);

        public final boolean fromPack;
        public final String preset;
        public final Opening opening;
        public final HomeLanding homeLanding;
        public final WorkspaceShift workspaceShift;
        public final PageRecoil pageRecoil;
        public final RecentsDock recentsDock;
        public final SplashLayers splashLayers;
        public final Appearance appearance;
        public final AssistCorners assistCorners;
        public final Navigation navigation;
        public final PortraitVolume portraitVolume;

        Snapshot(boolean fromPack, String preset, Opening opening, HomeLanding homeLanding,
                WorkspaceShift workspaceShift, PageRecoil pageRecoil,
                RecentsDock recentsDock, SplashLayers splashLayers,
                Appearance appearance, AssistCorners assistCorners,
                Navigation navigation, PortraitVolume portraitVolume) {
            this.fromPack = fromPack;
            this.preset = preset;
            this.opening = opening;
            this.homeLanding = homeLanding;
            this.workspaceShift = workspaceShift;
            this.pageRecoil = pageRecoil;
            this.recentsDock = recentsDock;
            this.splashLayers = splashLayers;
            this.appearance = appearance;
            this.assistCorners = assistCorners;
            this.navigation = navigation;
            this.portraitVolume = portraitVolume;
        }

        static Snapshot parse(JSONObject o, boolean fromPack) {
            return new Snapshot(
                    fromPack,
                    o.optString("preset", "pixel_a10"),
                    Opening.parse(o.optJSONObject("opening")),
                    HomeLanding.parse(o.optJSONObject("homeLanding")),
                    WorkspaceShift.parse(o.optJSONObject("workspaceShift")),
                    PageRecoil.parse(o.optJSONObject("pageRecoil")),
                    RecentsDock.parse(o.optJSONObject("recentsDock")),
                    SplashLayers.parse(o.optJSONObject("splashLayers")),
                    Appearance.parse(o.optJSONObject("appearance")),
                    AssistCorners.parse(o.optJSONObject("assistCorners")),
                    Navigation.parse(o.optJSONObject("navigation")),
                    PortraitVolume.parse(o.optJSONObject("portraitVolume")));
        }
    }

    public static Interpolator createOverviewOvershoot(float tension) {
        final float tScale = clamp(tension, 0f, 3f, 1.2f);
        return raw -> {
            float t = Math.max(0f, Math.min(1f, raw)) - 1f;
            return t * t * ((tScale + 1f) * t + tScale) + 1f;
        };
    }

    static Interpolator compileCurve(@Nullable JSONObject obj, Interpolator fallback) {
        if (obj == null) return fallback;
        String type = obj.optString("type", "preset");
        if ("preset".equals(type)) {
            String name = obj.optString("name", "");
            switch (name) {
                case "linear":
                    return x -> Math.max(0f, Math.min(1f, x));
                case "a10_exaggerated":
                    return MotionCurve.a10ExaggeratedBase();
                case "a11_exaggerated":
                    return MotionCurve.a11Exaggerated();
                case "a11_aggressive":
                    return MotionCurve.a11Aggressive();
                case "a10_overview_overshoot":
                    return createOverviewOvershoot(1.2f);
                case "snappy":
                    return MotionCurve.cubic(0.15f, 0f, 0f, 1f);
                case "bouncy":
                    return MotionCurve.cubic(0.18f, 0.89f, 0.32f, 1.2f);
                case "stock":
                default:
                    return fallback;
            }
        }
        if ("cubic".equals(type)) {
            float x1 = clamp(obj.optDouble("x1", 0.2), 0f, 1f, 0.2f);
            float y1 = clamp(obj.optDouble("y1", 0.0), -2f, 3f, 0f);
            float x2 = clamp(obj.optDouble("x2", 0.0), 0f, 1f, 0f);
            float y2 = clamp(obj.optDouble("y2", 1.0), -2f, 3f, 1f);
            return MotionCurve.cubic(x1, y1, x2, y2);
        }
        if ("piecewise".equals(type)) {
            float x1 = clamp(obj.optDouble("x1", 0.3), 0f, 1f, 0.3f);
            float y1 = clamp(obj.optDouble("y1", 0.0), -2f, 3f, 0f);
            float x2 = clamp(obj.optDouble("x2", 0.8), 0f, 1f, 0.8f);
            float y2 = clamp(obj.optDouble("y2", 0.15), -2f, 3f, 0.15f);
            float x3 = clamp(obj.optDouble("x3", 0.05), 0f, 1f, 0.05f);
            float y3 = clamp(obj.optDouble("y3", 0.7), -2f, 3f, 0.7f);
            float x4 = clamp(obj.optDouble("x4", 0.1), 0f, 1f, 0.1f);
            float y4 = clamp(obj.optDouble("y4", 1.0), -2f, 3f, 1f);
            float sx = clamp(obj.optDouble("splitX", 0.166666), 0.05f, 0.95f, 0.166666f);
            float sy = clamp(obj.optDouble("splitY", 0.4), 0f, 1f, 0.4f);
            return MotionCurve.piecewise(x1, y1, x2, y2, x3, y3, x4, y4, sx, sy);
        }
        if ("expression".equals(type)) {
            String expr = obj.optString("expression", "");
            if (!expr.isEmpty()) {
                try {
                    return new ExpressionInterpolator(expr);
                } catch (Throwable error) {
                    Log.w(TAG, "Invalid motion expression: " + expr, error);
                }
            }
        }
        return fallback;
    }

    /**
     * Minimal Prism MotionVm-compatible expression evaluator for `t` in [0, 1].
     * Parses once at theme load into a compact RPN bytecode array (max 64 instructions).
     */
    static final class ExpressionInterpolator implements Interpolator {
        private static final int OP_CONST = 0;
        private static final int OP_T = 1;
        private static final int OP_NEG = 2;
        private static final int OP_ADD = 3;
        private static final int OP_SUB = 4;
        private static final int OP_MUL = 5;
        private static final int OP_DIV = 6;
        private static final int OP_POW = 7;
        private static final int OP_EXP = 8;
        private static final int OP_SIN = 9;
        private static final int OP_COS = 10;
        private static final int OP_ABS = 11;
        private static final int OP_MIN = 12;
        private static final int OP_MAX = 13;
        private static final int OP_CLAMP = 14;
        private static final int OP_SMOOTHSTEP = 15;
        private static final int LIMIT = 64;

        private final int[] ops;
        private final float[] args;
        private final int count;

        ExpressionInterpolator(String source) {
            if (source == null || source.isEmpty() || source.length() > 512) {
                throw new IllegalArgumentException("Invalid expression length");
            }
            Parser p = new Parser(source);
            p.parse();
            this.ops = p.ops;
            this.args = p.args;
            this.count = p.count;
        }

        @Override
        public float getInterpolation(float input) {
            float t = Float.isFinite(input) ? Math.max(0f, Math.min(1f, input)) : 0f;
            float[] stack = new float[LIMIT];
            int top = 0;
            for (int i = 0; i < count; i++) {
                int op = ops[i];
                switch (op) {
                    case OP_CONST: stack[top++] = args[i]; break;
                    case OP_T: stack[top++] = t; break;
                    case OP_NEG: stack[top - 1] = -stack[top - 1]; break;
                    case OP_ADD: stack[top - 2] = stack[top - 2] + stack[top - 1]; top--; break;
                    case OP_SUB: stack[top - 2] = stack[top - 2] - stack[top - 1]; top--; break;
                    case OP_MUL: stack[top - 2] = stack[top - 2] * stack[top - 1]; top--; break;
                    case OP_DIV: {
                        float b = stack[top - 1];
                        stack[top - 2] = b == 0f ? 0f : stack[top - 2] / b;
                        top--;
                        break;
                    }
                    case OP_POW:
                        stack[top - 2] = (float) Math.pow(stack[top - 2], stack[top - 1]);
                        top--;
                        break;
                    case OP_EXP: stack[top - 1] = (float) Math.exp(stack[top - 1]); break;
                    case OP_SIN: stack[top - 1] = (float) Math.sin(stack[top - 1]); break;
                    case OP_COS: stack[top - 1] = (float) Math.cos(stack[top - 1]); break;
                    case OP_ABS: stack[top - 1] = Math.abs(stack[top - 1]); break;
                    case OP_MIN: stack[top - 2] = Math.min(stack[top - 2], stack[top - 1]); top--; break;
                    case OP_MAX: stack[top - 2] = Math.max(stack[top - 2], stack[top - 1]); top--; break;
                    case OP_CLAMP: {
                        float a = stack[top - 3], b = stack[top - 2], c = stack[top - 1];
                        stack[top - 3] = Math.min(Math.max(a, b), Math.max(b, c));
                        top -= 2;
                        break;
                    }
                    case OP_SMOOTHSTEP: {
                        float a = stack[top - 3], b = stack[top - 2], c = stack[top - 1];
                        float u = a == b ? 0f : Math.max(0f, Math.min(1f, (c - a) / (b - a)));
                        stack[top - 3] = u * u * (3f - 2f * u);
                        top -= 2;
                        break;
                    }
                    default: break;
                }
            }
            float out = top > 0 ? stack[0] : t;
            return Float.isFinite(out) ? Math.max(-2f, Math.min(3f, out)) : t;
        }

        private static final class Parser {
            final String s;
            final int[] ops = new int[LIMIT];
            final float[] args = new float[LIMIT];
            int count = 0;
            int pos = 0;

            Parser(String s) { this.s = s; }

            void parse() {
                expr();
                skipWs();
                if (pos != s.length() || count == 0) {
                    throw new IllegalArgumentException("Unexpected token at " + pos);
                }
            }

            void emit(int op, float arg) {
                if (count >= LIMIT) throw new IllegalArgumentException("Instruction limit");
                ops[count] = op;
                args[count] = arg;
                count++;
            }

            void skipWs() {
                while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) pos++;
            }

            boolean take(char c) {
                skipWs();
                if (pos < s.length() && s.charAt(pos) == c) { pos++; return true; }
                return false;
            }

            void expr() {
                term();
                while (true) {
                    if (take('+')) { term(); emit(OP_ADD, 0f); }
                    else if (take('-')) { term(); emit(OP_SUB, 0f); }
                    else return;
                }
            }

            void term() {
                unary();
                while (true) {
                    if (take('*')) { unary(); emit(OP_MUL, 0f); }
                    else if (take('/')) { unary(); emit(OP_DIV, 0f); }
                    else return;
                }
            }

            void unary() {
                if (take('-')) { unary(); emit(OP_NEG, 0f); return; }
                if (take('+')) { unary(); return; }
                primary();
            }

            void primary() {
                skipWs();
                if (take('(')) {
                    expr();
                    if (!take(')')) throw new IllegalArgumentException("Missing ')'");
                    return;
                }
                int start = pos;
                if (pos < s.length() && (Character.isDigit(s.charAt(pos)) || s.charAt(pos) == '.')) {
                    while (pos < s.length() && (Character.isDigit(s.charAt(pos)) || s.charAt(pos) == '.')) pos++;
                    emit(OP_CONST, Float.parseFloat(s.substring(start, pos)));
                    return;
                }
                if (pos < s.length() && Character.isLetter(s.charAt(pos))) {
                    while (pos < s.length() && (Character.isLetterOrDigit(s.charAt(pos)) || s.charAt(pos) == '_')) pos++;
                    String id = s.substring(start, pos);
                    if ("t".equals(id)) {
                        emit(OP_T, 0f);
                        return;
                    }
                    if (!take('(')) throw new IllegalArgumentException("Unknown identifier: " + id);
                    int arity = 0;
                    if (!take(')')) {
                        do {
                            expr();
                            arity++;
                        } while (take(','));
                        if (!take(')')) throw new IllegalArgumentException("Missing ')' in call " + id);
                    }
                    emitFunc(id, arity);
                    return;
                }
                throw new IllegalArgumentException("Unexpected char at " + pos);
            }

            void emitFunc(String id, int arity) {
                if ("pow".equals(id) && arity == 2) emit(OP_POW, 0f);
                else if ("exp".equals(id) && arity == 1) emit(OP_EXP, 0f);
                else if ("sin".equals(id) && arity == 1) emit(OP_SIN, 0f);
                else if ("cos".equals(id) && arity == 1) emit(OP_COS, 0f);
                else if ("abs".equals(id) && arity == 1) emit(OP_ABS, 0f);
                else if ("min".equals(id) && arity == 2) emit(OP_MIN, 0f);
                else if ("max".equals(id) && arity == 2) emit(OP_MAX, 0f);
                else if ("clamp".equals(id) && arity == 3) emit(OP_CLAMP, 0f);
                else if ("smoothstep".equals(id) && arity == 3) emit(OP_SMOOTHSTEP, 0f);
                else throw new IllegalArgumentException("Unsupported function " + id + "/" + arity);
            }
        }
    }
}

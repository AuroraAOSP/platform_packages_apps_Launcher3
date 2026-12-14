// SPDX-License-Identifier: Apache-2.0
package com.android.launcher3.prism

import android.graphics.Color
import android.os.SystemClock
import android.util.Log
import java.io.File
import org.json.JSONObject

object PrismLauncherTheme {
    private const val TAG = "PrismLauncherTheme"
    private const val ROOT = "/data/system/prism"
    private const val ACTIVE = "$ROOT/active"
    private const val LAUNCHER_FILE = "$ACTIVE/system/launcher.json"
    private const val SAFE_MODE_FLAG = "$ROOT/safe_mode.flag"
    private const val GENERATION_FILE = "$ROOT/generation.txt"
    private const val POLL_MS = 1000L

    data class GridSpec(
        val columns: Int = 4,
        val rows: Int = 5,
        val hotseatColumns: Int = 4,
        val edgeToEdge: Boolean = false,
        val cellGapDp: Float = 0f,
        val horizontalMarginDp: Float = 0f,
        val topPaddingDp: Float = 0f,
        val bottomPaddingDp: Float = 0f,
        val pageIndicatorStyle: String = "native",
        val multiPlateOverview: Boolean = false,
    )

    data class BackdropSpec(
        val mode: String = "wallpaper",
        val blurRadiusDp: Float = 0f,
        val tintColorDark: Int = Color.TRANSPARENT,
        val tintColorLight: Int = Color.TRANSPARENT,
        val gradientEndDark: Int? = null,
        val gradientEndLight: Int? = null,
        val textureAlpha: Float = 0.08f,
        val textureGrainDp: Float = 2.0f,
    )

    data class CellFrameSpec(
        val enabled: Boolean = false,
        val style: String = "none",
        val cornerRadiusDp: Float = 0f,
        val dividerWidthDp: Float = 1f,
        val dividerDarkColor: Int = 0x38000000,
        val dividerHighlightColor: Int = 0x24FFFFFF,
        val cellFillDark: Int = Color.TRANSPARENT,
        val cellFillLight: Int = Color.TRANSPARENT,
        val recessLighting: Boolean = false,
        val recessCenterGlowAlpha: Float = 0.10f,
        val recessEdgeShadeAlpha: Float = 0.12f,
        val pressedOverlayColor: Int = 0x26000000,
    )

    data class DockSpec(
        val style: String = "native",
        val heightDp: Int? = null,
        val hideQsb: Boolean = false,
        val showLabels: Boolean = false,
        val topDividerWidthDp: Float = 1f,
        val topDividerDarkColor: Int = 0x42000000,
        val topDividerHighlightColor: Int = 0x26FFFFFF,
        val backgroundDark: Int = Color.TRANSPARENT,
        val backgroundLight: Int = Color.TRANSPARENT,
        val cellDividers: Boolean = false,
    )

    data class DropShadowSpec(
        val enabled: Boolean = false,
        val radiusDp: Float = 4f,
        val dxDp: Float = 0f,
        val dyDp: Float = 2.5f,
        val color: Int = 0x4D000000,
        val sensorTiltEnabled: Boolean = false,
        val sensorTiltRangeDp: Float = 3.5f,
    )

    data class LabelSpec(
        val visible: Boolean = true,
        val textSizeSp: Float? = null,
        val fontWeight: Int = 400,
        val colorDark: Int? = null,
        val colorLight: Int? = null,
        val shadowColor: Int = 0x59000000,
        val shadowRadiusDp: Float = 1.5f,
        val shadowDyDp: Float = 0.8f,
        val maxLines: Int = 1,
    )

    data class IconsSpec(
        val sizeDp: Float? = null,
        val verticalBias: Float = 0.44f,
        val dropShadow: DropShadowSpec = DropShadowSpec(),
        val label: LabelSpec = LabelSpec(),
    )

    data class BadgeSpec(
        val style: String = "native",
        val backgroundColor: Int = 0xFFD93829.toInt(),
        val borderColor: Int = Color.WHITE,
        val borderWidthDp: Float = 1.5f,
        val sizeDp: Float = 20f,
        val textColor: Int = Color.WHITE,
        val textSizeSp: Float = 11.5f,
        val shadowColor: Int = 0x4D000000,
        val position: String = "top_end",
    )

    data class FolderSpec(
        val iconStyle: String = "native",
        val plaqueBackgroundColor: Int = 0xFFF3F4F6.toInt(),
        val plaqueBorderColor: Int = 0x29000000,
        val plaqueCornerRadiusDp: Float = 10f,
        val shelfDividerColor: Int = 0x24000000,
        val shelfDividerWidthDp: Float = 1.0f,
        val previewColumns: Int = 2,
        val expandedStyle: String = "native",
        val expandedColumns: Int = 3,
        val expandedCornerRadiusDp: Float = 14f,
    )

    data class MotionSpec(
        val pageTransition: String = "native",
        val tiltAngleDeg: Float = 0f,
        val springDamping: Float = 0.85f,
        val springStiffness: Float = 450f,
    )

    data class LauncherSpec(
        val schemaVersion: Int = 1,
        val enabled: Boolean = true,
        val grid: GridSpec = GridSpec(),
        val backdrop: BackdropSpec = BackdropSpec(),
        val cellFrame: CellFrameSpec = CellFrameSpec(),
        val dock: DockSpec = DockSpec(),
        val icons: IconsSpec = IconsSpec(),
        val badge: BadgeSpec = BadgeSpec(),
        val folder: FolderSpec = FolderSpec(),
        val motion: MotionSpec = MotionSpec(),
    )

    @Volatile private var cached: LauncherSpec? = null
    @Volatile private var lastCheckMs: Long = 0L
    @Volatile private var cachedGeneration: Long = Long.MIN_VALUE

    @JvmStatic
    fun invalidate() {
        lastCheckMs = 0L
        cachedGeneration = Long.MIN_VALUE
    }

    @JvmStatic
    fun spec(): LauncherSpec? {
        val now = SystemClock.uptimeMillis()
        if (now - lastCheckMs < POLL_MS && lastCheckMs != 0L) return cached
        lastCheckMs = now
        if (File(SAFE_MODE_FLAG).exists()) {
            cached = null
            return null
        }
        val gen = readGeneration()
        if (gen == cachedGeneration && cachedGeneration != Long.MIN_VALUE) return cached
        cachedGeneration = gen
        cached = parseSpec()
        return cached
    }

    @JvmStatic fun isActive(): Boolean = spec()?.enabled == true
    @JvmStatic fun grid(): GridSpec? = spec()?.takeIf { it.enabled }?.grid
    @JvmStatic fun backdrop(): BackdropSpec? = spec()?.takeIf { it.enabled }?.backdrop
    @JvmStatic fun cellFrame(): CellFrameSpec? = spec()?.takeIf { it.enabled }?.cellFrame
    @JvmStatic fun dock(): DockSpec? = spec()?.takeIf { it.enabled }?.dock
    @JvmStatic fun icons(): IconsSpec? = spec()?.takeIf { it.enabled }?.icons
    @JvmStatic fun badge(): BadgeSpec? = spec()?.takeIf { it.enabled }?.badge
    @JvmStatic fun folder(): FolderSpec? = spec()?.takeIf { it.enabled }?.folder
    @JvmStatic fun motion(): MotionSpec? = spec()?.takeIf { it.enabled }?.motion

    private fun readGeneration(): Long =
        try { File(GENERATION_FILE).readText().trim().toLongOrNull() ?: 0L } catch (_: Throwable) { 0L }

    private fun parseColor(obj: JSONObject?, key: String, fallback: Int): Int {
        val raw = obj?.optString(key, null)?.takeIf { it.isNotBlank() } ?: return fallback
        return try { Color.parseColor(raw) } catch (_: IllegalArgumentException) { fallback }
    }

    private fun parseColorNullable(obj: JSONObject?, key: String): Int? {
        val raw = obj?.optString(key, null)?.takeIf { it.isNotBlank() } ?: return null
        return try { Color.parseColor(raw) } catch (_: IllegalArgumentException) { null }
    }

    private fun parseSpec(): LauncherSpec? {
        val f = File(LAUNCHER_FILE)
        if (!f.isFile || f.length() > 131072L) return null
        return try {
            val root = JSONObject(f.readText())
            if (!root.optBoolean("enabled", true)) return null
            val schemaVersion = root.optInt("schemaVersion", 1)

            val g = root.optJSONObject("grid")
            val grid = GridSpec(
                columns = (g?.optInt("columns", 4) ?: 4).coerceIn(3, 6),
                rows = (g?.optInt("rows", 5) ?: 5).coerceIn(3, 6),
                hotseatColumns = (g?.optInt("hotseatColumns", g.optInt("columns", 4)) ?: 4).coerceIn(3, 6),
                edgeToEdge = g?.optBoolean("edgeToEdge", false) ?: false,
                cellGapDp = (g?.optDouble("cellGapDp", 0.0)?.toFloat() ?: 0f).coerceIn(0f, 16f),
                horizontalMarginDp = (g?.optDouble("horizontalMarginDp", 0.0)?.toFloat() ?: 0f).coerceIn(0f, 32f),
                topPaddingDp = (g?.optDouble("topPaddingDp", 0.0)?.toFloat() ?: 0f).coerceIn(0f, 48f),
                bottomPaddingDp = (g?.optDouble("bottomPaddingDp", 0.0)?.toFloat() ?: 0f).coerceIn(0f, 48f),
                pageIndicatorStyle = g?.optString("pageIndicatorStyle", "native") ?: "native",
                multiPlateOverview = g?.optBoolean("multiPlateOverview", false) ?: false,
            )

            val b = root.optJSONObject("backdrop")
            val backdrop = BackdropSpec(
                mode = b?.optString("mode", "wallpaper") ?: "wallpaper",
                blurRadiusDp = (b?.optDouble("blurRadiusDp", 0.0)?.toFloat() ?: 0f).coerceIn(0f, 40f),
                tintColorDark = parseColor(b, "tintColorDark", Color.TRANSPARENT),
                tintColorLight = parseColor(b, "tintColorLight", Color.TRANSPARENT),
                gradientEndDark = parseColorNullable(b, "gradientEndDark"),
                gradientEndLight = parseColorNullable(b, "gradientEndLight"),
                textureAlpha = (b?.optDouble("textureAlpha", 0.08)?.toFloat() ?: 0.08f).coerceIn(0f, 0.5f),
                textureGrainDp = (b?.optDouble("textureGrainDp", 2.0)?.toFloat() ?: 2.0f).coerceIn(1f, 8f),
            )

            val cf = root.optJSONObject("cellFrame")
            val cellFrame = CellFrameSpec(
                enabled = cf?.optBoolean("enabled", false) ?: false,
                style = cf?.optString("style", "none") ?: "none",
                cornerRadiusDp = (cf?.optDouble("cornerRadiusDp", 0.0)?.toFloat() ?: 0f).coerceIn(0f, 24f),
                dividerWidthDp = (cf?.optDouble("dividerWidthDp", 1.0)?.toFloat() ?: 1f).coerceIn(0f, 3f),
                dividerDarkColor = parseColor(cf, "dividerDarkColor", 0x38000000),
                dividerHighlightColor = parseColor(cf, "dividerHighlightColor", 0x24FFFFFF),
                cellFillDark = parseColor(cf, "cellFillDark", Color.TRANSPARENT),
                cellFillLight = parseColor(cf, "cellFillLight", Color.TRANSPARENT),
                recessLighting = cf?.optBoolean("recessLighting", false) ?: false,
                recessCenterGlowAlpha = (cf?.optDouble("recessCenterGlowAlpha", 0.10)?.toFloat() ?: 0.10f).coerceIn(0f, 0.35f),
                recessEdgeShadeAlpha = (cf?.optDouble("recessEdgeShadeAlpha", 0.12)?.toFloat() ?: 0.12f).coerceIn(0f, 0.35f),
                pressedOverlayColor = parseColor(cf, "pressedOverlayColor", 0x26000000),
            )

            val d = root.optJSONObject("dock")
            val dock = DockSpec(
                style = d?.optString("style", "native") ?: "native",
                heightDp = if (d != null && d.has("heightDp")) d.optInt("heightDp", 88).coerceIn(64, 132) else null,
                hideQsb = d?.optBoolean("hideQsb", false) ?: false,
                showLabels = d?.optBoolean("showLabels", false) ?: false,
                topDividerWidthDp = (d?.optDouble("topDividerWidthDp", 1.0)?.toFloat() ?: 1f).coerceIn(0f, 3f),
                topDividerDarkColor = parseColor(d, "topDividerDarkColor", 0x42000000),
                topDividerHighlightColor = parseColor(d, "topDividerHighlightColor", 0x26FFFFFF),
                backgroundDark = parseColor(d, "backgroundDark", Color.TRANSPARENT),
                backgroundLight = parseColor(d, "backgroundLight", Color.TRANSPARENT),
                cellDividers = d?.optBoolean("cellDividers", false) ?: false,
            )

            val ic = root.optJSONObject("icons")
            val ds = ic?.optJSONObject("dropShadow")
            val lb = ic?.optJSONObject("label")
            val icons = IconsSpec(
                sizeDp = if (ic != null && ic.has("sizeDp")) ic.optDouble("sizeDp", 56.0).toFloat().coerceIn(36f, 72f) else null,
                verticalBias = (ic?.optDouble("verticalBias", 0.44)?.toFloat() ?: 0.44f).coerceIn(0.30f, 0.60f),
                dropShadow = DropShadowSpec(
                    enabled = ds?.optBoolean("enabled", false) ?: false,
                    radiusDp = (ds?.optDouble("radiusDp", 4.0)?.toFloat() ?: 4f).coerceIn(0f, 16f),
                    dxDp = (ds?.optDouble("dxDp", 0.0)?.toFloat() ?: 0f).coerceIn(-8f, 8f),
                    dyDp = (ds?.optDouble("dyDp", 2.5)?.toFloat() ?: 2.5f).coerceIn(-8f, 12f),
                    color = parseColor(ds, "color", 0x4D000000),
                    sensorTiltEnabled = ds?.optBoolean("sensorTiltEnabled", false) ?: false,
                    sensorTiltRangeDp = (ds?.optDouble("sensorTiltRangeDp", 3.5)?.toFloat() ?: 3.5f).coerceIn(0f, 8f),
                ),
                label = LabelSpec(
                    visible = lb?.optBoolean("visible", true) ?: true,
                    textSizeSp = if (lb != null && lb.has("textSizeSp")) lb.optDouble("textSizeSp", 12.0).toFloat().coerceIn(9f, 16f) else null,
                    fontWeight = (lb?.optInt("fontWeight", 400) ?: 400).coerceIn(300, 700),
                    colorDark = parseColorNullable(lb, "colorDark"),
                    colorLight = parseColorNullable(lb, "colorLight"),
                    shadowColor = parseColor(lb, "shadowColor", 0x59000000),
                    shadowRadiusDp = (lb?.optDouble("shadowRadiusDp", 1.5)?.toFloat() ?: 1.5f).coerceIn(0f, 6f),
                    shadowDyDp = (lb?.optDouble("shadowDyDp", 0.8)?.toFloat() ?: 0.8f).coerceIn(0f, 4f),
                    maxLines = (lb?.optInt("maxLines", 1) ?: 1).coerceIn(1, 2),
                ),
            )

            val bg = root.optJSONObject("badge")
            val badge = BadgeSpec(
                style = bg?.optString("style", "native") ?: "native",
                backgroundColor = parseColor(bg, "backgroundColor", 0xFFD93829.toInt()),
                borderColor = parseColor(bg, "borderColor", Color.WHITE),
                borderWidthDp = (bg?.optDouble("borderWidthDp", 1.5)?.toFloat() ?: 1.5f).coerceIn(0f, 3f),
                sizeDp = (bg?.optDouble("sizeDp", 20.0)?.toFloat() ?: 20f).coerceIn(14f, 28f),
                textColor = parseColor(bg, "textColor", Color.WHITE),
                textSizeSp = (bg?.optDouble("textSizeSp", 11.5)?.toFloat() ?: 11.5f).coerceIn(8f, 15f),
                shadowColor = parseColor(bg, "shadowColor", 0x4D000000),
                position = bg?.optString("position", "top_end") ?: "top_end",
            )

            val fl = root.optJSONObject("folder")
            val folder = FolderSpec(
                iconStyle = fl?.optString("iconStyle", "native") ?: "native",
                plaqueBackgroundColor = parseColor(fl, "plaqueBackgroundColor", 0xFFF3F4F6.toInt()),
                plaqueBorderColor = parseColor(fl, "plaqueBorderColor", 0x29000000),
                plaqueCornerRadiusDp = (fl?.optDouble("plaqueCornerRadiusDp", 10.0)?.toFloat() ?: 10f).coerceIn(0f, 28f),
                shelfDividerColor = parseColor(fl, "shelfDividerColor", 0x24000000),
                shelfDividerWidthDp = (fl?.optDouble("shelfDividerWidthDp", 1.0)?.toFloat() ?: 1f).coerceIn(0f, 3f),
                previewColumns = (fl?.optInt("previewColumns", 2) ?: 2).coerceIn(2, 3),
                expandedStyle = fl?.optString("expandedStyle", "native") ?: "native",
                expandedColumns = (fl?.optInt("expandedColumns", 3) ?: 3).coerceIn(3, 4),
                expandedCornerRadiusDp = (fl?.optDouble("expandedCornerRadiusDp", 14.0)?.toFloat() ?: 14f).coerceIn(0f, 28f),
            )

            val mo = root.optJSONObject("motion")
            val motion = MotionSpec(
                pageTransition = mo?.optString("pageTransition", "native") ?: "native",
                tiltAngleDeg = (mo?.optDouble("tiltAngleDeg", 0.0)?.toFloat() ?: 0f).coerceIn(0f, 25f),
                springDamping = (mo?.optDouble("springDamping", 0.85)?.toFloat() ?: 0.85f).coerceIn(0.6f, 1.0f),
                springStiffness = (mo?.optDouble("springStiffness", 450.0)?.toFloat() ?: 450f).coerceIn(200f, 1200f),
            )

            LauncherSpec(schemaVersion, true, grid, backdrop, cellFrame, dock, icons, badge, folder, motion)
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to parse system/launcher.json; falling back to stock Launcher3", t)
            null
        }
    }
}

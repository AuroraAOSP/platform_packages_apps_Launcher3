/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.qsb

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.View
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.R
import com.android.launcher3.glass.PrismKyantGlass
import com.android.launcher3.util.Themes
import kotlin.math.roundToInt

/** Shared visual styling for the Home and All Apps search bars. */
object SearchBarUI {
    /** Applies Home QSB colors, transparency, corner radius, and unified Prism Kyant0 liquid glass. */
    @JvmStatic
    @JvmOverloads
    fun applyBackground(view: View, insetVerticalPadding: Boolean = false) {
        PrismKyantGlass.ensureInitialized(view.context)
        val glass = PrismKyantGlass.isEnabled(PrismKyantGlass.Scope.LAUNCHER_SEARCH)
        view.background = createBackground(view.context, insetVerticalPadding, glass)
        if (glass) {
            // Home QSB (`!insetVerticalPadding`) sits directly over the Wallpaper window with no
            // window blur -> use cross-window SurfaceControl SAMPLE_BEHIND.
            // All Apps search bar (`insetVerticalPadding`) sits ABOVE QuickstepLauncher's
            // backgroundBlurRadius & ScrimView -> MUST use in-window View backdrop effect
            // (a SurfaceControl at z=-1 would be hidden behind Launcher's own blur & scrim!).
            val verticalInset = if (insetVerticalPadding) {
                view.resources.getDimensionPixelSize(R.dimen.uwu_qsb_widget_vertical_padding)
            } else {
                0
            }
            PrismKyantGlass.apply(
                view,
                PrismKyantGlass.Scope.LAUNCHER_SEARCH,
                -1f,
                { view.background = createBackground(view.context, insetVerticalPadding, false) },
                !insetVerticalPadding,
                verticalInset,
            )
        } else {
            PrismKyantGlass.detach(view)
        }
    }

    /** Creates the common search bar background, optionally inset like the All Apps field. */
    @JvmStatic
    @JvmOverloads
    fun createBackground(
        context: Context,
        insetVerticalPadding: Boolean = false,
        glass: Boolean = false,
    ): Drawable {
        val prefs = LauncherPrefs.get(context)
        val themed = prefs.get(LauncherPrefs.HOTSEAT_QSB_THEMED)
        val nightMode = context.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val baseColor = if (themed) {
            Themes.getColorBackgroundFloating(context)
        } else if (nightMode) {
            0xFF202124.toInt()
        } else {
            Color.WHITE
        }
        val alpha = (prefs.get(LauncherPrefs.HOTSEAT_QSB_ALPHA) * 2.55f).roundToInt()
        val shape = GradientDrawable().apply {
            setColor(
                Color.argb(
                    if (glass) 0 else alpha,
                    Color.red(baseColor),
                    Color.green(baseColor),
                    Color.blue(baseColor),
                ),
            )
            val height = context.resources.getDimension(R.dimen.uwu_qsb_widget_height)
            val verticalPadding = context.resources
                .getDimension(R.dimen.uwu_qsb_widget_vertical_padding)
            cornerRadius = (height - 2 * verticalPadding) / 2 *
                prefs.get(LauncherPrefs.HOTSEAT_QSB_CORNER_RADIUS)

            val strokeWidth = prefs.get(LauncherPrefs.HOTSEAT_QSB_STROKE_WIDTH)
            if (!glass && strokeWidth > 0f) {
                val configuredStrokeColor = prefs.get(LauncherPrefs.HOTSEAT_QSB_STROKE_COLOR)
                setStroke(
                    strokeWidth.roundToInt(),
                    if (configuredStrokeColor == 0) Themes.getColorAccent(context)
                    else configuredStrokeColor,
                )
            }
        }

        if (!insetVerticalPadding) return shape
        val padding = context.resources
            .getDimensionPixelSize(R.dimen.uwu_qsb_widget_vertical_padding)
        return InsetDrawable(shape, 0, padding, 0, padding)
    }
}

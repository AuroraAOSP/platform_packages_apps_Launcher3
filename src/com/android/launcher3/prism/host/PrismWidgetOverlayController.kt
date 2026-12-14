// SPDX-License-Identifier: Apache-2.0
package com.android.launcher3.prism.host

import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.graphics.Rect
import android.os.Bundle
import android.os.UserHandle
import android.os.UserManager
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.android.launcher3.Launcher
import com.android.launcher3.widget.LauncherAppWidgetProviderInfo
import com.aurora.prism.launcher.host.PrismWidgetInfo
import java.util.concurrent.ConcurrentHashMap

class PrismWidgetOverlayController(private val launcher: Launcher) {

    companion object {
        private const val TAG = "PrismWidgetOverlay"
        private const val MAX_WIDGETS_PER_GUEST = 16
    }

    private data class WidgetPlacement(
        val appWidgetId: Int,
        var pageIndex: Int,
        var boundsPx: Rect,
        var alpha: Float,
        val view: AppWidgetHostView,
    )

    private val appWidgetManager: AppWidgetManager = AppWidgetManager.getInstance(launcher.applicationContext)
    private val userManager: UserManager = launcher.applicationContext.getSystemService(UserManager::class.java)
    private val placements = ConcurrentHashMap<Int, WidgetPlacement>()
    private var overlayLayer: FrameLayout? = null
    private var lastPageIndex: Int = 0
    private var lastScrollOffsetPx: Float = 0f
    private var lastPageWidthPx: Float = 0f

    fun attachOverlayLayer() {
        if (overlayLayer != null) return
        val layer = FrameLayout(launcher).apply {
            clipChildren = true
            clipToPadding = false
            visibility = View.GONE
        }
        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        launcher.dragLayer.addView(layer, lp)
        overlayLayer = layer
    }

    fun setVisible(visible: Boolean) {
        launcher.runOnUiThread {
            overlayLayer?.visibility = if (visible) View.VISIBLE else View.GONE
        }
    }

    fun getAvailableWidgets(): MutableList<PrismWidgetInfo> {
        val out = ArrayList<PrismWidgetInfo>()
        try {
            val pm = launcher.packageManager
            for (user in userManager.userProfiles) {
                val providers = appWidgetManager.getInstalledProvidersForProfile(user)
                for (info in providers) {
                    out.add(
                        PrismWidgetInfo(
                            providerPackage = info.provider.packageName,
                            providerClass = info.provider.className,
                            label = info.loadLabel(pm)?.toString().orEmpty(),
                            userId = user.identifier,
                            minWidthDp = info.minWidth,
                            minHeightDp = info.minHeight,
                            targetCellWidth = info.targetCellWidth.coerceIn(1, 5),
                            targetCellHeight = info.targetCellHeight.coerceIn(1, 5),
                        )
                    )
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "getAvailableWidgets failed", t)
        }
        return out
    }

    fun allocateAndBindWidget(providerPkg: String, providerClass: String, userId: Int): Int {
        if (placements.size >= MAX_WIDGETS_PER_GUEST) {
            Log.w(TAG, "Widget limit ($MAX_WIDGETS_PER_GUEST) reached for Guest")
            return AppWidgetManager.INVALID_APPWIDGET_ID
        }
        return try {
            val holder = launcher.appWidgetHolder
            val widgetId = holder.allocateAppWidgetId()
            val comp = ComponentName(providerPkg, providerClass)
            val user = resolveUser(userId)
            val bound = appWidgetManager.bindAppWidgetIdIfAllowed(widgetId, user, comp, Bundle.EMPTY)
            if (!bound) {
                holder.deleteAppWidgetId(widgetId)
                Log.w(TAG, "bindAppWidgetIdIfAllowed returned false for $comp")
                return AppWidgetManager.INVALID_APPWIDGET_ID
            }
            widgetId
        } catch (t: Throwable) {
            Log.w(TAG, "allocateAndBindWidget failed for $providerPkg/$providerClass", t)
            AppWidgetManager.INVALID_APPWIDGET_ID
        }
    }

    fun placeWidgetOverlay(appWidgetId: Int, pageIndex: Int, boundsPx: Rect, alpha: Float): Boolean {
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID || boundsPx.isEmpty) return false
        val info: AppWidgetProviderInfo = appWidgetManager.getAppWidgetInfo(appWidgetId) ?: return false
        launcher.runOnUiThread {
            attachOverlayLayer()
            val layer = overlayLayer ?: return@runOnUiThread
            val existing = placements[appWidgetId]
            val view: AppWidgetHostView = if (existing != null) {
                existing.pageIndex = pageIndex
                existing.boundsPx = Rect(boundsPx)
                existing.alpha = alpha.coerceIn(0f, 1f)
                existing.view
            } else {
                val created = createHostViewCompat(appWidgetId, info) ?: return@runOnUiThread
                placements[appWidgetId] = WidgetPlacement(
                    appWidgetId = appWidgetId,
                    pageIndex = pageIndex,
                    boundsPx = Rect(boundsPx),
                    alpha = alpha.coerceIn(0f, 1f),
                    view = created,
                )
                layer.addView(created)
                created
            }

            val lp = FrameLayout.LayoutParams(boundsPx.width(), boundsPx.height()).apply {
                leftMargin = boundsPx.left
                topMargin = boundsPx.top
            }
            view.layoutParams = lp
            view.alpha = alpha.coerceIn(0f, 1f)

            val density = launcher.resources.displayMetrics.density
            val wDp = (boundsPx.width() / density).toInt().coerceAtLeast(40)
            val hDp = (boundsPx.height() / density).toInt().coerceAtLeast(40)
            view.updateAppWidgetSize(Bundle.EMPTY, wDp, hDp, wDp, hDp)
            applyViewportTransforms()
        }
        return true
    }

    private fun createHostViewCompat(appWidgetId: Int, info: AppWidgetProviderInfo): AppWidgetHostView? {
        val holder = launcher.appWidgetHolder
        val launcherInfo = LauncherAppWidgetProviderInfo.fromProviderInfo(launcher, info)
        return runCatching {
            val m = holder.javaClass.getMethod(
                "createView",
                Int::class.javaPrimitiveType,
                LauncherAppWidgetProviderInfo::class.java,
            )
            m.invoke(holder, appWidgetId, launcherInfo) as? AppWidgetHostView
        }.getOrNull() ?: runCatching {
            val m = holder.javaClass.getMethod(
                "createView",
                Context::class.java,
                Int::class.javaPrimitiveType,
                LauncherAppWidgetProviderInfo::class.java,
            )
            m.invoke(holder, launcher, appWidgetId, launcherInfo) as? AppWidgetHostView
        }.getOrNull()
    }

    fun updateWidgetViewport(currentPageIndex: Int, scrollOffsetPx: Float, pageWidthPx: Float) {
        lastPageIndex = currentPageIndex
        lastScrollOffsetPx = scrollOffsetPx
        lastPageWidthPx = pageWidthPx
        launcher.runOnUiThread { applyViewportTransforms() }
    }

    fun removeWidget(appWidgetId: Int) {
        val removed = placements.remove(appWidgetId)
        launcher.runOnUiThread {
            removed?.view?.let { v -> (v.parent as? ViewGroup)?.removeView(v) }
            try {
                launcher.appWidgetHolder.deleteAppWidgetId(appWidgetId)
            } catch (_: Throwable) {
            }
        }
    }

    fun releaseAll() {
        placements.clear()
        launcher.runOnUiThread {
            overlayLayer?.removeAllViews()
            overlayLayer?.let { (it.parent as? ViewGroup)?.removeView(it) }
            overlayLayer = null
        }
    }

    private fun applyViewportTransforms() {
        val pageW = if (lastPageWidthPx > 0f) lastPageWidthPx else (overlayLayer?.width?.toFloat() ?: 0f)
        for (p in placements.values) {
            val dx = (p.pageIndex - lastPageIndex) * pageW - lastScrollOffsetPx
            p.view.translationX = dx
            val visible = pageW <= 0f || (p.boundsPx.right + dx > -40f && p.boundsPx.left + dx < pageW + 40f)
            p.view.visibility = if (visible) View.VISIBLE else View.INVISIBLE
        }
    }

    private fun resolveUser(userId: Int): UserHandle {
        for (u in userManager.userProfiles) {
            if (u.identifier == userId) return u
        }
        return android.os.Process.myUserHandle()
    }
}

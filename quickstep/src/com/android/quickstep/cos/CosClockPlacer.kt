/*
 * Copyright (C) 2026 The PenguinOS Project
 * Copyright (C) 2026 AuroraAOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.quickstep.cos

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.Workspace
import com.android.launcher3.cos.CosClock
import com.android.launcher3.cos.LockscreenClockWidget
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.uioverrides.QuickstepLauncher
import com.android.launcher3.widget.LauncherAppWidgetProviderInfo.CUSTOM_WIDGET_PACKAGE
import com.android.launcher3.widget.custom.CustomWidgetManager
import com.android.quickstep.SystemUiProxy
import java.util.function.Predicate

/**
 * Keeps the lockscreen clock widget on the home screen while Prism's ColorOS-style continuous
 * clock unlock animation is enabled, hot-reloads on `org.prismengine.action.THEME_CHANGED`, and
 * caches live StatusBar `R.id.clock` metrics broadcast by SystemUI.
 */
class CosClockPlacer(private val launcher: QuickstepLauncher) {
    private val main = Handler(Looper.getMainLooper())
    private val prefs = launcher.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val provider = ComponentName(CUSTOM_WIDGET_PACKAGE, LockscreenClockWidget.id)
    private val isClock = Predicate<ItemInfo?> {
        it is LauncherAppWidgetInfo && it.providerName == provider
    }
    private var unlock: CosClockUnlock? = null
    private var enabled = CosClock.isEnabled(launcher)
    private val retry = Runnable { sync() }
    private var registered = false

    private val themeReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == CosClockUnlock.ACTION_STATUS_BAR_CLOCK_SNAPSHOT) {
                    CosClockUnlock.updateStatusBarClockSnapshot(intent)
                    return
                }
                CosClock.invalidateConfig()
                val now = CosClock.isEnabled(launcher)
                if (now == enabled) return
                enabled = now
                registerUnlock()
                sync()
            }
        }

    val unlockController: CosClockUnlock?
        get() = unlock

    fun start() {
        if (!registered) {
            runCatching {
                launcher.registerReceiver(
                    themeReceiver,
                    IntentFilter(ACTION_THEME_CHANGED).apply {
                        addAction(CosClockUnlock.ACTION_STATUS_BAR_CLOCK_SNAPSHOT)
                    },
                    Context.RECEIVER_EXPORTED,
                )
                registered = true
            }
        }
        registerUnlock()
        sync()
    }

    fun destroy() {
        main.removeCallbacks(retry)
        if (registered) {
            runCatching { launcher.unregisterReceiver(themeReceiver) }
            registered = false
        }
        if (unlock != null) {
            SystemUiProxy.INSTANCE.get(launcher)
                .setLauncherUnlockAnimationController(launcher.componentName.className, null)
            unlock = null
        }
    }

    private fun registerUnlock() {
        val proxy = SystemUiProxy.INSTANCE.get(launcher)
        val name = launcher.componentName.className
        if (enabled && unlock == null) {
            unlock = CosClockUnlock(launcher).also {
                proxy.setLauncherUnlockAnimationController(name, it)
            }
        } else if (!enabled && unlock != null) {
            proxy.setLauncherUnlockAnimationController(name, null)
            unlock = null
        }
    }

    fun sync() {
        main.removeCallbacks(retry)
        val workspace = launcher.workspace
        if (workspace == null || launcher.isWorkspaceLoading || workspace.pageCount == 0) {
            main.postDelayed(retry, RETRY_MS)
            return
        }
        val placed = prefs.getBoolean(KEY_PLACED, false)
        if (enabled && !placed) {
            if (hasClock(workspace) || place(workspace)) {
                prefs.edit().putBoolean(KEY_PLACED, true).apply()
            }
        } else if (!enabled && placed) {
            workspace.removeItemsByMatcher(isClock, false)
            launcher.modelWriter.deleteItemsFromDatabase(isClock, "Prism COS clock turned off")
            prefs.edit().putBoolean(KEY_PLACED, false).apply()
        }
    }

    private fun hasClock(workspace: Workspace<*>): Boolean {
        for (i in 0 until workspace.pageCount) {
            val page = workspace.getScreenWithId(workspace.getScreenIdForPageIndex(i)) ?: continue
            val children = page.shortcutsAndWidgets
            for (c in 0 until children.childCount) {
                if (isClock.test(children.getChildAt(c).tag as? ItemInfo)) return true
            }
        }
        return false
    }

    private fun place(workspace: Workspace<*>): Boolean {
        val widgets = CustomWidgetManager.INSTANCE.get(launcher)
        val info = widgets.getWidgetProvider(provider) ?: return false
        val id = widgets.allocateCustomAppWidgetId(provider)
        val spanX = info.spanX.coerceAtLeast(1)
        val spanY = info.spanY.coerceAtLeast(1)
        val cell = IntArray(2)
        val screenId =
            (0 until workspace.pageCount).firstNotNullOfOrNull { i ->
                val sid = workspace.getScreenIdForPageIndex(i)
                val layout = workspace.getScreenWithId(sid)
                if (layout != null && layout.findCellForSpan(cell, spanX, spanY)) sid else null
            } ?: return false
        val item =
            LauncherAppWidgetInfo(id, provider).apply {
                itemType = Favorites.ITEM_TYPE_CUSTOM_APPWIDGET
                this.spanX = spanX
                this.spanY = spanY
                minSpanX = info.minSpanX
                minSpanY = info.minSpanY
                sourceContainer = Favorites.CONTAINER_DESKTOP
            }
        launcher.modelWriter.addItemToDatabase(item, Favorites.CONTAINER_DESKTOP, screenId, cell[0], cell[1])
        val hostView = widgets.createView(launcher, info)
        hostView.tag = item
        workspace.addInScreen(hostView, item)
        hostView.post { unlock?.dispatchClockState() }
        return true
    }

    private companion object {
        const val PREFS = "cos_clock_placer"
        const val KEY_PLACED = "placed"
        const val ACTION_THEME_CHANGED = "org.prismengine.action.THEME_CHANGED"
        const val RETRY_MS = 500L
    }
}

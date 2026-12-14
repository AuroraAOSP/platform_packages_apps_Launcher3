// SPDX-License-Identifier: Apache-2.0
package com.android.launcher3.prism.host

import android.app.ActivityOptions
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.RemoteCallbackList
import android.os.UserHandle
import android.os.UserManager
import android.util.Log
import android.view.WindowInsetsController
import com.android.launcher3.Launcher
import com.android.launcher3.util.PackageUserKey
import com.aurora.prism.launcher.host.IPrismHostCallback
import com.aurora.prism.launcher.host.IPrismLauncherHost
import com.aurora.prism.launcher.host.PrismAppInfo
import com.aurora.prism.launcher.host.PrismWidgetInfo
import java.io.IOException
import java.util.concurrent.Executors

class PrismLauncherHostBridge(
    private val launcher: Launcher,
    private val guestPackage: String,
    private val widgetProxy: PrismWidgetOverlayController,
) : IPrismLauncherHost.Stub() {

    companion object {
        private const val TAG = "PrismLauncherHostBridge"
        private const val PROTOCOL_VERSION = 2
        private const val MAX_KV_VALUE_CHARS = 131_072
    }

    private val appContext: Context = launcher.applicationContext
    private val launcherApps: LauncherApps = appContext.getSystemService(LauncherApps::class.java)
    private val userManager: UserManager = appContext.getSystemService(UserManager::class.java)
    private val wallpaperManager: WallpaperManager = WallpaperManager.getInstance(appContext)
    private val callbacks = RemoteCallbackList<IPrismHostCallback>()
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val kvPrefs = appContext.getSharedPreferences("prism_guest_kv_$guestPackage", Context.MODE_PRIVATE)

    override fun getProtocolVersion(): Int = PROTOCOL_VERSION

    override fun getInstalledApps(): MutableList<PrismAppInfo> {
        val result = ArrayList<PrismAppInfo>()
        try {
            for (user in userManager.userProfiles) {
                val uid = user.identifier
                for (info in launcherApps.getActivityList(null, user)) {
                    val pkg = info.componentName.packageName
                    val isSys = (info.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                    result.add(
                        PrismAppInfo(
                            packageName = pkg,
                            className = info.componentName.className,
                            label = info.label?.toString().orEmpty(),
                            userId = uid,
                            badgeCount = getNotificationCount(pkg, uid),
                            isSystem = isSys,
                        )
                    )
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "getInstalledApps failed", t)
        }
        return result
    }

    override fun launchApp(packageName: String?, className: String?, userId: Int, sourceBounds: Rect?): Boolean {
        if (packageName.isNullOrBlank() || className.isNullOrBlank()) return false
        return try {
            val comp = ComponentName(packageName, className)
            val user = resolveUser(userId)
            val opts = if (sourceBounds != null && !sourceBounds.isEmpty) {
                ActivityOptions.makeClipRevealAnimation(
                    launcher.dragLayer, sourceBounds.left, sourceBounds.top,
                    sourceBounds.width(), sourceBounds.height(),
                ).toBundle()
            } else null
            launcherApps.startMainActivity(comp, user, sourceBounds, opts)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "launchApp failed for $packageName/$className", t)
            false
        }
    }

    override fun launchShortcut(packageName: String?, shortcutId: String?, userId: Int): Boolean {
        if (packageName.isNullOrBlank() || shortcutId.isNullOrBlank()) return false
        return try {
            launcherApps.startShortcut(packageName, shortcutId, null, null, resolveUser(userId))
            true
        } catch (t: Throwable) {
            Log.w(TAG, "launchShortcut failed for $packageName:$shortcutId", t)
            false
        }
    }

    override fun openSystemSearch() {
        launcher.runOnUiThread {
            try { launcher.startSearch(null, false, null, true) } catch (t: Throwable) { Log.w(TAG, "openSystemSearch failed", t) }
        }
    }

    override fun expandNotifications() {
        try {
            val sbm = appContext.getSystemService("statusbar")
            Class.forName("android.app.StatusBarManager").getMethod("expandNotificationsPanel").invoke(sbm)
        } catch (t: Throwable) { Log.w(TAG, "expandNotifications failed", t) }
    }

    override fun openWallpaperPicker() {
        launcher.runOnUiThread {
            try { launcher.startActivity(Intent(Intent.ACTION_SET_WALLPAPER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            catch (t: Throwable) { Log.w(TAG, "openWallpaperPicker failed", t) }
        }
    }

    override fun setSystemBarsAppearance(lightStatusBars: Boolean, lightNavBars: Boolean) {
        launcher.runOnUiThread {
            try {
                val controller = launcher.window?.insetsController ?: return@runOnUiThread
                val statusMask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                val navMask = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                controller.setSystemBarsAppearance(if (lightStatusBars) statusMask else 0, statusMask)
                controller.setSystemBarsAppearance(if (lightNavBars) navMask else 0, navMask)
            } catch (t: Throwable) { Log.w(TAG, "setSystemBarsAppearance failed", t) }
        }
    }

    override fun setWallpaperOffset(xOffset: Float, xStep: Float) {
        launcher.runOnUiThread {
            try {
                val token = launcher.window?.decorView?.windowToken ?: return@runOnUiThread
                wallpaperManager.setWallpaperOffsetSteps(xStep.coerceIn(0f, 1f), 1f)
                wallpaperManager.setWallpaperOffsets(token, xOffset.coerceIn(0f, 1f), 0.5f)
            } catch (_: Throwable) {}
        }
    }

    override fun setWallpaperBlur(blurRadiusDp: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        launcher.runOnUiThread {
            try {
                val px = (blurRadiusDp.coerceIn(0f, 60f) * launcher.resources.displayMetrics.density).toInt()
                launcher.window?.setBackgroundBlurRadius(px)
            } catch (_: Throwable) {}
        }
    }

    override fun getAvailableWidgets(): MutableList<PrismWidgetInfo> = widgetProxy.getAvailableWidgets()

    override fun allocateAndBindWidget(providerPackage: String?, providerClass: String?, userId: Int): Int {
        if (providerPackage.isNullOrBlank() || providerClass.isNullOrBlank()) return -1
        return widgetProxy.allocateAndBindWidget(providerPackage, providerClass, userId)
    }

    override fun placeWidgetOverlay(appWidgetId: Int, pageIndex: Int, boundsPx: Rect?, alpha: Float): Boolean {
        if (boundsPx == null) return false
        return widgetProxy.placeWidgetOverlay(appWidgetId, pageIndex, boundsPx, alpha)
    }

    override fun updateWidgetViewport(currentPageIndex: Int, scrollOffsetPx: Float, pageWidthPx: Float) {
        widgetProxy.updateWidgetViewport(currentPageIndex, scrollOffsetPx, pageWidthPx)
    }

    override fun removeWidget(appWidgetId: Int) = widgetProxy.removeWidget(appWidgetId)

    override fun getNotificationCount(packageName: String?, userId: Int): Int {
        if (packageName.isNullOrBlank()) return 0
        return try {
            val key = PackageUserKey(packageName, resolveUser(userId))
            launcher.popupDataProvider?.getDotInfoForPackage(key)?.notificationCount ?: 0
        } catch (_: Throwable) { 0 }
    }

    override fun openAppIcon(packageName: String?, className: String?, userId: Int, sizePx: Int): ParcelFileDescriptor? {
        if (packageName.isNullOrBlank() || className.isNullOrBlank()) return null
        val targetSize = sizePx.coerceIn(32, 256)
        return try {
            val user = resolveUser(userId)
            val intent = Intent(Intent.ACTION_MAIN).setComponent(ComponentName(packageName, className))
            val info = launcherApps.resolveActivity(intent, user) ?: return null
            val drawable = info.getBadgedIcon(appContext.resources.displayMetrics.densityDpi)
            val bmp = drawableToBitmap(drawable, targetSize)
            val pipe = ParcelFileDescriptor.createPipe()
            ioExecutor.execute {
                runCatching {
                    ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { out ->
                        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                    }
                }.also {
                    bmp.recycle()
                }
            }
            pipe[0]
        } catch (e: IOException) { null } catch (_: Throwable) { null }
    }

    override fun readState(key: String?): String? =
        if (key.isNullOrBlank()) null else kvPrefs.getString(key, null)

    override fun writeState(key: String?, value: String?) {
        if (key.isNullOrBlank()) return
        if (value == null) { kvPrefs.edit().remove(key).apply(); return }
        if (value.length > MAX_KV_VALUE_CHARS) return
        kvPrefs.edit().putString(key, value).apply()
    }

    override fun registerCallback(callback: IPrismHostCallback?) { if (callback != null) callbacks.register(callback) }
    override fun unregisterCallback(callback: IPrismHostCallback?) { if (callback != null) callbacks.unregister(callback) }

    fun dispatchAppsChanged() = broadcast { it.onAppsChanged() }
    fun dispatchBadgeChanged(pkg: String, userId: Int, count: Int) = broadcast { it.onBadgeChanged(pkg, userId, count) }
    fun dispatchThemeConfigChanged(isNight: Boolean, accentColor: Int) = broadcast { it.onThemeConfigChanged(isNight, accentColor) }

    fun release() {
        callbacks.kill()
        ioExecutor.shutdownNow()
    }

    private inline fun broadcast(crossinline action: (IPrismHostCallback) -> Unit) {
        val count = callbacks.beginBroadcast()
        try {
            for (i in 0 until count) { try { action(callbacks.getBroadcastItem(i)) } catch (_: Throwable) {} }
        } finally { callbacks.finishBroadcast() }
    }

    private fun resolveUser(userId: Int): UserHandle {
        for (u in userManager.userProfiles) if (u.identifier == userId) return u
        return Process.myUserHandle()
    }

    private fun drawableToBitmap(drawable: Drawable, sizePx: Int): Bitmap {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, sizePx, sizePx)
        drawable.draw(canvas)
        return bmp
    }
}

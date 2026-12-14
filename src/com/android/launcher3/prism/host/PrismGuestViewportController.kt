// SPDX-License-Identifier: Apache-2.0
package com.android.launcher3.prism.host

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.statemanager.StateManager
import com.aurora.prism.launcher.host.IPrismGuestSurfaceService

class PrismGuestViewportController(private val launcher: Launcher) :
    SurfaceHolder.Callback,
    StateManager.StateListener<LauncherState> {

    companion object { private const val TAG = "PrismGuestViewport" }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val widgetProxy = PrismWidgetOverlayController(launcher)
    private var surfaceView: SurfaceView? = null
    private var activeSpec: PrismHostConfig.Spec? = null
    private var guestService: IPrismGuestSurfaceService? = null
    private var guestBinder: IBinder? = null
    private var hostBridge: PrismLauncherHostBridge? = null
    private var bound = false
    private var surfaceReady = false
    private var guestAttached = false
    private var surfaceWidth = 0
    private var surfaceHeight = 0

    private val crashTimestamps = ArrayDeque<Long>()
    private var trippedGeneration: Long = Long.MIN_VALUE

    private val attachTimeoutRunnable = Runnable {
        if (!guestAttached) recordCrashAndFallback()
    }

    private val deathRecipient = IBinder.DeathRecipient {
        mainHandler.post { recordCrashAndFallback() }
    }

    private val themeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            PrismHostConfig.invalidate()
            refreshFromConfig()
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (service == null) { recordCrashAndFallback(); return }
            guestBinder = service
            guestService = IPrismGuestSurfaceService.Stub.asInterface(service)
            try { service.linkToDeath(deathRecipient, 0) } catch (_: Throwable) { recordCrashAndFallback(); return }
            tryAttachGuestSurface()
        }
        override fun onServiceDisconnected(name: ComponentName?) = recordCrashAndFallback()
        override fun onBindingDied(name: ComponentName?) = recordCrashAndFallback()
    }

    fun attachToLauncher() {
        launcher.registerReceiver(themeReceiver, IntentFilter(PrismHostConfig.ACTION_THEME_CHANGED), Context.RECEIVER_EXPORTED)
        launcher.stateManager.addStateListener(this)
        refreshFromConfig()
    }

    fun onResume() { refreshFromConfig(); sendLifecycle(IPrismGuestSurfaceService.LIFECYCLE_RESUME) }
    fun onPause() { sendLifecycle(IPrismGuestSurfaceService.LIFECYCLE_PAUSE) }
    fun onHomeKey() { sendLifecycle(IPrismGuestSurfaceService.LIFECYCLE_HOME_KEY) }
    fun onBackKey(): Boolean {
        if (!guestAttached) return false
        sendLifecycle(IPrismGuestSurfaceService.LIFECYCLE_BACK_KEY)
        return true
    }

    fun destroy() {
        try { launcher.unregisterReceiver(themeReceiver) } catch (_: Throwable) {}
        try { launcher.stateManager.removeStateListener(this) } catch (_: Throwable) {}
        teardownGuest(restoreStock = true)
    }

    override fun onStateTransitionStart(toState: LauncherState) {
        if (!guestAttached) return
        try { guestService?.onSystemTransition(mapStateCode(toState), 0f) } catch (_: Throwable) {}
        if (toState != LauncherState.NORMAL) {
            surfaceView?.visibility = View.INVISIBLE
            widgetProxy.setVisible(false)
        }
    }

    override fun onStateTransitionComplete(finalState: LauncherState) {
        if (!guestAttached) return
        try { guestService?.onSystemTransition(mapStateCode(finalState), 1f) } catch (_: Throwable) {}
        val showGuest = (finalState == LauncherState.NORMAL)
        surfaceView?.visibility = if (showGuest) View.VISIBLE else View.INVISIBLE
        widgetProxy.setVisible(showGuest)
    }

    private fun mapStateCode(state: LauncherState): Int = when (state) {
        LauncherState.OVERVIEW -> IPrismGuestSurfaceService.STATE_OVERVIEW
        LauncherState.ALL_APPS -> IPrismGuestSurfaceService.STATE_ALL_APPS
        else -> IPrismGuestSurfaceService.STATE_NORMAL
    }

    fun refreshFromConfig() {
        val spec = PrismHostConfig.current()
        if (spec == null || !spec.enabled || spec.guestComponent == null) { teardownGuest(true); return }
        if (trippedGeneration == spec.generation) { teardownGuest(true); return }
        if (activeSpec?.guestComponent == spec.guestComponent && bound) return
        teardownGuest(true)
        activeSpec = spec
        ensureSurfaceView(spec.transparentBackdrop)
        widgetProxy.attachOverlayLayer()
        bindGuest(spec)
    }

    private fun ensureSurfaceView(transparent: Boolean) {
        if (surfaceView != null) return
        val sv = SurfaceView(launcher).apply {
            setZOrderOnTop(false)
            if (transparent) holder.setFormat(PixelFormat.TRANSLUCENT)
            holder.addCallback(this@PrismGuestViewportController)
            visibility = View.INVISIBLE
        }
        launcher.dragLayer.addView(sv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        surfaceView = sv
    }

    private fun bindGuest(spec: PrismHostConfig.Spec) {
        val comp = spec.guestComponent ?: return
        hostBridge = PrismLauncherHostBridge(launcher, comp.packageName, widgetProxy)
        val intent = Intent(PrismHostConfig.ACTION_LAUNCHER_GUEST_SURFACE).setComponent(comp)
        mainHandler.removeCallbacks(attachTimeoutRunnable)
        mainHandler.postDelayed(attachTimeoutRunnable, spec.attachTimeoutMs)
        try {
            bound = launcher.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)
            if (!bound) recordCrashAndFallback()
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to bind Guest service $comp", t)
            recordCrashAndFallback()
        }
    }

    private fun tryAttachGuestSurface() {
        val sv = surfaceView ?: return
        val svc = guestService ?: return
        val bridge = hostBridge ?: return
        if (!surfaceReady || surfaceWidth <= 0 || surfaceHeight <= 0) return
        val hostToken = sv.hostToken ?: return
        val displayId = sv.display?.displayId ?: 0
        try {
            val pkg = svc.attachSurface(hostToken, displayId, surfaceWidth, surfaceHeight, bridge)
            if (pkg == null) { recordCrashAndFallback(); return }
            mainHandler.removeCallbacks(attachTimeoutRunnable)
            sv.setChildSurfacePackage(pkg)
            val isNormal = launcher.stateManager.state == LauncherState.NORMAL
            sv.visibility = if (isNormal) View.VISIBLE else View.INVISIBLE
            widgetProxy.setVisible(isNormal)
            setStockLauncherVisible(false)
            guestAttached = true
        } catch (t: Throwable) {
            Log.e(TAG, "attachSurface threw exception", t)
            recordCrashAndFallback()
        }
    }

    private fun sendLifecycle(event: Int) {
        if (!guestAttached) return
        try { guestService?.onLifecycleEvent(event) } catch (_: Throwable) { recordCrashAndFallback() }
    }

    private fun recordCrashAndFallback() {
        val spec = activeSpec
        val now = SystemClock.uptimeMillis()
        if (spec != null) {
            crashTimestamps.addLast(now)
            while (crashTimestamps.isNotEmpty() && now - crashTimestamps.first() > spec.crashWindowMs) crashTimestamps.removeFirst()
            if (crashTimestamps.size >= spec.maxCrashesInWindow) trippedGeneration = spec.generation
        }
        teardownGuest(true)
    }

    private fun teardownGuest(restoreStock: Boolean) {
        mainHandler.removeCallbacks(attachTimeoutRunnable)
        guestAttached = false
        try { guestService?.detachSurface() } catch (_: Throwable) {}
        try { guestBinder?.unlinkToDeath(deathRecipient, 0) } catch (_: Throwable) {}
        guestBinder = null; guestService = null
        if (bound) { try { launcher.unbindService(serviceConnection) } catch (_: Throwable) {}; bound = false }
        hostBridge?.release(); hostBridge = null
        widgetProxy.releaseAll()
        surfaceView?.let { sv -> sv.visibility = View.GONE; (sv.parent as? ViewGroup)?.removeView(sv) }
        surfaceView = null; surfaceReady = false; activeSpec = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try { launcher.window?.setBackgroundBlurRadius(0) } catch (_: Throwable) {}
        }
        if (restoreStock) setStockLauncherVisible(true)
    }

    private fun setStockLauncherVisible(visible: Boolean) {
        val vis = if (visible) View.VISIBLE else View.INVISIBLE
        launcher.workspace?.visibility = vis
        launcher.hotseat?.visibility = vis
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
        val sv = surfaceView ?: return
        surfaceWidth = sv.width; surfaceHeight = sv.height
        tryAttachGuestSurface()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        surfaceReady = true; surfaceWidth = width; surfaceHeight = height
        if (guestAttached) {
            try { guestService?.resizeSurface(width, height) } catch (_: Throwable) { recordCrashAndFallback() }
        } else tryAttachGuestSurface()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) { surfaceReady = false }
}

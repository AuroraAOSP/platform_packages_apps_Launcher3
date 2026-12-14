// SPDX-License-Identifier: Apache-2.0
package com.android.launcher3.prism.host

import android.content.ComponentName
import android.os.SystemClock
import android.util.Log
import java.io.File
import org.json.JSONObject

object PrismHostConfig {
    private const val TAG = "PrismHostConfig"
    private const val ROOT = "/data/system/prism"
    private const val HOST_FILE = "$ROOT/active/system/launcher_host.json"
    private const val SAFE_MODE_FLAG = "$ROOT/safe_mode.flag"
    private const val GENERATION_FILE = "$ROOT/generation.txt"
    private const val POLL_MS = 1000L

    const val ACTION_LAUNCHER_GUEST_SURFACE = "com.aurora.prism.action.LAUNCHER_GUEST_SURFACE"
    const val ACTION_THEME_CHANGED = "com.aurora.prism.THEME_CHANGED"

    data class Spec(
        val schemaVersion: Int = 1,
        val enabled: Boolean = false,
        val guestComponent: ComponentName? = null,
        val attachTimeoutMs: Long = 2500L,
        val maxCrashesInWindow: Int = 3,
        val crashWindowMs: Long = 30_000L,
        val transparentBackdrop: Boolean = true,
        val generation: Long = 0L,
    )

    @Volatile private var cached: Spec? = null
    @Volatile private var lastCheckMs: Long = 0L
    @Volatile private var cachedGeneration: Long = Long.MIN_VALUE

    @JvmStatic
    fun invalidate() {
        lastCheckMs = 0L
        cachedGeneration = Long.MIN_VALUE
    }

    @JvmStatic
    fun current(): Spec? {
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
        cached = parse(gen)
        return cached
    }

    private fun readGeneration(): Long =
        try {
            File(GENERATION_FILE).readText().trim().toLongOrNull() ?: 0L
        } catch (_: Throwable) {
            0L
        }

    private fun parse(gen: Long): Spec? {
        val f = File(HOST_FILE)
        if (!f.isFile || f.length() > 65536L) return null
        return try {
            val root = JSONObject(f.readText())
            if (!root.optBoolean("enabled", false)) return null
            val rawComp = root.optString("guestComponent", "").trim()
            val comp = ComponentName.unflattenFromString(rawComp) ?: return null
            Spec(
                schemaVersion = root.optInt("schemaVersion", 1),
                enabled = true,
                guestComponent = comp,
                attachTimeoutMs = root.optLong("attachTimeoutMs", 2500L).coerceIn(500L, 10_000L),
                maxCrashesInWindow = root.optInt("maxCrashesInWindow", 3).coerceIn(1, 10),
                crashWindowMs = root.optLong("crashWindowMs", 30_000L).coerceIn(5_000L, 120_000L),
                transparentBackdrop = root.optBoolean("transparentBackdrop", true),
                generation = gen,
            )
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to parse system/launcher_host.json; keeping stock Launcher3", t)
            null
        }
    }
}

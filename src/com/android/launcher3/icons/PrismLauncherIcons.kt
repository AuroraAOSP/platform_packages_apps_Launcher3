// SPDX-License-Identifier: Apache-2.0
package com.android.launcher3.icons

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import java.io.File
import java.io.IOException
import org.json.JSONObject

/**
 * Launcher-side reader for the `system.icons.v1` channel: the Prism bridge stages
 * `/data/system/prism/active/icons/launcher_map.json` as `packageName -> file`, and this object
 * turns it into a drawable for the app icon.
 *
 * The parse only happens after a staged snapshot shows up; `launcher_map.json` is checked at most
 * once per [POLL_MS] so icon loads stay cheap. Any failure returns null and the caller falls back
 * to the installed icon pack or the stock icon.
 */
object PrismLauncherIcons {
    private const val TAG = "PrismLauncherIcons"
    private const val ROOT = "/data/system/prism"
    private const val ACTIVE = "$ROOT/active"
    private const val MAP_FILE = "$ACTIVE/icons/launcher_map.json"
    private const val SAFE_MODE_FLAG = "$ROOT/safe_mode.flag"
    private const val GENERATION_FILE = "$ROOT/generation.txt"
    private const val POLL_MS = 2000L

    private val bitmaps = LruCache<String, Bitmap>(128)

    @Volatile private var active = false
    @Volatile private var lastCheck = 0L
    @Volatile private var generation = Long.MIN_VALUE

    private var map: Map<String, String> = emptyMap()

    /** Returns the staged icon for [packageName], or null to keep the caller's default. */
    @JvmStatic
    fun iconFor(context: Context, packageName: String, iconDpi: Int): Drawable? {
        if (!maybeRefresh()) return null
        val path = map[packageName] ?: return null
        val bitmap = bitmaps.get(path) ?: (decode(path)?.also { bitmaps.put(path, it) } ?: return null)
        return BitmapDrawable(context.resources, bitmap).apply { setTargetDensity(iconDpi) }
    }

    /**
     * Cache-busting key: Launcher stores it with each app's persisted icon state, so a new
     * generation (or the channel switching off) invalidates the cached icon.
     */
    @JvmStatic
    fun stateKey(): String =
        if (maybeRefresh()) "prism-icons-$generation" else "prism-icons-off"

    /** True when a pack currently overrides at least one launcher icon. */
    @JvmStatic
    fun isActive(): Boolean = maybeRefresh()

    private fun maybeRefresh(): Boolean {
        val now = SystemClock.uptimeMillis()
        if (now - lastCheck < POLL_MS && (active || lastCheck != 0L)) {
            return active
        }
        lastCheck = now
        if (File(SAFE_MODE_FLAG).exists()) {
            disarm()
            return false
        }
        val current = readGeneration()
        if (current == generation) {
            return active
        }
        generation = current
        val parsed = parseMap()
        if (parsed.isEmpty()) {
            disarm()
            return false
        }
        map = parsed
        bitmaps.evictAll()
        active = true
        Log.i(TAG, "Prism launcher icons active (${parsed.size} entries, gen $current)")
        return true
    }

    private fun disarm() {
        if (active) {
            Log.i(TAG, "Prism launcher icons disabled")
        }
        active = false
        map = emptyMap()
        bitmaps.evictAll()
    }

    private fun readGeneration(): Long =
        try {
            File(GENERATION_FILE).readText().trim().toLongOrNull() ?: Long.MIN_VALUE
        } catch (_: IOException) {
            Long.MIN_VALUE
        }

    private fun parseMap(): Map<String, String> {
        val file = File(MAP_FILE)
        if (!file.isFile) return emptyMap()
        val dir = file.parentFile
        val result = linkedMapOf<String, String>()
        try {
            val root = JSONObject(file.readText())
            for (key in root.keys()) {
                val name = root.optString(key, null)?.takeIf { it.isNotEmpty() } ?: continue
                val staged = File(dir, name.substringAfterLast('/'))
                if (!staged.isFile) continue
                result[key] = staged.absolutePath
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to read Prism launcher icon map", e)
            return emptyMap()
        }
        return result
    }

    private fun decode(path: String): Bitmap? =
        try {
            BitmapFactory.decodeFile(path)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to decode Prism launcher icon $path", e)
            null
        }
}

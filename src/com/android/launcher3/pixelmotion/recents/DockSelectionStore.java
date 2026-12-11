/*
 * SPDX-FileCopyrightText: 2026 AuroraOS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.pixelmotion.recents;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;

import androidx.annotation.NonNull;

import com.android.launcher3.LauncherFiles;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Resolves the ordered list of apps shown in the Overview Dock.
 * Uses user-pinned packages first, then fills remaining slots up to `maxIcons` from launchable apps.
 */
public final class DockSelectionStore {
    public static final String PREF_PINNED_PACKAGES = "pref_pixel_recents_dock_packages";

    public static final class Entry {
        public final String packageName;
        public final CharSequence label;
        public final Drawable icon;
        public final Intent launchIntent;

        Entry(String packageName, CharSequence label, Drawable icon, Intent launchIntent) {
            this.packageName = packageName;
            this.label = label;
            this.icon = icon;
            this.launchIntent = launchIntent;
        }
    }

    private DockSelectionStore() {}

    @NonNull
    public static List<Entry> loadEntries(Context context, int maxIcons) {
        List<Entry> result = new ArrayList<>();
        if (context == null || maxIcons <= 0) return result;
        PackageManager pm = context.getPackageManager();
        Set<String> seen = new LinkedHashSet<>();
        String selfPkg = context.getPackageName();

        SharedPreferences prefs = context.getSharedPreferences(
                LauncherFiles.SHARED_PREFERENCES_KEY, Context.MODE_PRIVATE);
        String raw = prefs.getString(PREF_PINNED_PACKAGES, "");
        if (!TextUtils.isEmpty(raw)) {
            for (String token : raw.split(",")) {
                String pkg = token.trim();
                if (pkg.isEmpty() || pkg.equals(selfPkg) || !seen.add(pkg)) continue;
                Entry entry = resolvePackage(pm, pkg);
                if (entry != null) {
                    result.add(entry);
                    if (result.size() >= maxIcons) return result;
                }
            }
        }

        Intent query = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> activities = pm.queryIntentActivities(query, 0);
        if (activities != null) {
            for (ResolveInfo info : activities) {
                if (info.activityInfo == null) continue;
                String pkg = info.activityInfo.packageName;
                if (TextUtils.isEmpty(pkg) || pkg.equals(selfPkg) || !seen.add(pkg)) continue;
                Intent launch = pm.getLaunchIntentForPackage(pkg);
                if (launch == null) continue;
                CharSequence label = info.loadLabel(pm);
                Drawable icon = info.loadIcon(pm);
                result.add(new Entry(pkg, label != null ? label : pkg, icon, launch));
                if (result.size() >= maxIcons) break;
            }
        }
        return result;
    }

    public static void savePinnedPackages(Context context, List<String> packages) {
        if (context == null) return;
        SharedPreferences prefs = context.getSharedPreferences(
                LauncherFiles.SHARED_PREFERENCES_KEY, Context.MODE_PRIVATE);
        String joined = packages == null ? "" : TextUtils.join(",", packages);
        prefs.edit().putString(PREF_PINNED_PACKAGES, joined).apply();
    }

    private static Entry resolvePackage(PackageManager pm, String pkg) {
        try {
            Intent launch = pm.getLaunchIntentForPackage(pkg);
            if (launch == null) return null;
            ResolveInfo info = pm.resolveActivity(launch, 0);
            if (info == null) return null;
            CharSequence label = info.loadLabel(pm);
            Drawable icon = info.loadIcon(pm);
            return new Entry(pkg, label != null ? label : pkg, icon, launch);
        } catch (Throwable ignored) {
            return null;
        }
    }
}

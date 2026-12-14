// SPDX-License-Identifier: Apache-2.0
package com.aurora.prism.launcher.host;

import android.graphics.Rect;
import android.os.ParcelFileDescriptor;
import com.aurora.prism.launcher.host.IPrismHostCallback;
import com.aurora.prism.launcher.host.PrismAppInfo;
import com.aurora.prism.launcher.host.PrismWidgetInfo;

interface IPrismLauncherHost {
    int getProtocolVersion();

    List<PrismAppInfo> getInstalledApps();
    boolean launchApp(String packageName, String className, int userId, in Rect sourceBounds);
    boolean launchShortcut(String packageName, String shortcutId, int userId);
    int getNotificationCount(String packageName, int userId);
    ParcelFileDescriptor openAppIcon(String packageName, String className, int userId, int sizePx);

    void openSystemSearch();
    void expandNotifications();
    void openWallpaperPicker();
    void setSystemBarsAppearance(boolean lightStatusBars, boolean lightNavBars);
    void setWallpaperOffset(float xOffset, float xStep);
    void setWallpaperBlur(float blurRadiusDp);

    List<PrismWidgetInfo> getAvailableWidgets();
    int allocateAndBindWidget(String providerPackage, String providerClass, int userId);
    boolean placeWidgetOverlay(int appWidgetId, int pageIndex, in Rect boundsPx, float alpha);
    void updateWidgetViewport(int currentPageIndex, float scrollOffsetPx, float pageWidthPx);
    void removeWidget(int appWidgetId);

    String readState(String key);
    void writeState(String key, String value);
    void registerCallback(IPrismHostCallback callback);
    void unregisterCallback(IPrismHostCallback callback);
}

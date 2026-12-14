// SPDX-License-Identifier: Apache-2.0
package com.aurora.prism.launcher.host;

oneway interface IPrismHostCallback {
    void onAppsChanged();
    void onBadgeChanged(String packageName, int userId, int count);
    void onThemeConfigChanged(boolean isNightMode, int accentColor);
}

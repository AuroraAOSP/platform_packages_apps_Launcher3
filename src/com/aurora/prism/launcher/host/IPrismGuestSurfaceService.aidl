// SPDX-License-Identifier: Apache-2.0
package com.aurora.prism.launcher.host;

import android.os.IBinder;
import android.view.SurfaceControlViewHost;
import com.aurora.prism.launcher.host.IPrismLauncherHost;

interface IPrismGuestSurfaceService {
    const int LIFECYCLE_RESUME = 1;
    const int LIFECYCLE_PAUSE = 2;
    const int LIFECYCLE_HOME_KEY = 3;
    const int LIFECYCLE_BACK_KEY = 4;

    const int STATE_NORMAL = 0;
    const int STATE_OVERVIEW = 1;
    const int STATE_ALL_APPS = 2;

    SurfaceControlViewHost.SurfacePackage attachSurface(
        in IBinder hostToken,
        int displayId,
        int width,
        int height,
        in IPrismLauncherHost hostBridge);

    void resizeSurface(int width, int height);
    void onLifecycleEvent(int event);
    void onSystemTransition(int targetState, float progress);
    void detachSurface();
}

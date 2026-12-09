package li.gkd.aidl;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.ParcelFileDescriptor;
import li.gkd.aidl.ISystemSurfaceListener;
import li.gkd.aidl.IInstallResultListener;
import android.content.Intent;
import android.content.IntentSender;

interface IUserService {
    void destroy() = 16777114;
    Bitmap takeScreenshot(in Rect crop, int rotation) = 1;
    void setSystemSurfaceListener(ISystemSurfaceListener listener) = 2;
    IntentSender createInstallResultSender(in Intent launchIntent, String callingPackage, int userId, IInstallResultListener listener) = 3;
    @nullable String getAccessibilityWindowPackage(int windowId, int userId) = 4;
    void installPackage(
        in ParcelFileDescriptor apkFd,
        long apkSize,
        String packageName,
        String installerPackage,
        String sessionInstallerPackage,
        @nullable String marketPackage,
        int userId,
        in Intent launchIntent,
        IInstallResultListener listener
    ) = 5;
}

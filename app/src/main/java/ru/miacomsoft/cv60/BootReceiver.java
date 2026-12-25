package ru.miacomsoft.cv60;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * Starts the foreground camera service after boot when autostart is enabled.
 */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            return;
        }
        AppSettings settings = AppSettings.load(context);
        if (!settings.autostart) {
            return;
        }
        Intent service = new Intent(context, CameraService.class)
                .setAction(CameraService.ACTION_ENSURE);
        if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(service);
        } else {
            context.startService(service);
        }
    }
}

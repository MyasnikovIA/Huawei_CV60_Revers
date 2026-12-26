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
        if (intent == null) {
            return;
        }
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !"android.intent.action.QUICKBOOT_POWERON".equals(action)
                && !"com.htc.intent.action.QUICKBOOT_POWERON".equals(action)) {
            return;
        }
        AppSettings settings = AppSettings.load(context);
        if (!settings.autostart) {
            return;
        }
        // Запускаем Activity, чтобы приложение было на переднем плане:
        // Android 13 разрешает доступ к USB/камере и системный запрос
        // подтверждения; UsbPermissionService автоматически нажимает OK.
        try {
            Intent launch = new Intent(context, MainActivity.class);
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            context.startActivity(launch);
        } catch (RuntimeException ignored) {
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

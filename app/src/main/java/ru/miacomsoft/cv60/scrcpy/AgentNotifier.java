package ru.miacomsoft.cv60.scrcpy;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import ru.miacomsoft.cv60.MainActivity;

/**
 * Foreground/connection notifications for the Scrcpy agent, using only the
 * Android framework (the original ScrcpyProxy agent used AndroidX).
 */
public final class AgentNotifier {
    private static final String TAG = "ScrcpyAgentNotifier";
    public static final String ACTION_CONN_ACK = "ru.miacomsoft.scrcpy.CONN_ACK";
    public static final String EXTRA_SESSION = "session";
    public static final String EXTRA_ALLOW = "allow";
    public static final String EXTRA_FROM = "from";
    public static final String CHANNEL_STATUS = "agent_status";
    public static final String CHANNEL_REQUESTS = "agent_requests";
    public static final int NOTIF_ID_STATUS = 1001;
    public static final int NOTIF_ID_REQUEST_BASE = 2000;
    private static final int REQUEST_ID_RANGE = 1000;
    private static final Set<Integer> activeRequestIds = ConcurrentHashMap.newKeySet();

    private AgentNotifier() {
    }

    public static void ensureChannels(Context ctx) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm == null) {
            return;
        }
        NotificationChannel status = new NotificationChannel(CHANNEL_STATUS,
                "Scrcpy Agent", NotificationManager.IMPORTANCE_LOW);
        status.setDescription("Scrcpy relay agent");
        status.setShowBadge(false);
        status.enableVibration(false);
        NotificationChannel requests = new NotificationChannel(CHANNEL_REQUESTS,
                "Scrcpy Agent requests", NotificationManager.IMPORTANCE_HIGH);
        requests.setDescription("Scrcpy connection requests");
        nm.createNotificationChannel(status);
        nm.createNotificationChannel(requests);
    }

    public static boolean startForegroundConnecting(Service service, String host, int port) {
        return safeStartForeground(service, buildStatus(service,
                "Подключение к " + host + ":" + port + "..."));
    }

    public static boolean startForegroundConnected(Service service, String host) {
        return safeStartForeground(service, buildStatus(service,
                "Подключено к " + host));
    }

    public static boolean startForegroundDisconnected(Service service) {
        return safeStartForeground(service, buildStatus(service, "Scrcpy Agent не подключён"));
    }

    private static Notification buildStatus(Context ctx, String text) {
        PendingIntent open = PendingIntent.getActivity(ctx, 0,
                new Intent(ctx, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                pendingFlags());
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(ctx, CHANNEL_STATUS)
                : new Notification.Builder(ctx);
        builder.setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle("Scrcpy Agent")
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setContentIntent(open)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_PRIVATE);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            builder.setPriority(Notification.PRIORITY_LOW);
        }
        return builder.build();
    }

    private static boolean safeStartForeground(Service service, Notification notification) {
        try {
            service.startForeground(NOTIF_ID_STATUS, notification);
            return true;
        } catch (SecurityException e) {
            Log.e(TAG, "startForeground security: " + e.getMessage(), e);
        } catch (RuntimeException e) {
            Log.e(TAG, "startForeground failed: " + e.getMessage(), e);
        }
        return false;
    }

    public static void showConnRequest(Context ctx, String session, String from) {
        try {
            ensureChannels(ctx);
            int id = notifIdForSession(session);
            Intent deny = new Intent(ctx, AgentService.class)
                    .setAction(ACTION_CONN_ACK)
                    .putExtra(EXTRA_SESSION, session)
                    .putExtra(EXTRA_ALLOW, false)
                    .putExtra(EXTRA_FROM, from);
            Intent allow = new Intent(ctx, AgentService.class)
                    .setAction(ACTION_CONN_ACK)
                    .putExtra(EXTRA_SESSION, session)
                    .putExtra(EXTRA_ALLOW, true)
                    .putExtra(EXTRA_FROM, from);
            PendingIntent denyPi = ackIntent(ctx, 1, deny);
            PendingIntent allowPi = ackIntent(ctx, 2, allow);
            Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(ctx, CHANNEL_REQUESTS)
                    : new Notification.Builder(ctx);
            builder.setSmallIcon(android.R.drawable.stat_sys_warning)
                    .setContentTitle("Запрос подключения")
                    .setContentText("Клиент " + from + " хочет подключиться")
                    .setContentIntent(PendingIntent.getActivity(ctx, 0,
                            new Intent(ctx, MainActivity.class), pendingFlags()))
                    .setAutoCancel(true)
                    .addAction(0, "Отклонить", denyPi)
                    .addAction(0, "Разрешить", allowPi);
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                builder.setPriority(Notification.PRIORITY_HIGH);
            }
            NotificationManager nm = (NotificationManager) ctx.getSystemService(
                    Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(id, builder.build());
                activeRequestIds.add(id);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "showConnRequest failed: " + e.getMessage());
        }
    }

    private static PendingIntent ackIntent(Context ctx, int requestCode, Intent intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return PendingIntent.getForegroundService(ctx, requestCode, intent, pendingFlags());
        }
        return PendingIntent.getService(ctx, requestCode, intent, pendingFlags());
    }

    public static void cancelConnRequest(Context ctx, String session) {
        if (session == null || ctx == null) {
            return;
        }
        int id = notifIdForSession(session);
        NotificationManager nm = (NotificationManager) ctx.getSystemService(
                Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.cancel(id);
        }
        activeRequestIds.remove(id);
    }

    public static void cancelAllRequests(Context ctx) {
        if (ctx == null) {
            return;
        }
        NotificationManager nm = (NotificationManager) ctx.getSystemService(
                Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            for (Integer id : activeRequestIds) {
                nm.cancel(id);
            }
        }
        activeRequestIds.clear();
    }

    private static int notifIdForSession(String session) {
        int hash = session == null ? 0 : session.hashCode();
        return NOTIF_ID_REQUEST_BASE + (hash & 0x7fffffff) % REQUEST_ID_RANGE;
    }

    private static int pendingFlags() {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return flags;
    }
}

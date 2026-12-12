package app.castbridge;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * Keeps the app running while it casts: the phone itself serves the video to the TV, so the process must not be frozen
 * when the app goes to the background or the screen turns off. A foreground service (with its notification
 * "Casting to ...", a Stop action and a tap that opens the app) plus a partial wake lock for the CPU.
 */
public class CastKeepAliveService extends Service {
    private static final String CHANNEL_ID = "castbridge";
    private static final int NOTIFICATION_ID = 0xCA57;
    private static final String EXTRA_DEVICE = "device";
    private static final String ACTION_STOP_CASTING = "app.castbridge.STOP_CASTING";

    private PowerManager.WakeLock mWakeLock;

    static void start(Context context, String deviceName) {
        Intent intent = new Intent(context, CastKeepAliveService.class).putExtra(EXTRA_DEVICE, deviceName);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (RuntimeException e) {
            // Not allowed from the background (Android 12+, e.g. a session resumed by the system): cast anyway
        }
    }

    static void stop(Context context) {
        try {
            context.stopService(new Intent(context, CastKeepAliveService.class));
        } catch (RuntimeException e) {
            // not running
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP_CASTING.equals(intent.getAction())) {
            CastBridge.get(this).stopCasting(); // the session end stops this service
            return START_NOT_STICKY;
        }
        String device = intent != null ? intent.getStringExtra(EXTRA_DEVICE) : null;
        Notification notification = buildNotification(device);
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
        acquireWakeLock();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        releaseWakeLock();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private Notification buildNotification(String device) {
        NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && manager != null && manager.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID, getString(R.string.castbridge_cast),
                    NotificationManager.IMPORTANCE_LOW);
            channel.setShowBadge(false);
            manager.createNotificationChannel(channel);
        }

        int immutable = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        Intent open = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (open == null) {
            open = getPackageManager().getLeanbackLaunchIntentForPackage(getPackageName());
        }
        PendingIntent openApp = open == null ? null
                : PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | immutable);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, CastKeepAliveService.class).setAction(ACTION_STOP_CASTING),
                PendingIntent.FLAG_UPDATE_CURRENT | immutable);

        String title = device == null || device.isEmpty() ? getString(R.string.castbridge_cast)
                : getString(R.string.castbridge_casting_to, device);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        builder.setSmallIcon(R.drawable.action_cast)
                .setContentTitle(title)
                .setOngoing(true)
                .setShowWhen(false);
        if (Build.VERSION.SDK_INT >= 20) {
            builder.addAction(new Notification.Action.Builder(0, getString(R.string.castbridge_stop), stop).build());
        }
        if (openApp != null) {
            builder.setContentIntent(openApp);
        }
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return builder.build();
    }

    private void acquireWakeLock() {
        if (mWakeLock == null) {
            PowerManager power = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (power == null) {
                return;
            }
            mWakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "castbridge:casting");
            mWakeLock.setReferenceCounted(false);
        }
        if (!mWakeLock.isHeld()) {
            mWakeLock.acquire(6 * 60 * 60 * 1000L); // safety net: released on stop, at the latest after 6 hours
        }
    }

    private void releaseWakeLock() {
        if (mWakeLock != null && mWakeLock.isHeld()) {
            mWakeLock.release();
        }
    }
}

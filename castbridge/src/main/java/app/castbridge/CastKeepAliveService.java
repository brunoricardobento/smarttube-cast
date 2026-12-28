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
import android.net.Uri;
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
    private static final String EXTRA_VIDEO_ID = "video_id";
    private static final String EXTRA_TITLE = "title";
    private static volatile CastKeepAliveService sRunning;
    private String mDevice;
    private String mVideoId;
    private String mTitle;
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

    /** The video now on the TV: the notification shows its title, and a tap opens it in the app */
    static void showVideo(Context context, String deviceName, String videoId, String title) {
        CastKeepAliveService running = sRunning;
        if (running != null) {
            running.refresh(deviceName, videoId, title); // no new start: may be called from the background
            return;
        }
        Intent intent = new Intent(context, CastKeepAliveService.class).putExtra(EXTRA_DEVICE, deviceName)
                .putExtra(EXTRA_VIDEO_ID, videoId).putExtra(EXTRA_TITLE, title);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (RuntimeException e) {
            // not allowed from the background
        }
    }

    private void refresh(String deviceName, String videoId, String title) {
        if (deviceName != null && !deviceName.isEmpty()) {
            mDevice = deviceName;
        }
        mVideoId = videoId;
        mTitle = title;
        NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) {
            manager.notify(NOTIFICATION_ID, buildNotification(mDevice));
        }
    }

    /** Opens the player of videoId again (the app opens YouTube links itself), else the app */
    static Intent openIntent(Context context, String videoId) {
        Intent open = null;
        if (videoId != null) {
            open = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=" + videoId))
                    .setPackage(context.getPackageName()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(VideoHandOff.EXTRA_OWN, true);
            if (context.getPackageManager().resolveActivity(open, 0) == null) {
                open = null;
            }
        }
        if (open == null) {
            open = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        }
        if (open == null) {
            open = context.getPackageManager().getLeanbackLaunchIntentForPackage(context.getPackageName());
        }
        return open;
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
        if (intent != null) {
            String device = intent.getStringExtra(EXTRA_DEVICE);
            if (device != null && !device.isEmpty()) {
                mDevice = device;
            }
            if (intent.hasExtra(EXTRA_VIDEO_ID)) {
                mVideoId = intent.getStringExtra(EXTRA_VIDEO_ID);
                mTitle = intent.getStringExtra(EXTRA_TITLE);
            }
        }
        sRunning = this;
        Notification notification = buildNotification(mDevice);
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
        sRunning = null;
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
        Intent open = openIntent(this, mVideoId);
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
                .setContentText(mTitle)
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

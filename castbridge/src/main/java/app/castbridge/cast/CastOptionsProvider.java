package app.castbridge.cast;

import android.content.Context;
import android.os.Build;

import com.google.android.gms.cast.CastMediaControlIntent;
import com.google.android.gms.cast.framework.CastOptions;
import com.google.android.gms.cast.framework.OptionsProvider;
import com.google.android.gms.cast.framework.SessionProvider;
import com.google.android.gms.cast.framework.media.CastMediaOptions;

import java.lang.reflect.Method;
import java.util.List;

/**
 * Cast setup, read by the Cast framework through the manifest meta-data: the Default Media Receiver, so there is no
 * receiver app of our own to register or host.
 * <p>
 * No Cast notification for now: SmartTube's stbeta/ststable builds target API 34, and the notification service of
 * play-services-cast-framework 21.3 starts in the foreground without a service type, which Android 14 refuses.
 * The player's own controls drive the TV. To bring it back, move to 21.4+ (needs androidx.core 1.10, which SmartTube
 * currently forces down to 1.9).
 */
public final class CastOptionsProvider implements OptionsProvider {
    @Override
    public CastOptions getCastOptions(Context context) {
        CastMediaOptions mediaOptions = new CastMediaOptions.Builder()
                .setNotificationOptions(null)
                .build();

        CastOptions.Builder builder = new CastOptions.Builder()
                .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
                .setCastMediaOptions(mediaOptions)
                .setStopReceiverApplicationWhenEndingSession(true);

        // Lists Cast devices in Android's own output switcher too (Android 11+). Not in every framework version:
        // called by name so the build does not depend on it.
        if (Build.VERSION.SDK_INT >= 30) {
            invokeIfPresent(builder, "setRemoteToLocalEnabled", true);
        }

        return builder.build();
    }

    @Override
    public List<SessionProvider> getAdditionalSessionProviders(Context context) {
        return null;
    }

    static void invokeIfPresent(Object target, String method, boolean value) {
        try {
            Method m = target.getClass().getMethod(method, boolean.class);
            m.invoke(target, value);
        } catch (Exception ignored) {
        }
    }
}

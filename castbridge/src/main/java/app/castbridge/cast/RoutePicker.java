package app.castbridge.cast;

import android.app.Activity;
import android.os.Build;
import android.util.Log;
import android.view.ContextThemeWrapper;

import androidx.mediarouter.app.MediaRouteChooserDialog;
import androidx.mediarouter.app.MediaRouteControllerDialog;
import androidx.mediarouter.media.MediaRouteSelector;
import androidx.mediarouter.media.MediaRouter;

import com.google.android.gms.cast.CastMediaControlIntent;
import com.google.android.gms.cast.framework.CastContext;
import com.google.android.gms.cast.framework.CastSession;

import java.lang.reflect.Method;

/**
 * Android's output picker (androidx.mediarouter), opened from a leanback player button instead of a MediaRouteButton:
 * the list of Cast devices to choose from, or, while casting, the dialog with the device's volume and "Stop casting".
 */
public final class RoutePicker {
    private static final String TAG = "CastBridge.Picker";

    private RoutePicker() {
    }

    public static void show(Activity activity, CastContext castContext) {
        // The dialogs are AppCompat; SmartTube's player activity has a leanback theme
        ContextThemeWrapper themed = new ContextThemeWrapper(activity, androidx.appcompat.R.style.Theme_AppCompat_Dialog);

        MediaRouter router = MediaRouter.getInstance(activity);
        enableOutputSwitcher(router);

        MediaRouteSelector selector = castContext.getMergedSelector();
        if (selector == null) {
            selector = new MediaRouteSelector.Builder()
                    .addControlCategory(CastMediaControlIntent.categoryForCast(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID))
                    .build();
        }

        CastSession session = castContext.getSessionManager().getCurrentCastSession();
        if (session != null && session.isConnected()) {
            new MediaRouteControllerDialog(themed, 0).show();
            return;
        }

        MediaRouteChooserDialog dialog = new MediaRouteChooserDialog(themed, 0);
        dialog.setRouteSelector(selector);
        dialog.show();
    }

    /**
     * Android 11+: lets the system output switcher (media notification, quick settings) offer Cast devices too.
     * By name, because MediaRouterParams.Builder#setOutputSwitcherEnabled is not in every mediarouter version.
     */
    private static void enableOutputSwitcher(MediaRouter router) {
        if (Build.VERSION.SDK_INT < 30) {
            return;
        }
        try {
            Class<?> builderClass = Class.forName("androidx.mediarouter.media.MediaRouterParams$Builder");
            Object builder = builderClass.newInstance();
            Method setSwitcher = builderClass.getMethod("setOutputSwitcherEnabled", boolean.class);
            setSwitcher.invoke(builder, true);
            try {
                builderClass.getMethod("setTransferToLocalEnabled", boolean.class).invoke(builder, true);
            } catch (NoSuchMethodException ignored) {
            }
            Object params = builderClass.getMethod("build").invoke(builder);
            Class<?> paramsClass = Class.forName("androidx.mediarouter.media.MediaRouterParams");
            MediaRouter.class.getMethod("setRouterParams", paramsClass).invoke(router, params);
        } catch (Exception e) {
            Log.d(TAG, "Output switcher not available: " + e);
        }
    }
}

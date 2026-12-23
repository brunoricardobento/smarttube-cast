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

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;

import app.castbridge.dlna.DlnaRouteProvider;

/**
 * Android's output picker (androidx.mediarouter), opened from a leanback player button instead of a MediaRouteButton:
 * the list of devices to choose from (Cast and DLNA), or, while connecting or casting, the dialog with the device's
 * volume and "Stop casting".
 */
public final class RoutePicker {
    private static final String TAG = "CastBridge.Picker";
    private static WeakReference<Activity> sLastActivity = new WeakReference<>(null);

    private RoutePicker() {
    }

    /** The screen the picker was last opened from (for the "Add TV by IP" dialog) */
    public static Activity lastActivity() {
        return sLastActivity.get();
    }

    /** castContext is null without Google Play services (DLNA only); dlna is null when DLNA is unavailable */
    public static void show(Activity activity, CastContext castContext, DlnaRouteProvider dlna) {
        sLastActivity = new WeakReference<>(activity);
        // The dialogs are AppCompat; SmartTube's player activity has a leanback theme
        ContextThemeWrapper themed = new ContextThemeWrapper(activity, androidx.appcompat.R.style.Theme_AppCompat_Dialog);

        MediaRouter router = MediaRouter.getInstance(activity);
        enableOutputSwitcher(router);

        MediaRouteSelector castSelector = castContext != null ? castContext.getMergedSelector() : null;
        MediaRouteSelector.Builder builder = castSelector != null ? new MediaRouteSelector.Builder(castSelector)
                : new MediaRouteSelector.Builder();
        if (castContext != null && castSelector == null) {
            builder.addControlCategory(CastMediaControlIntent.categoryForCast(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID));
        }
        if (dlna != null) {
            builder.addControlCategory(DlnaRouteProvider.CATEGORY);
        }
        MediaRouteSelector selector = builder.build();

        // Connected, still connecting, or a device chosen: the dialog with "Stop casting" (so it can be cancelled
        // before the video is on the TV, too)
        CastSession session = castContext != null ? castContext.getSessionManager().getCurrentCastSession() : null;
        MediaRouter.RouteInfo selected = router.getSelectedRoute();
        boolean deviceChosen = selected != null && !selected.isDefault() && selected.matchesSelector(selector)
                && !selected.getId().endsWith("dlna-add");
        if ((session != null && (session.isConnected() || session.isConnecting())) || deviceChosen) {
            new MediaRouteControllerDialog(themed, 0).show();
            return;
        }

        if (dlna != null) {
            dlna.scan(); // a fresh search each time the list opens
        }

        MediaRouteChooserDialog dialog = new DedupChooserDialog(themed, activity.getPackageName());
        dialog.setRouteSelector(selector);
        dialog.show();
    }

    /**
     * Android 11+ lists each Cast device twice: once from the Cast SDK (in this app) and once from the system's media
     * router (Google Play services). One per device is kept, the Cast SDK's one when there is a choice. DLNA TVs are
     * left as they are: they already come once per UPnP device (UDN).
     */
    private static final class DedupChooserDialog extends MediaRouteChooserDialog {
        private final String mOwnPackage;

        DedupChooserDialog(android.content.Context context, String ownPackage) {
            super(context, 0);
            mOwnPackage = ownPackage;
        }

        @Override
        public void onFilterRoutes(java.util.List<MediaRouter.RouteInfo> routes) {
            super.onFilterRoutes(routes);
            java.util.Map<String, MediaRouter.RouteInfo> byName = new java.util.LinkedHashMap<>();
            java.util.List<MediaRouter.RouteInfo> dlnaRoutes = new java.util.ArrayList<>();
            for (MediaRouter.RouteInfo route : routes) {
                if (route.supportsControlCategory(DlnaRouteProvider.CATEGORY)) {
                    dlnaRoutes.add(route);
                    continue;
                }
                String key = String.valueOf(route.getName()).trim().toLowerCase(java.util.Locale.ROOT);
                MediaRouter.RouteInfo kept = byName.get(key);
                if (kept == null || (!isOwn(kept) && isOwn(route))) {
                    byName.put(key, route);
                }
            }
            if (byName.size() + dlnaRoutes.size() < routes.size()) {
                routes.clear();
                routes.addAll(byName.values());
                routes.addAll(dlnaRoutes);
            }
        }

        private boolean isOwn(MediaRouter.RouteInfo route) {
            try {
                return mOwnPackage.equals(route.getProvider().getPackageName());
            } catch (RuntimeException e) {
                return false;
            }
        }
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

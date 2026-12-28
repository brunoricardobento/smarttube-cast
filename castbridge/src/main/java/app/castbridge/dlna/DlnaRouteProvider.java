package app.castbridge.dlna;

import android.content.Context;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.mediarouter.media.MediaRouteDescriptor;
import androidx.mediarouter.media.MediaRouteProvider;
import androidx.mediarouter.media.MediaRouteProviderDescriptor;
import androidx.mediarouter.media.MediaRouter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import app.castbridge.R;
import app.castbridge.net.NetUtils;

/**
 * DLNA TVs in Android's device list (the same one as the Chromecasts): found with SSDP while the list is open, plus the
 * remembered TVs, plus an "Add TV by IP" entry. Which ones is {@link DlnaFinder}'s job, and playing is
 * {@link DlnaRenderer}'s, started through {@link Host} when one is chosen.
 */
public final class DlnaRouteProvider extends MediaRouteProvider {
    private static final String TAG = "CastBridge.Dlna";
    public static final String CATEGORY = "app.castbridge.CATEGORY_DLNA";
    public static final String ROUTE_PREFIX = "dlna:";
    static final String ADD_ROUTE_ID = "dlna-add";

    /** The app side, on the main thread */
    public interface Host {
        void onDlnaSelected(DlnaDevice device);

        /** Android tells the new device first, then the old one: only this TV was left */
        void onDlnaUnselected(String udn);

        /** 0..100 */
        void onDlnaVolume(int volume);

        /** The volume to show for a TV (0..100), -1 when unknown */
        int dlnaVolume(String udn);

        void onAddTvRequested();
    }

    /** In a route's extras: its row in {@link DlnaFinder} */
    public static final String EXTRA_ID = "app.castbridge.DLNA_ID";

    /** Tells whether the open list is on screen */
    public interface Visibility {
        boolean isVisible();
    }

    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final ExecutorService mNet = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "CastBridge-find-tv");
        t.setDaemon(true);
        return t;
    });
    private final Host mHost;
    private final DlnaFinder mFinder;
    private Visibility mList;

    public DlnaRouteProvider(Context context, DlnaHttp http, DlnaRenderer.Clock clock, Host host) {
        super(context);
        mHost = host;
        mFinder = new DlnaFinder(http, mNet, clock, new DlnaStore(context), this::search, new DlnaFinder.Host() {
            @Override
            public boolean isListVisible() {
                return mList != null && mList.isVisible();
            }

            @Override
            public void onChanged() {
                publish();
            }
        });
        publish();
    }

    /** The device list opened: searches until {@link #closeList} */
    public void openList(Visibility list) {
        mList = list;
        mFinder.open();
    }

    /** @param list the one that closed (another may be open already) */
    public void closeList(Visibility list) {
        if (mList == list) {
            mList = null;
            mFinder.close();
        }
    }

    /** Network thread: one search, with a Wi-Fi multicast lock */
    private Set<String> search(Ssdp.Cancel cancel) throws IOException {
        String localIp = NetUtils.lanAddress();
        if (localIp == null) {
            return Collections.emptySet();
        }
        WifiManager.MulticastLock lock = null;
        try {
            WifiManager wifi = (WifiManager) getContext().getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wifi != null) {
                lock = wifi.createMulticastLock("CastBridge-ssdp");
                lock.setReferenceCounted(false);
                lock.acquire();
            }
            return Ssdp.search(localIp, 3, 2_500, cancel);
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "SSDP: " + e);
            return Collections.emptySet();
        } finally {
            if (lock != null && lock.isHeld()) {
                lock.release();
            }
        }
    }

    /** Before casting: the TV must still be the one at that address */
    public void confirm(DlnaDevice device, DlnaFinder.Answer answer) {
        mFinder.confirm(device, answer);
    }

    /** This TV played a video: kept in the list from now on */
    public void remember(DlnaDevice device) {
        mFinder.remember(device);
    }

    /** A TV added by its address */
    public void add(DlnaDevice device) {
        mFinder.addByAddress(device);
    }

    public List<DlnaFinder.Tv> remembered() {
        return mFinder.remembered();
    }

    public void forget(String id) {
        mFinder.forget(id);
    }

    /** The TV in use, kept in the list; null when none */
    public void setConnected(String udn) {
        mFinder.setInUse(udn);
    }

    /** Refreshes the list (also after a volume change, for the device dialog) */
    public void publish() {
        if (mFinder == null) {
            return; // still being created
        }
        IntentFilter filter = new IntentFilter();
        filter.addCategory(CATEGORY);
        List<IntentFilter> filters = new ArrayList<>();
        filters.add(filter);

        MediaRouteProviderDescriptor.Builder builder = new MediaRouteProviderDescriptor.Builder();
        for (DlnaFinder.Tv tv : mFinder.list()) {
            Bundle extras = new Bundle();
            extras.putString(EXTRA_ID, tv.id);
            boolean answering = tv.device != null;
            int volume = answering ? mHost.dlnaVolume(tv.device.udn) : -1;
            builder.addRoute(new MediaRouteDescriptor.Builder(ROUTE_PREFIX + tv.id, tv.name)
                    .setDescription(answering ? "DLNA · " + tv.device.host
                            : getContext().getString(R.string.castbridge_dlna_not_answering))
                    .addControlFilters(filters)
                    .setPlaybackType(MediaRouter.RouteInfo.PLAYBACK_TYPE_REMOTE)
                    .setPlaybackStream(AudioManager.STREAM_MUSIC)
                    .setDeviceType(MediaRouter.RouteInfo.DEVICE_TYPE_TV)
                    .setVolumeHandling(MediaRouter.RouteInfo.PLAYBACK_VOLUME_VARIABLE)
                    .setVolumeMax(100)
                    .setVolume(Math.max(0, volume))
                    .setExtras(extras)
                    .setEnabled(answering)
                    .build());
        }
        // Sorted by name in the list: "+" keeps it first
        builder.addRoute(new MediaRouteDescriptor.Builder(ADD_ROUTE_ID,
                "+ " + getContext().getString(R.string.castbridge_dlna_add_by_ip))
                .setDescription("DLNA")
                .addControlFilters(filters)
                .setPlaybackType(MediaRouter.RouteInfo.PLAYBACK_TYPE_REMOTE)
                .setVolumeHandling(MediaRouter.RouteInfo.PLAYBACK_VOLUME_FIXED)
                .setEnabled(true)
                .build());
        setDescriptor(builder.build());
    }

    DlnaDevice device(String routeId) {
        if (routeId == null || !routeId.startsWith(ROUTE_PREFIX)) {
            return null;
        }
        return mFinder.device(routeId.substring(ROUTE_PREFIX.length()));
    }

    @Override
    public RouteController onCreateRouteController(String routeId) {
        if (ADD_ROUTE_ID.equals(routeId)) {
            return new RouteController() {
                @Override
                public void onSelect() {
                    mMain.post(mHost::onAddTvRequested);
                }
            };
        }
        final DlnaDevice device = device(routeId);
        if (device == null) {
            return null;
        }
        return new RouteController() {
            @Override
            public void onSelect() {
                mHost.onDlnaSelected(device);
            }

            @Override
            public void onUnselect(int reason) {
                mHost.onDlnaUnselected(device.udn);
            }

            @Override
            public void onSetVolume(int volume) {
                mHost.onDlnaVolume(volume);
            }

            @Override
            public void onUpdateVolume(int delta) {
                int current = mHost.dlnaVolume(device.udn);
                mHost.onDlnaVolume(Math.max(0, current) + delta);
            }
        };
    }
}

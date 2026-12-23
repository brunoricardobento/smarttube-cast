package app.castbridge.dlna;

import android.content.Context;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.mediarouter.media.MediaRouteDescriptor;
import androidx.mediarouter.media.MediaRouteDiscoveryRequest;
import androidx.mediarouter.media.MediaRouteProvider;
import androidx.mediarouter.media.MediaRouteProviderDescriptor;
import androidx.mediarouter.media.MediaRouter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import app.castbridge.R;
import app.castbridge.net.NetUtils;

/**
 * DLNA TVs in Android's device list (the same one as the Chromecasts): found with SSDP when the list opens, plus the
 * TVs added by their address, plus an "Add TV by IP" entry. Only lists them: playing is {@link DlnaRenderer}'s job,
 * started through {@link Host} when one is chosen.
 */
public final class DlnaRouteProvider extends MediaRouteProvider {
    private static final String TAG = "CastBridge.Dlna";
    public static final String CATEGORY = "app.castbridge.CATEGORY_DLNA";
    public static final String ROUTE_PREFIX = "dlna:";
    static final String ADD_ROUTE_ID = "dlna-add";
    /** A TV not heard from for this long leaves the list (unless it is the one in use) */
    private static final long FORGET_MS = 5 * 60_000;

    /** The app side, on the main thread */
    public interface Host {
        void onDlnaSelected(DlnaDevice device);

        void onDlnaUnselected();

        /** 0..100 */
        void onDlnaVolume(int volume);

        /** The volume to show for a TV (0..100), -1 when unknown */
        int dlnaVolume(String udn);

        void onAddTvRequested();
    }

    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final ExecutorService mScanner = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "CastBridge-ssdp");
        t.setDaemon(true);
        return t;
    });
    private final DlnaHttp mHttp;
    private final DlnaStore mStore;
    private final Host mHost;
    private final DlnaDevices mDevices = new DlnaDevices(); // by UDN, main thread
    private boolean mScanning;
    private String mConnectedUdn;

    public DlnaRouteProvider(Context context, DlnaHttp http, Host host) {
        super(context);
        mHttp = http;
        mStore = new DlnaStore(context);
        mHost = host;
        publish();
    }

    @Override
    public void onDiscoveryRequestChanged(MediaRouteDiscoveryRequest request) {
        if (request != null && request.isActiveScan() && request.getSelector().hasControlCategory(CATEGORY)) {
            scan();
        }
    }

    /** Searches the network now (each time the list opens), and checks the TVs added by address */
    public void scan() {
        if (mScanning) {
            return;
        }
        mScanning = true;
        final Context context = getContext();
        final Map<String, String> saved = mStore.list();
        mScanner.execute(() -> {
            try {
                String localIp = NetUtils.lanAddress();
                if (localIp == null) {
                    return;
                }
                Set<String> locations = java.util.Collections.emptySet();
                WifiManager.MulticastLock lock = null;
                try {
                    WifiManager wifi = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                    if (wifi != null) {
                        lock = wifi.createMulticastLock("CastBridge-ssdp");
                        lock.setReferenceCounted(false);
                        lock.acquire();
                    }
                    locations = Ssdp.search(localIp, 3, 2_500);
                } catch (IOException | RuntimeException e) {
                    Log.w(TAG, "SSDP: " + e);
                } finally {
                    if (lock != null && lock.isHeld()) {
                        lock.release();
                    }
                }
                List<String> all = new ArrayList<>(locations);
                for (String url : saved.keySet()) {
                    if (!all.contains(url)) {
                        all.add(url);
                    }
                }
                for (String location : all) {
                    DlnaDevice device = describe(mHttp, location);
                    if (device != null) {
                        mMain.post(() -> found(device));
                    }
                }
            } finally {
                mMain.post(() -> {
                    mScanning = false;
                    forgetOld();
                });
            }
        });
    }

    /** Network: the TV at a description address, or null */
    static DlnaDevice describe(DlnaHttp http, String location) {
        try {
            DlnaHttp.Response r = http.get(location);
            if (r.code < 200 || r.code >= 300) {
                return null;
            }
            return DlnaXml.parseDescription(r.body, location);
        } catch (IOException | RuntimeException e) {
            Log.d(TAG, "No description at " + location + ": " + e.getMessage());
            return null;
        }
    }

    /** Main thread */
    void found(DlnaDevice device) {
        if (mDevices.put(device, System.currentTimeMillis())) {
            publish();
        }
    }

    /** A TV added by address: remembered and listed */
    public void add(DlnaDevice device) {
        mStore.put(device.descriptionUrl, device.name);
        found(device);
    }

    public Map<String, String> saved() {
        return mStore.list();
    }

    public void remove(String descriptionUrl) {
        mStore.remove(descriptionUrl);
        mDevices.removeByDescription(descriptionUrl, mConnectedUdn);
        publish();
    }

    /** The TV in use, kept in the list; null when none */
    public void setConnected(String udn) {
        mConnectedUdn = udn;
        publish();
    }

    private void forgetOld() {
        if (mDevices.forget(System.currentTimeMillis(), FORGET_MS, mConnectedUdn)) {
            publish();
        }
    }

    /** Refreshes the list (also after a volume change, for the device dialog) */
    public void publish() {
        IntentFilter filter = new IntentFilter();
        filter.addCategory(CATEGORY);
        List<IntentFilter> filters = new ArrayList<>();
        filters.add(filter);

        MediaRouteProviderDescriptor.Builder builder = new MediaRouteProviderDescriptor.Builder();
        for (DlnaDevice device : mDevices.all()) {
            int volume = mHost.dlnaVolume(device.udn);
            builder.addRoute(new MediaRouteDescriptor.Builder(device.routeId(), device.name)
                    .setDescription("DLNA · " + device.host)
                    .addControlFilters(filters)
                    .setPlaybackType(MediaRouter.RouteInfo.PLAYBACK_TYPE_REMOTE)
                    .setPlaybackStream(AudioManager.STREAM_MUSIC)
                    .setDeviceType(MediaRouter.RouteInfo.DEVICE_TYPE_TV)
                    .setVolumeHandling(MediaRouter.RouteInfo.PLAYBACK_VOLUME_VARIABLE)
                    .setVolumeMax(100)
                    .setVolume(Math.max(0, volume))
                    .setEnabled(true)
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
        return mDevices.get(routeId.substring(ROUTE_PREFIX.length()));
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
                mHost.onDlnaUnselected();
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

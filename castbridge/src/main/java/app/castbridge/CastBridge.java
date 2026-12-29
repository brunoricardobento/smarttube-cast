package app.castbridge;

import android.content.pm.PackageManager;
import android.app.Activity;
import android.content.Context;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.google.android.gms.cast.MediaInfo;
import com.google.android.gms.cast.MediaLoadRequestData;
import com.google.android.gms.cast.MediaMetadata;
import com.google.android.gms.cast.MediaSeekOptions;
import com.google.android.gms.cast.MediaStatus;
import com.google.android.gms.cast.MediaTrack;
import com.google.android.gms.cast.CastStatusCodes;
import com.google.android.gms.cast.TextTrackStyle;
import com.google.android.gms.cast.framework.CastContext;
import com.google.android.gms.cast.framework.CastSession;
import com.google.android.gms.cast.framework.SessionManager;
import com.google.android.gms.cast.framework.SessionManagerListener;
import com.google.android.gms.cast.framework.media.RemoteMediaClient;
import com.google.android.gms.common.ConnectionResult;
import com.google.android.gms.common.GoogleApiAvailability;
import com.google.android.gms.common.images.WebImage;

import androidx.mediarouter.media.MediaRouteSelector;
import androidx.mediarouter.media.MediaRouter;

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import app.castbridge.cast.RoutePicker;
import app.castbridge.dlna.AddTvDialog;
import app.castbridge.dlna.DlnaDevice;
import app.castbridge.dlna.DlnaHttp;
import app.castbridge.dlna.DlnaLog;
import app.castbridge.dlna.DlnaRenderer;
import app.castbridge.dlna.DlnaRouteProvider;
import app.castbridge.dlna.LoggedHttp;
import app.castbridge.net.Fetcher;
import app.castbridge.net.HttpUrlFetcher;
import app.castbridge.net.LoggedFetcher;
import app.castbridge.net.NetUtils;
import app.castbridge.server.LocalHttpServer;

/**
 * What the app calls. One per process ({@link #get(Context)}); every method on the main thread.
 * <pre>
 *  button pressed -> {@link #requestCast}: picker if not connected; once a device is chosen, or right away if one is,
 *  the video's streams are downloaded to the cache, remuxed, served on the LAN and loaded on the device.
 * </pre>
 * Two kinds of device: Google Cast (Cast SDK session) and DLNA TVs ({@link DlnaRenderer}, always one MP4 file).
 * While a DLNA TV is in use, {@link #mDlna} is set and every command goes to it.
 */
public final class CastBridge {
    private static final String TAG = "CastBridge";
    private static CastBridge sInstance;

    /** What the app hears back, on the main thread */
    public interface Listener {
        /** A device got connected (the app pauses its own player) */
        void onCastConnected(String deviceName);

        /** Casting stopped; the position the device was at, -1 when unknown (the app may resume there) */
        void onCastDisconnected(long lastPositionMs);

        /** The video ended on the device (the app may move to the next one) */
        void onRemoteFinished();

        /** Whether another video is to follow the one on the TV when it ends (the playback mode) */
        boolean isNextExpected();

        /** Playing / paused on the device, and its position: to mirror in the app's own controls */
        void onRemoteProgress(boolean playing, long positionMs, long durationMs);

        void onCastError(String message);

        /** The streams picked for the device, e.g. "2160p60 VP9 + AAC (DASH)" */
        void onStreamsChosen(String quality);

        /**
         * First time on this device: the app may ask which quality to use. Returns true when it asks; it then calls
         * {@link #castPending()} once a choice is saved (or the question is closed).
         */
        boolean onQualityNeeded(String deviceName);

        /** Something the user should know that is not an error, e.g. "Playback was stopped on the TV" */
        void onCastNotice(String message);
    }

    private final Context mContext;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mWorker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "CastBridge-prepare");
        t.setDaemon(true);
        return t;
    });
    private final LocalHttpServer mServer = new LocalHttpServer();
    private CastContext mCastContext;
    private Listener mListener;
    private Fetcher mFetcher = new HttpUrlFetcher();
    private MediaSpec mPending;
    /** The first-time quality question is open */
    private boolean mAskingQuality;
    private MediaSpec mCurrentSpec;
    private StreamSession mStream;
    /** Changed on the main thread; the worker reads it to give up on a video no longer wanted */
    private volatile int mGeneration;
    private long mLastPositionMs = -1;
    private boolean mFinishedReported;
    private WifiManager.WifiLock mWifiLock;

    // DLNA
    private final DlnaHttp mDlnaHttp = new DlnaHttp.Url();
    private final ExecutorService mDlnaNet = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "CastBridge-dlna");
        t.setDaemon(true);
        return t;
    });
    private final DlnaLog mDlnaLog = new DlnaLog();
    /** How each of the last videos started on a Chromecast: where the time went, until it plays */
    private final DlnaLog mStartLog = new DlnaLog("Chromecast");
    private String mAddressesNote;
    /** The last state noted for the video that is starting; null once it plays */
    private String mStartState;
    /** Test choice: YouTube's single 360p file, untouched, to a DLNA TV. Not remembered after the app closes. */
    private boolean mDlnaSingleFile;
    private DlnaRouteProvider mDlnaProvider;
    /** The DLNA TV in use, or null */
    private DlnaRenderer mDlna;
    /** The user stopped casting from the phone (so an end is not reported as done on the TV) */
    private boolean mStopRequested;
    /** "Stopped on the TV" was already said for the video on the Chromecast */
    private boolean mCancelNotified;

    private final DlnaRenderer.Clock mClock = new DlnaRenderer.Clock() {
        @Override
        public void post(Runnable r) {
            mHandler.post(r);
        }

        @Override
        public void postDelayed(Runnable r, long delayMs) {
            mHandler.postDelayed(r, delayMs);
        }

        @Override
        public void cancel(Runnable r) {
            mHandler.removeCallbacks(r);
        }

        @Override
        public long now() {
            return android.os.SystemClock.elapsedRealtime();
        }
    };

    /** Stop pressed in Android's device dialog: told apart from casting ended on the TV */
    private final MediaRouter.Callback mRouterCallback = new MediaRouter.Callback() {
        @Override
        public void onRouteUnselected(MediaRouter router, MediaRouter.RouteInfo route, int reason) {
            // Stop pressed, or another device chosen (a DLNA TV): not an end on the TV
            if (reason == MediaRouter.UNSELECT_REASON_STOPPED || reason == MediaRouter.UNSELECT_REASON_DISCONNECTED
                    || reason == MediaRouter.UNSELECT_REASON_ROUTE_CHANGED) {
                mStopRequested = true;
            }
        }
    };

    private final DlnaRouteProvider.Host mDlnaHost = new DlnaRouteProvider.Host() {
        @Override
        public void onDlnaSelected(DlnaDevice device) {
            CastBridge.this.onDlnaSelected(device);
        }

        @Override
        public void onDlnaUnselected(String udn) {
            if (mConfirming != null && mConfirming.udn.equals(udn)) {
                cancelConfirming();
            }
            if (mDlna != null && mDlna.getDevice().udn.equals(udn)) {
                endDlna(null, false);
            }
        }

        @Override
        public void onDlnaVolume(int volume) {
            if (mDlna != null) {
                mDlna.setVolume(volume);
                mDlnaProvider.publish();
            }
        }

        @Override
        public int dlnaVolume(String udn) {
            return mDlna != null && mDlna.getDevice().udn.equals(udn) ? mDlna.getVolume() : -1;
        }

        @Override
        public void onAddTvRequested() {
            try {
                MediaRouter.getInstance(mContext).getDefaultRoute().select(); // it is an entry, not a device
            } catch (RuntimeException ignored) {
            }
            AddTvDialog.show(RoutePicker.lastActivity(), mDlnaProvider, mDlnaHttp);
        }
    };

    private final SessionManagerListener<CastSession> mSessionListener = new SessionManagerListener<CastSession>() {
        @Override
        public void onSessionStarted(CastSession session, String sessionId) {
            onConnected(session);
        }

        @Override
        public void onSessionResumed(CastSession session, boolean wasSuspended) {
            onConnected(session);
        }

        @Override
        public void onSessionEnded(CastSession session, int error) {
            if (mDlna != null) {
                return; // a DLNA TV was chosen instead: it goes on
            }
            if (mConfirming != null) {
                mCastEndedMeanwhile = true; // the same, once that TV is confirmed
                return;
            }
            boolean requested = mStopRequested;
            mStopRequested = false;
            onDisconnected();
            if (!requested) {
                // Not stopped from the phone: say how it ended, nothing more
                notice(error == CastStatusCodes.SUCCESS || error == CastStatusCodes.APPLICATION_NOT_RUNNING
                        ? mContext.getString(R.string.castbridge_ended_on_tv)
                        : mContext.getString(R.string.castbridge_cast_ended_code, error));
            }
        }

        @Override
        public void onSessionStartFailed(CastSession session, int error) {
            mPending = null;
            if (error == CastStatusCodes.CANCELED || mStopRequested) {
                mStopRequested = false;
                return; // stopped by the user while connecting
            }
            if (mListener != null) {
                mListener.onCastError("start failed (" + error + ")");
            }
        }

        @Override
        public void onSessionStarting(CastSession session) {
        }

        @Override
        public void onSessionEnding(CastSession session) {
            RemoteMediaClient client = session.getRemoteMediaClient();
            if (client != null && client.getApproximateStreamPosition() > 0) {
                mLastPositionMs = client.getApproximateStreamPosition();
            }
        }

        @Override
        public void onSessionResuming(CastSession session, String sessionId) {
        }

        @Override
        public void onSessionResumeFailed(CastSession session, int error) {
        }

        @Override
        public void onSessionSuspended(CastSession session, int reason) {
        }
    };

    private final RemoteMediaClient.Callback mMediaCallback = new RemoteMediaClient.Callback() {
        @Override
        public void onStatusUpdated() {
            RemoteMediaClient client = getClient();
            if (client == null || mListener == null) {
                return;
            }
            MediaStatus status = client.getMediaStatus();
            if (status == null) {
                return;
            }
            noteStart(status);
            if (status.getPlayerState() == MediaStatus.PLAYER_STATE_IDLE) {
                int reason = status.getIdleReason();
                if (reason == MediaStatus.IDLE_REASON_FINISHED && !mFinishedReported && mStream != null) {
                    mFinishedReported = true;
                    mListener.onRemoteFinished();
                } else if (reason == MediaStatus.IDLE_REASON_ERROR) {
                    mListener.onCastError("the device could not play the video");
                } else if (reason == MediaStatus.IDLE_REASON_CANCELED && mStream != null && !mCancelNotified
                        && !mStopRequested) {
                    mCancelNotified = true; // stopped with the TV's remote or Google Home
                    notice(mContext.getString(R.string.castbridge_stopped_on_tv));
                }
            }
        }
    };

    private final RemoteMediaClient.ProgressListener mProgressListener = (progressMs, durationMs) -> {
        RemoteMediaClient client = getClient();
        if (progressMs > 0) {
            mLastPositionMs = progressMs;
        }
        if (mListener != null && client != null) {
            mListener.onRemoteProgress(client.isPlaying(), progressMs, durationMs);
        }
    };

    private final QualityPrefs mQualityPrefs;

    private CastBridge(Context context) {
        mContext = context.getApplicationContext();
        mQualityPrefs = new QualityPrefs(mContext);
        CastReturnChip.install(mContext);
    }

    /** Quality favourites, and which one each device uses */
    public QualityPrefs getQualityPrefs() {
        return mQualityPrefs;
    }

    /** The favourite the connected device uses (the built-in one before any device) */
    public QualityPreset currentPreset() {
        return mQualityPrefs.forDevice(getDeviceName());
    }

    /** Download speed / buffer of what is being cast, plus the bytes per second its streams need; null when none */
    public String streamStats(String format) {
        StreamSession stream = mStream;
        MediaSpec spec = mCurrentSpec;
        if (stream == null || spec == null || spec.streams == null) {
            return null;
        }
        StreamSession.Stats s = stream.stats();
        StreamPicker.Selection sel = spec.streams;
        long bits = sel.isAdaptive() ? sel.video.bitrate + sel.audio.bitrate
                : sel.progressive != null ? sel.progressive.bitrate : 0;
        String stats = String.format(java.util.Locale.getDefault(), format,
                s.bytesPerSec / 1e6, bits / 8e6, (int) Math.round(s.aheadSec));
        return stats; // (mCommands: kept for debugging, no longer shown)
    }

    /** Sends the current video again from positionMs (repeat one) */
    public void recastFrom(long positionMs) {
        MediaSpec spec = mCurrentSpec;
        if (spec != null && isConnected()) {
            cast(spec.startingAt(positionMs));
        }
    }

    /** Sends the current video again (new quality favourite or mode), from where the TV is */
    public void recast() {
        MediaSpec spec = mCurrentSpec;
        if (spec != null && isConnected()) {
            long position = getRemotePositionMs();
            cast(spec.startingAt(position > 0 ? position : spec.startPositionMs));
        }
    }

    public static synchronized CastBridge get(Context context) {
        if (sInstance == null) {
            sInstance = new CastBridge(context);
        }
        return sInstance;
    }

    private static final long CAPTION_TRACK_BASE = 100;
    /** The video's subtitles (indexes) the Chromecast was told about: only these can be switched to without a reload */
    private java.util.Set<Integer> mDeclaredCaptions = java.util.Collections.emptySet();

    /** Subtitles easy to read from the sofa: a bit bigger, white on a dark translucent box */
    private static TextTrackStyle captionStyle() {
        TextTrackStyle style = new TextTrackStyle();
        style.setFontScale(1.2f);
        style.setFontGenericFamily(TextTrackStyle.FONT_FAMILY_SANS_SERIF);
        style.setForegroundColor(0xFFFFFFFF);
        style.setBackgroundColor(0xB0000000);
        style.setEdgeType(TextTrackStyle.EDGE_TYPE_DROP_SHADOW);
        style.setEdgeColor(0xFF000000);
        style.setWindowType(TextTrackStyle.WINDOW_TYPE_NONE);
        return style;
    }

    /** Subtitle tracks of the video on the TV (empty when there are none) */
    public java.util.List<Caption> getCaptions() {
        MediaSpec spec = mCurrentSpec;
        return spec != null ? spec.captions : java.util.Collections.<Caption>emptyList();
    }

    /** The language picked for subtitles ("" = off), for every video */
    public String getCaptionLanguage() {
        return mQualityPrefs.getCaptionLanguage();
    }

    /** Remembers the language and shows (or hides) it on the TV now */
    public void setCaptionLanguage(String language) {
        mQualityPrefs.setCaptionLanguage(language);
        MediaSpec spec = mCurrentSpec;
        if (mDlna != null) {
            // A DLNA TV reads subtitles only when it opens the video: opened again, back at the same point
            if (mStream != null && spec != null) {
                loadDlna(mStream, spec, Math.max(0, mDlna.getPositionMs()));
            }
            return;
        }
        RemoteMediaClient c = getClient();
        if (c == null || spec == null) {
            return;
        }
        int index = captionIndex(spec, language);
        if (index >= 0 && !mDeclaredCaptions.contains(index)) {
            // One of YouTube's translations, not declared before: the same video again, at the same point
            if (mStream != null) {
                load(mStream, spec.startingAt(Math.max(0, c.getApproximateStreamPosition())));
            }
            return;
        }
        c.setActiveMediaTracks(index >= 0 ? new long[] {CAPTION_TRACK_BASE + index} : new long[0]);
    }

    /** The track for language: the same code made by a person first, then automatic, then the same base language */
    static int captionIndex(MediaSpec spec, String language) {
        if (language == null || language.isEmpty()) {
            return -1;
        }
        int best = -1;
        int bestScore = 0;
        String base = language.split("-")[0];
        for (int i = 0; i < spec.captions.size(); i++) {
            Caption c = spec.captions.get(i);
            int score = c.language.equalsIgnoreCase(language) ? 4 : c.language.split("-")[0].equalsIgnoreCase(base) ? 2 : 0;
            if (score > 0 && !c.auto) {
                score++;
            }
            if (score > bestScore) {
                bestScore = score;
                best = i;
            }
        }
        return best;
    }

    /** The bridge if it was created, without creating it */
    static synchronized CastBridge peek() {
        return sInstance;
    }

    /** Cast needs Android 5+ and Google Play services (Fire TV and some boxes have neither) */
    public static boolean isAvailable(Context context) {
        if (Build.VERSION.SDK_INT < 21) {
            return false;
        }
        try {
            return GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Starts the Cast framework early so devices are already discovered when the button is pressed, and adds the DLNA
     * TVs to the same device list. True when at least one of the two works.
     */
    public boolean init() {
        initDlna();
        if (mCastContext != null) {
            return true;
        }
        if (!isAvailable(mContext)) {
            return mDlnaProvider != null;
        }
        try {
            mCastContext = CastContext.getSharedInstance(mContext);
            mCastContext.getSessionManager().addSessionManagerListener(mSessionListener, CastSession.class);
            CastSession current = mCastContext.getSessionManager().getCurrentCastSession();
            if (current != null && current.isConnected()) {
                attachClient(current);
            }
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "Cast unavailable: " + t);
            mCastContext = null;
            return mDlnaProvider != null;
        }
    }

    private void initDlna() {
        if (mDlnaProvider != null || Build.VERSION.SDK_INT < 21) {
            return;
        }
        try {
            DlnaRouteProvider provider = new DlnaRouteProvider(mContext, mDlnaHttp, mClock, mDlnaHost);
            MediaRouter router = MediaRouter.getInstance(mContext);
            router.addProvider(provider);
            router.addCallback(MediaRouteSelector.EMPTY, mRouterCallback, MediaRouter.CALLBACK_FLAG_UNFILTERED_EVENTS);
            mDlnaProvider = provider;
        } catch (Throwable t) {
            Log.w(TAG, "DLNA unavailable: " + t);
        }
    }

    public void setListener(Listener listener) {
        mListener = listener;
    }

    /** E.g. the app's own HTTP client, so its proxy and DNS settings apply */
    public void setFetcher(Fetcher fetcher) {
        mFetcher = fetcher != null ? fetcher : new HttpUrlFetcher();
    }

    /** Remembered: DASH unless the user turned it off (for DLNA) */
    public StreamSession.Mode getMode() {
        return mQualityPrefs.isDash() ? StreamSession.Mode.DASH : StreamSession.Mode.MUXED_MP4;
    }

    public void setMode(StreamSession.Mode mode) {
        mQualityPrefs.setDash(mode == StreamSession.Mode.DASH);
    }

    public boolean isConnected() {
        if (mDlna != null) {
            return true;
        }
        CastSession s = currentSession();
        return s != null && s.isConnected();
    }

    /** Name of the connected device ("" when none) */
    public String getDeviceName() {
        if (mDlna != null) {
            return mDlna.getDevice().name;
        }
        CastSession s = currentSession();
        return s != null && s.getCastDevice() != null ? s.getCastDevice().getFriendlyName() : "";
    }

    /** Opens the picker (or, when connected, the device dialog with "Stop casting") */
    public void showPicker(Activity activity) {
        if (!init()) {
            return;
        }
        RoutePicker.show(activity, mCastContext, mDlnaProvider);
    }

    /**
     * Casts spec: right away when a device is connected, otherwise after the user picks one in the picker.
     */
    public void requestCast(Activity activity, MediaSpec spec) {
        if (!init()) {
            if (mListener != null) {
                mListener.onCastError(mContext.getString(R.string.castbridge_unavailable));
            }
            return;
        }
        askNotificationPermission(activity);
        if (isConnected()) {
            cast(spec);
        } else {
            mPending = spec;
            RoutePicker.show(activity, mCastContext, mDlnaProvider);
        }
    }

    private boolean mAskedNotifications;

    /** Android 13+: the "Casting to ..." notification (and its way back to the video) needs the user's OK, asked once */
    private void askNotificationPermission(Activity activity) {
        if (mAskedNotifications || Build.VERSION.SDK_INT < 33) {
            return;
        }
        mAskedNotifications = true;
        if (activity.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(new String[] {android.Manifest.permission.POST_NOTIFICATIONS}, 0xCA57);
        }
    }

    /** Casts spec on the connected device, replacing what was there (and its cache) */
    public void cast(MediaSpec spec) {
        final boolean dlna = mDlna != null;
        CastSession session = currentSession();
        if (!dlna && (session == null || !session.isConnected())) {
            mPending = spec;
            return;
        }
        String device = getDeviceName();
        if (mAskingQuality) {
            mPending = spec; // still asking: the latest video waits
            return;
        }
        if (!device.isEmpty() && !mQualityPrefs.hasChoice(device) && mListener != null) {
            mPending = spec;
            mAskingQuality = mListener.onQualityNeeded(device);
            if (mAskingQuality) {
                return; // sent once the user chose
            }
            mPending = null;
        }
        String host = NetUtils.lanAddress();
        if (host == null) {
            error(mContext.getString(R.string.castbridge_no_network));
            return;
        }

        // The streams for this device's quality favourite (H.264 1080p30 for a Chromecast v2 by default)
        final MediaSpec picked = dlna && mDlnaSingleFile ? spec.pickedSingleFile() : spec.pickedFor(currentPreset());
        if (picked.streams.isEmpty()) {
            error(mContext.getString(R.string.castbridge_no_stream));
            return;
        }
        // WebM (VP9) cannot go as one MP4: DASH. A DLNA TV takes only one file: always an ordinary MP4.
        if (dlna && picked.streams.needsDash()) {
            error(mContext.getString(R.string.castbridge_no_stream));
            return;
        }
        final StreamSession.Mode mode = dlna ? StreamSession.Mode.INDEXED_MP4
                : picked.streams.needsDash() ? StreamSession.Mode.DASH : getMode();
        if (mListener != null) {
            mListener.onStreamsChosen(picked.streams.label()
                    + (dlna ? " (DLNA)" : mode == StreamSession.Mode.DASH ? " (DASH)" : ""));
        }

        if (dlna) {
            mDlnaLog.start(picked.streams.label() + ", " + (picked.streams.isAdaptive() ? "joined MP4 (full index)"
                    : "YouTube's own file") + ", from " + spec.startPositionMs / 1000 + " s of " + spec.durationMs / 1000 + " s");
        }

        if (dlna) {
            // The TV stays on the old video, paused, while the next one is prepared (stopped, a Samsung goes back to its
            // channel). The old file stays until then: without it the TV would stop by itself, as if with its remote.
            if (mDlna.hold()) {
                if (mStream != null) {
                    closeHeldStream();
                    mHeldStream = mStream;
                    mStream = null;
                }
            } else {
                closeStream();
            }
        } else {
            closeStream();
        }
        if (!dlna) {
            mStartLog.device(device);
            mStartLog.start(picked.streams.label() + ", " + mode + ", subtitles " + picked.captions.size());
            if (mAddressesNote != null) {
                mStartLog.add(mAddressesNote);
            }
            mStartState = "";
            mServer.setLog(mStartLog);
        }
        mAddressesNote = null;
        mCurrentSpec = picked;
        mFinishedReported = false;
        mCancelNotified = false;
        CastKeepAliveService.showVideo(mContext, getDeviceName(), spec.id, spec.title); // tap: back to this video
        CastReturnChip.update(true, spec.id, spec.title); // and on the app's other screens
        final int generation = ++mGeneration;
        final Fetcher fetcher = dlna ? mFetcher : new LoggedFetcher(mFetcher, mStartLog::begin);
        final File cacheRoot = new File(mContext.getCacheDir(), "castbridge");

        mWorker.execute(() -> {
            StreamSession stream = null;
            String failure = null;
            try {
                mServer.start();
                stream = StreamSession.open(picked, mode, fetcher, mServer, cacheRoot, host,
                        () -> generation != mGeneration);
            } catch (IOException | RuntimeException e) {
                Log.e(TAG, "Prepare failed", e);
                failure = e.getMessage() != null ? e.getMessage() : e.toString();
            } catch (OutOfMemoryError e) {
                failure = "Not enough memory"; // the index of a video many hours long
            }
            final StreamSession ready = stream;
            final String error = failure;
            mHandler.post(() -> {
                if (generation != mGeneration || !isConnected()) {
                    if (ready != null) {
                        ready.close(); // a newer video came, or casting stopped meanwhile
                    }
                    return;
                }
                if (ready == null) {
                    if (mDlna != null) {
                        mDlnaLog.add("Prepare failed: " + error);
                        mDlna.stop(); // it was paused, waiting for this video
                        closeHeldStream();
                    }
                    error(error);
                    return;
                }
                mStream = ready;
                if (mDlna != null && ready.getNote() != null) {
                    mDlnaLog.add("Prepared: " + ready.getNote());
                }
                if (mDlna != null) {
                    loadDlna(ready, picked, picked.startPositionMs);
                } else {
                    mStartLog.add("Ready: sent to the Chromecast");
                    load(ready, picked);
                    mHandler.postDelayed(ready::started, START_LIMIT_MS); // if it never says that it plays
                }
            });
        });
    }

    /**
     * Each play / pause / seek makes the TV show its title and progress bar for a few seconds: commands that would
     * change nothing are not sent, and the ones sent are counted (shown with the stats, to spot a loop).
     */
    private int mCommands;

    public void play() {
        if (mDlna != null) {
            mDlna.play();
            return;
        }
        RemoteMediaClient c = getClient();
        if (c != null && !c.isPlaying()) {
            mCommands++;
            c.play();
        }
    }

    public void pause() {
        if (mDlna != null) {
            mDlna.pause();
            return;
        }
        RemoteMediaClient c = getClient();
        if (c != null && !c.isPaused()) {
            mCommands++;
            c.pause();
        }
    }

    public void seekTo(long positionMs) {
        if (mDlna != null) {
            if (Math.abs(mDlna.getPositionMs() - positionMs) >= 1_500) {
                mDlna.seek(positionMs);
            }
            return;
        }
        RemoteMediaClient c = getClient();
        if (c == null || Math.abs(c.getApproximateStreamPosition() - positionMs) < 1_500) {
            return; // already there
        }
        mCommands++;
        c.seek(new MediaSeekOptions.Builder().setPosition(positionMs).build());
    }

    /** delta in 0..1 steps, e.g. 0.05 */
    /** Playback speed on the TV (the Chromecast takes 0.5 to 2) */
    public void setPlaybackRate(double rate) {
        if (mDlna != null) {
            return; // DLNA TVs play at speed 1
        }
        RemoteMediaClient c = getClient();
        if (c != null) {
            mCommands++;
            c.setPlaybackRate(Math.max(0.5, Math.min(2.0, rate)));
        }
    }

    /** A DLNA TV is in use (not a Chromecast) */
    public boolean isDlna() {
        return mDlna != null;
    }

    public boolean isDlnaSingleFile() {
        return mDlnaSingleFile;
    }

    /** From the next video sent (or {@link #recast()}) */
    public void setDlnaSingleFile(boolean single) {
        mDlnaSingleFile = single;
    }

    private static final long START_LIMIT_MS = 20_000;

    /** How long getting the video's addresses from YouTube took, for the report of the next video sent */
    public void noteAddresses(String note) {
        mAddressesNote = note;
    }

    /** How the last videos started on the Chromecast, to copy; null when none did */
    public String getStartReport() {
        return mStartLog.isEmpty() ? null : mStartLog.text();
    }

    /** Notes the Chromecast's states until the video plays; then nothing more, not even the requests */
    private void noteStart(MediaStatus status) {
        if (mStartState == null || mDlna != null || mStream == null) {
            return;
        }
        int s = status.getPlayerState();
        String state = s == MediaStatus.PLAYER_STATE_PLAYING ? "PLAYING" : s == MediaStatus.PLAYER_STATE_BUFFERING ? "BUFFERING"
                : s == MediaStatus.PLAYER_STATE_LOADING ? "LOADING" : s == MediaStatus.PLAYER_STATE_PAUSED ? "PAUSED"
                : s == MediaStatus.PLAYER_STATE_IDLE ? "IDLE" : "state " + s;
        // Until it opens the new video, the status is still the old one's
        MediaInfo media = status.getMediaInfo();
        if (media == null || !mStream.getUrl().equals(media.getContentId()) || state.equals(mStartState)) {
            return;
        }
        mStartState = state;
        mStartLog.add("Chromecast: " + state);
        if (s == MediaStatus.PLAYER_STATE_PLAYING) {
            mStartLog.add(mStream.getDownloadedBytes() / 1024 + " KB from YouTube until then");
            mStream.started();
            mStartState = null;
            mServer.setLog(null);
        }
    }

    /** What went on with the DLNA TV for the last videos, to copy; null when none was used */
    public String getDlnaReport() {
        return mDlnaLog.isEmpty() ? null : mDlnaLog.text();
    }

    /** Only a Chromecast changes speed */
    public boolean canChangeSpeed() {
        return mDlna == null;
    }

    public double getPlaybackRate() {
        if (mDlna != null) {
            return 1.0;
        }
        RemoteMediaClient c = getClient();
        MediaStatus status = c != null ? c.getMediaStatus() : null;
        return status != null && status.getPlaybackRate() > 0 ? status.getPlaybackRate() : 1.0;
    }

    public boolean isMuted() {
        if (mDlna != null) {
            return mDlna.isMuted();
        }
        CastSession s = currentSession();
        try {
            return s != null && s.isMute();
        } catch (Exception e) {
            return false;
        }
    }

    public void setMuted(boolean muted) {
        if (mDlna != null) {
            mDlna.setMuted(muted);
            return;
        }
        CastSession s = currentSession();
        if (s == null) {
            return;
        }
        try {
            s.setMute(muted);
        } catch (Exception e) {
            Log.w(TAG, "Mute: " + e);
        }
    }

    /** A DLNA TV counts its volume in whole numbers, and 5 at a time is a lot on a Samsung: one per key press */
    private static final double DLNA_VOLUME_STEP = 0.01;

    /** @return the TV's new volume (0..1), or -1 when not casting */
    public double adjustVolume(double delta) {
        if (mDlna != null) {
            double v = mDlna.adjustVolume(delta > 0 ? DLNA_VOLUME_STEP : -DLNA_VOLUME_STEP);
            mDlnaProvider.publish();
            return v;
        }
        CastSession s = currentSession();
        if (s == null) {
            return -1;
        }
        try {
            double v = Math.max(0, Math.min(1, s.getVolume() + delta));
            s.setVolume(v);
            return v;
        } catch (Exception e) {
            Log.w(TAG, "Volume: " + e);
            return -1;
        }
    }

    public boolean isRemotePlaying() {
        if (mDlna != null) {
            return mDlna.isPlaying();
        }
        RemoteMediaClient c = getClient();
        return c != null && c.isPlaying();
    }

    public long getRemotePositionMs() {
        if (mDlna != null) {
            return mDlna.getPositionMs();
        }
        RemoteMediaClient c = getClient();
        return c != null ? c.getApproximateStreamPosition() : -1;
    }

    /** Ends casting (and stops the receiver app on the device) */
    public void stopCasting() {
        if (mDlna != null) {
            endDlna(null, true);
            return;
        }
        mStopRequested = true;
        if (mCastContext != null) {
            mCastContext.getSessionManager().endCurrentSession(true);
        }
    }

    /** After the first-time quality question: sends the video that was waiting */
    public void castPending() {
        mAskingQuality = false;
        if (mPending != null && isConnected()) {
            MediaSpec spec = mPending;
            mPending = null;
            if (!mQualityPrefs.hasChoice(getDeviceName())) {
                mQualityPrefs.setForDevice(getDeviceName(), QualityPreset.BUILT_IN_ID); // closed without a choice
            }
            cast(spec);
        }
    }

    // --- internals ---

    private void onConnected(CastSession session) {
        attachClient(session);
        onDeviceConnected(session.getCastDevice() != null ? session.getCastDevice().getFriendlyName() : "");
    }

    /** A Chromecast or a DLNA TV is ready */
    private void onDeviceConnected(String name) {
        mStopRequested = false;
        acquireWifiLock();
        CastKeepAliveService.start(mContext, name); // keeps serving with the app in the background or the screen off
        if (mListener != null) {
            mListener.onCastConnected(name);
        }
        if (mPending != null) {
            MediaSpec spec = mPending;
            mPending = null;
            cast(spec);
        }
    }

    private void onDisconnected() {
        mGeneration++;
        mAskingQuality = false;
        closeStream();
        mServer.stop();
        releaseWifiLock();
        CastKeepAliveService.stop(mContext);
        CastReturnChip.update(false, null, null);
        mCurrentSpec = null;
        long last = mLastPositionMs;
        mLastPositionMs = -1;
        if (mListener != null) {
            mListener.onCastDisconnected(last);
        }
    }

    private void attachClient(CastSession session) {
        RemoteMediaClient client = session.getRemoteMediaClient();
        if (client != null) {
            client.unregisterCallback(mMediaCallback);
            client.registerCallback(mMediaCallback);
            client.removeProgressListener(mProgressListener);
            client.addProgressListener(mProgressListener, 1000);
        }
    }

    private void load(StreamSession stream, MediaSpec spec) {
        RemoteMediaClient client = getClient();
        if (client == null) {
            return;
        }
        MediaMetadata metadata = new MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE);
        if (spec.title != null) {
            metadata.putString(MediaMetadata.KEY_TITLE, spec.title);
        }
        if (spec.subtitle != null) {
            metadata.putString(MediaMetadata.KEY_SUBTITLE, spec.subtitle);
        }
        if (spec.imageUrl != null) {
            metadata.addImage(new WebImage(Uri.parse(spec.imageUrl)));
        }

        MediaInfo.Builder info = new MediaInfo.Builder(stream.getUrl())
                .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
                .setContentType(stream.getContentType())
                .setMetadata(metadata);
        if (stream.getDurationMs() > 0) {
            info.setStreamDuration(stream.getDurationMs());
        }

        // Subtitles: the video's own are declared (switching is then instant), and the chosen one; the phone downloads
        // one when the TV asks
        int active = captionIndex(spec, mQualityPrefs.getCaptionLanguage());
        mDeclaredCaptions = CaptionTracks.toDeclare(spec.captions, active);
        java.util.List<MediaTrack> tracks = new java.util.ArrayList<>();
        for (int i : mDeclaredCaptions) {
            Caption caption = spec.captions.get(i);
            String url = stream.serve("cc" + i + ".vtt", new CaptionResource(caption, mFetcher, spec.headers));
            tracks.add(new MediaTrack.Builder(CAPTION_TRACK_BASE + i, MediaTrack.TYPE_TEXT)
                    .setSubtype(MediaTrack.SUBTYPE_SUBTITLES)
                    .setContentId(url)
                    .setContentType("text/vtt")
                    .setLanguage(caption.language)
                    .setName(caption.name)
                    .build());
        }
        if (!tracks.isEmpty()) {
            info.setMediaTracks(tracks);
            info.setTextTrackStyle(captionStyle());
        }

        MediaLoadRequestData.Builder request = new MediaLoadRequestData.Builder()
                .setMediaInfo(info.build())
                .setAutoplay(true)
                .setCurrentTime(Math.max(0, spec.startPositionMs));
        if (active >= 0) {
            request.setActiveTrackIds(new long[] {CAPTION_TRACK_BASE + active});
        }

        client.load(request.build()).setResultCallback(result -> {
            if (!result.getStatus().isSuccess()) {
                error("load " + result.getStatus().getStatusCode());
            }
        });
    }

    // --- DLNA ---

    /** The DLNA TV chosen, while its description is read again; null when none */
    private DlnaDevice mConfirming;
    /** The Chromecast session ended while a DLNA TV was being confirmed */
    private boolean mCastEndedMeanwhile;

    /** Chosen in the list: used only if the same TV still answers at that address */
    private void onDlnaSelected(final DlnaDevice device) {
        if (mDlna != null && mDlna.getDevice().udn.equals(device.udn)) {
            return;
        }
        mConfirming = device;
        mDlnaProvider.confirm(device, fresh -> {
            if (mConfirming != device) {
                return; // stopped, or another device chosen meanwhile
            }
            if (fresh != null) {
                mConfirming = null;
                mCastEndedMeanwhile = false;
                connectDlna(fresh);
                return;
            }
            mPending = null;
            unselectDlna(); // clears mConfirming, through onDlnaUnselected
            cancelConfirming();
            notice(mContext.getString(R.string.castbridge_dlna_no_answer, device.name));
        });
    }

    private void cancelConfirming() {
        mConfirming = null;
        if (mCastEndedMeanwhile) {
            mCastEndedMeanwhile = false;
            mStopRequested = false;
            onDisconnected();
        }
    }

    private void connectDlna(DlnaDevice device) {
        if (mDlna != null) {
            if (mDlna.getDevice().udn.equals(device.udn)) {
                return;
            }
            endDlna(null, false); // another TV: the new route is already the selected one
        }
        DlnaEvents events = new DlnaEvents();
        mDlnaLog.device(device.name);
        mServer.setLog(mDlnaLog);
        DlnaRenderer renderer = new DlnaRenderer(device, new LoggedHttp(mDlnaHttp, mDlnaLog), mDlnaNet, mClock, events);
        events.renderer = renderer;
        mDlna = renderer;
        mDlnaProvider.setConnected(device.udn);
        renderer.connect();
        onDeviceConnected(device.name);
    }

    /** What a DLNA TV does; ignored once it is no longer the one in use */
    private final class DlnaEvents implements DlnaRenderer.Callback {
        DlnaRenderer renderer;

        private boolean current() {
            return renderer != null && renderer == mDlna;
        }

        private void logEnd(String how) {
            if (current()) {
                mDlnaLog.add("Taken as " + how + ": at " + renderer.getPositionMs() / 1000 + " s of "
                        + renderer.getDurationMs() / 1000 + " s");
            }
        }

        @Override
        public void onPlaying() {
            if (current()) {
                closeHeldStream();
                mDlnaProvider.remember(renderer.getDevice());
            }
        }

        @Override
        public boolean isNextExpected() {
            return current() && mStream != null && mListener != null && mListener.isNextExpected();
        }

        @Override
        public void onProgress(boolean playing, long positionMs, long durationMs) {
            if (!current()) {
                return;
            }
            if (positionMs > 0) {
                mLastPositionMs = positionMs;
            }
            if (mListener != null) {
                mListener.onRemoteProgress(playing, positionMs, durationMs);
            }
        }

        @Override
        public void onFinished() {
            logEnd("end of the video");
            if (current() && !mFinishedReported && mStream != null && mListener != null) {
                mFinishedReported = true;
                mListener.onRemoteFinished();
            }
        }

        @Override
        public void onStoppedOnTv() {
            logEnd("stopped on the TV");
            if (current()) {
                endDlna(mContext.getString(R.string.castbridge_stopped_on_tv), true);
            }
        }

        @Override
        public void onAwaitingPermission() {
            if (current()) {
                notice(mContext.getString(R.string.castbridge_dlna_confirm_on_tv));
            }
        }

        @Override
        public void onFailed(int reason, String detail) {
            if (!current()) {
                return;
            }
            mDlnaLog.add("Gave up: " + (reason == DlnaRenderer.FAIL_NOT_STARTED ? "never started"
                    : reason == DlnaRenderer.FAIL_REFUSED ? "refused" : "no answer") + (detail != null ? ", " + detail : ""));
            String name = renderer.getDevice().name;
            String message;
            if (reason == DlnaRenderer.FAIL_NOT_STARTED) {
                message = mContext.getString(R.string.castbridge_dlna_not_started);
            } else if (reason == DlnaRenderer.FAIL_REFUSED) {
                message = mContext.getString(R.string.castbridge_dlna_refused, name, detail != null ? detail : "?")
                        + "\n" + mContext.getString(R.string.castbridge_dlna_confirm_on_tv);
            } else {
                message = mContext.getString(R.string.castbridge_dlna_no_answer, name);
            }
            endDlna(message, true);
        }
    }

    /** Opens the stream on the DLNA TV (again, for a subtitle change), from startMs */
    private void loadDlna(final StreamSession stream, MediaSpec spec, long startMs) {
        DlnaRenderer renderer = mDlna;
        if (renderer == null) {
            return;
        }
        String srt = null;
        int active = captionIndex(spec, mQualityPrefs.getCaptionLanguage());
        if (active >= 0) {
            srt = stream.serve("cc" + active + ".srt", new CaptionResource(spec.captions.get(active), mFetcher, spec.headers, true));
        }
        final String srtUrl = srt;
        renderer.load(new DlnaRenderer.Load(stream.getUrl(), spec.title, stream.getDurationMs(), 0, srtUrl,
                Math.max(0, startMs), mime -> {
                    // Same bytes, under the name the TV takes; Samsung also finds its subtitles in this header
                    Map<String, String> headers = new LinkedHashMap<>();
                    if (srtUrl != null) {
                        headers.put("CaptionInfo.sec", srtUrl);
                    }
                    stream.serveMainAs(mime, headers);
                }));
    }

    /**
     * Stops using the DLNA TV: at once on the phone, Stop sent last to the TV.
     *
     * @param unselect also give the device list its "phone" choice back (not when the list itself changed it)
     */
    private void endDlna(String notice, boolean unselect) {
        DlnaRenderer renderer = mDlna;
        if (renderer == null) {
            return;
        }
        mDlna = null;
        renderer.release();
        mServer.setLog(null); // a Chromecast's requests are not noted
        if (mDlnaProvider != null) {
            mDlnaProvider.setConnected(null);
        }
        if (unselect) {
            unselectDlna(); // its onUnselect finds mDlna null: nothing more
        }
        onDisconnected();
        notice(notice);
    }

    private void unselectDlna() {
        try {
            MediaRouter router = MediaRouter.getInstance(mContext);
            MediaRouter.RouteInfo selected = router.getSelectedRoute();
            if (selected != null && selected.supportsControlCategory(DlnaRouteProvider.CATEGORY)) {
                router.getDefaultRoute().select();
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Unselect: " + e);
        }
    }

    private void notice(String message) {
        if (message != null && mListener != null) {
            mListener.onCastNotice(message);
        }
    }

    /** DLNA: the video the TV shows, paused, until the next one plays */
    private StreamSession mHeldStream;

    private void closeHeldStream() {
        if (mHeldStream != null) {
            mHeldStream.close();
            mHeldStream = null;
        }
    }

    private void closeStream() {
        closeHeldStream();
        if (mStream != null) {
            mStream.close();
            mStream = null;
        }
    }

    private CastSession currentSession() {
        if (mCastContext == null) {
            return null;
        }
        SessionManager manager = mCastContext.getSessionManager();
        return manager.getCurrentCastSession();
    }

    private RemoteMediaClient getClient() {
        CastSession s = currentSession();
        return s != null && s.isConnected() ? s.getRemoteMediaClient() : null;
    }

    private void error(String message) {
        Log.w(TAG, "Error: " + message);
        if (mListener != null) {
            mListener.onCastError(message);
        }
    }

    private void acquireWifiLock() {
        try {
            if (mWifiLock == null) {
                WifiManager wifi = (WifiManager) mContext.getSystemService(Context.WIFI_SERVICE);
                if (wifi == null) {
                    return;
                }
                mWifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "CastBridge");
                mWifiLock.setReferenceCounted(false);
            }
            mWifiLock.acquire();
        } catch (Exception e) {
            Log.w(TAG, "Wi-Fi lock: " + e);
        }
    }

    private void releaseWifiLock() {
        try {
            if (mWifiLock != null && mWifiLock.isHeld()) {
                mWifiLock.release();
            }
        } catch (Exception ignored) {
        }
    }
}

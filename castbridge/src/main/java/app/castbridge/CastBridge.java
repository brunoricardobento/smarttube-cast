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
import com.google.android.gms.cast.TextTrackStyle;
import com.google.android.gms.cast.framework.CastContext;
import com.google.android.gms.cast.framework.CastSession;
import com.google.android.gms.cast.framework.SessionManager;
import com.google.android.gms.cast.framework.SessionManagerListener;
import com.google.android.gms.cast.framework.media.RemoteMediaClient;
import com.google.android.gms.common.ConnectionResult;
import com.google.android.gms.common.GoogleApiAvailability;
import com.google.android.gms.common.images.WebImage;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import app.castbridge.cast.RoutePicker;
import app.castbridge.net.Fetcher;
import app.castbridge.net.HttpUrlFetcher;
import app.castbridge.net.NetUtils;
import app.castbridge.server.LocalHttpServer;

/**
 * What the app calls. One per process ({@link #get(Context)}); every method on the main thread.
 * <pre>
 *  button pressed -> {@link #requestCast}: picker if not connected; once a device is chosen, or right away if one is,
 *  the video's streams are downloaded to the cache, remuxed, served on the LAN and loaded on the device.
 * </pre>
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
    private int mGeneration;
    private long mLastPositionMs = -1;
    private boolean mFinishedReported;
    private WifiManager.WifiLock mWifiLock;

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
            onDisconnected();
        }

        @Override
        public void onSessionStartFailed(CastSession session, int error) {
            mPending = null;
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
            if (status.getPlayerState() == MediaStatus.PLAYER_STATE_IDLE) {
                int reason = status.getIdleReason();
                if (reason == MediaStatus.IDLE_REASON_FINISHED && !mFinishedReported && mStream != null) {
                    mFinishedReported = true;
                    mListener.onRemoteFinished();
                } else if (reason == MediaStatus.IDLE_REASON_ERROR) {
                    mListener.onCastError("the device could not play the video");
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
        RemoteMediaClient c = getClient();
        MediaSpec spec = mCurrentSpec;
        if (c == null || spec == null) {
            return;
        }
        int index = captionIndex(spec, language);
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

    /** Starts the Cast framework early so devices are already discovered when the button is pressed */
    public boolean init() {
        if (mCastContext != null) {
            return true;
        }
        if (!isAvailable(mContext)) {
            return false;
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
            return false;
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
        CastSession s = currentSession();
        return s != null && s.isConnected();
    }

    /** Name of the connected device ("" when none) */
    public String getDeviceName() {
        CastSession s = currentSession();
        return s != null && s.getCastDevice() != null ? s.getCastDevice().getFriendlyName() : "";
    }

    /** Opens the picker (or, when connected, the device dialog with "Stop casting") */
    public void showPicker(Activity activity) {
        if (!init()) {
            return;
        }
        RoutePicker.show(activity, mCastContext);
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
            RoutePicker.show(activity, mCastContext);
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
        CastSession session = currentSession();
        if (session == null || !session.isConnected()) {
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
        final MediaSpec picked = spec.pickedFor(currentPreset());
        if (picked.streams.isEmpty()) {
            error(mContext.getString(R.string.castbridge_no_stream));
            return;
        }
        // WebM (VP9) cannot go as one MP4: DASH
        final StreamSession.Mode mode = picked.streams.needsDash() ? StreamSession.Mode.DASH : getMode();
        if (mListener != null) {
            mListener.onStreamsChosen(picked.streams.label() + (mode == StreamSession.Mode.DASH ? " (DASH)" : ""));
        }

        closeStream();
        mCurrentSpec = picked;
        mFinishedReported = false;
        CastKeepAliveService.showVideo(mContext, getDeviceName(), spec.id, spec.title); // tap: back to this video
        CastReturnChip.update(true, spec.id, spec.title); // and on the app's other screens
        final int generation = ++mGeneration;
        final Fetcher fetcher = mFetcher;
        final File cacheRoot = new File(mContext.getCacheDir(), "castbridge");

        mWorker.execute(() -> {
            StreamSession stream = null;
            String failure = null;
            try {
                mServer.start();
                stream = StreamSession.open(picked, mode, fetcher, mServer, cacheRoot, host);
            } catch (IOException | RuntimeException e) {
                Log.e(TAG, "Prepare failed", e);
                failure = e.getMessage() != null ? e.getMessage() : e.toString();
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
                    error(error);
                    return;
                }
                mStream = ready;
                load(ready, picked);
            });
        });
    }

    /**
     * Each play / pause / seek makes the TV show its title and progress bar for a few seconds: commands that would
     * change nothing are not sent, and the ones sent are counted (shown with the stats, to spot a loop).
     */
    private int mCommands;

    public void play() {
        RemoteMediaClient c = getClient();
        if (c != null && !c.isPlaying()) {
            mCommands++;
            c.play();
        }
    }

    public void pause() {
        RemoteMediaClient c = getClient();
        if (c != null && !c.isPaused()) {
            mCommands++;
            c.pause();
        }
    }

    public void seekTo(long positionMs) {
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
        RemoteMediaClient c = getClient();
        if (c != null) {
            mCommands++;
            c.setPlaybackRate(Math.max(0.5, Math.min(2.0, rate)));
        }
    }

    public double getPlaybackRate() {
        RemoteMediaClient c = getClient();
        MediaStatus status = c != null ? c.getMediaStatus() : null;
        return status != null && status.getPlaybackRate() > 0 ? status.getPlaybackRate() : 1.0;
    }

    public boolean isMuted() {
        CastSession s = currentSession();
        try {
            return s != null && s.isMute();
        } catch (Exception e) {
            return false;
        }
    }

    public void setMuted(boolean muted) {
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

    /** @return the TV's new volume (0..1), or -1 when not casting */
    public double adjustVolume(double delta) {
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
        RemoteMediaClient c = getClient();
        return c != null && c.isPlaying();
    }

    public long getRemotePositionMs() {
        RemoteMediaClient c = getClient();
        return c != null ? c.getApproximateStreamPosition() : -1;
    }

    /** Ends casting (and stops the receiver app on the device) */
    public void stopCasting() {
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
        acquireWifiLock();
        String name = session.getCastDevice() != null ? session.getCastDevice().getFriendlyName() : "";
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

        // Subtitles: every track is declared (switching is then instant); the phone downloads one when the TV asks
        java.util.List<MediaTrack> tracks = new java.util.ArrayList<>();
        for (int i = 0; i < spec.captions.size(); i++) {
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
        int active = captionIndex(spec, mQualityPrefs.getCaptionLanguage());
        if (active >= 0) {
            request.setActiveTrackIds(new long[] {CAPTION_TRACK_BASE + active});
        }

        client.load(request.build()).setResultCallback(result -> {
            if (!result.getStatus().isSuccess()) {
                error("load " + result.getStatus().getStatusCode());
            }
        });
    }

    private void closeStream() {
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

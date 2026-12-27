package app.castbridge.dlna;

import java.io.IOException;
import java.util.concurrent.Executor;

/**
 * Plays on one DLNA TV with AVTransport: opens the video (SetAVTransportURI + Play), waits for the TV's OK, then
 * follows it by asking its state every second (no UPnP events: they need a server the TV calls back).
 * <p>
 * Threads: every public method and every {@link Callback} on the main thread; the TV is only called on the network
 * executor (one thread), where each call has a time limit. A newer load or a stop bumps the generation: what an
 * older one still has queued is dropped, and Stop, queued last, is the last thing the TV hears.
 */
public final class DlnaRenderer {
    /** Every second: the TV's state and position */
    static final long POLL_MS = 1_000;
    /** While the TV has not started: Play again this often */
    static final long RETRY_PLAY_MS = 4_000;
    /** ... and after this long, ask the user to confirm on the TV */
    static final long HINT_MS = 8_000;
    /** ... and give up after this */
    static final long GIVE_UP_MS = 120_000;
    /** No answer at all for this long: the TV is gone */
    static final long NO_ANSWER_MS = 20_000;
    /** The same UPnP error (other than 705) this many times in a row while starting: the TV refuses the video */
    static final int MAX_REFUSALS = 3;
    /** STOPPED this close to the end counts as the end of the video */
    static final long END_MARGIN_MS = 5_000;
    /** Some TVs never say STOPPED at the end: this close to it, without moving for END_STILL_MS, counts too */
    static final long END_STILL_MARGIN_MS = 2_000;
    static final long END_STILL_MS = 5_000;
    /** The time since the last known position counts as played, up to this */
    static final long MAX_UNSEEN_MS = 20_000;
    /** Paused this long before the end when another video follows, so that the TV does not close its player */
    static final long END_PAUSE_MS = 1_500;
    /** ... and when none came after this long, it plays to its end */
    static final long END_WAIT_MS = 20_000;
    /** A video opened over a paused one that is still loading after this: opened again the usual way, with Stop first */
    static final long DIRECT_LIMIT_MS = 12_000;
    static final long SEEK_CHECK_MS = 3_000;
    static final int SEEK_TRIES = 3;
    /** A seek that lands this far from where it should is sent again */
    static final long SEEK_TOLERANCE_MS = 5_000;

    public static final int FAIL_NO_ANSWER = 1;
    /** Gave up waiting for the TV to start: most likely its OK was never given */
    public static final int FAIL_NOT_STARTED = 2;
    /** The TV refused the video with a UPnP error (detail) */
    public static final int FAIL_REFUSED = 3;

    public interface Callback {
        /** The TV plays the video just loaded */
        void onPlaying();

        void onProgress(boolean playing, long positionMs, long durationMs);

        /** It reached the end (stopped, or paused just before it: see {@link #isNextExpected}) */
        void onFinished();

        /** Another video follows this one: the TV is kept on its last image instead of closing its player */
        boolean isNextExpected();

        /** It was stopped on the TV (its remote) before the end */
        void onStoppedOnTv();

        /** Still not started after a few seconds: the TV may be asking the user to allow this phone */
        void onAwaitingPermission();

        void onFailed(int reason, String detail);
    }

    /** The main thread's scheduling, and its clock (a fake in tests) */
    public interface Clock {
        void post(Runnable r);

        void postDelayed(Runnable r, long delayMs);

        void cancel(Runnable r);

        long now();
    }

    /** Called on the network thread with the MIME type the TV takes, before it is asked to open the video */
    public interface MimeListener {
        void onMime(String mime);
    }

    /** What to open */
    public static final class Load {
        final String url;
        final String title;
        final long durationMs;
        final long sizeBytes;
        final String srtUrl;
        final long startMs;
        final MimeListener mimeListener;

        public Load(String url, String title, long durationMs, long sizeBytes, String srtUrl, long startMs,
                    MimeListener mimeListener) {
            this.url = url;
            this.title = title;
            this.durationMs = durationMs;
            this.sizeBytes = sizeBytes;
            this.srtUrl = srtUrl;
            this.startMs = startMs;
            this.mimeListener = mimeListener;
        }
    }

    private final DlnaDevice mDevice;
    private final DlnaHttp mHttp;
    private final Executor mNet;
    private final Clock mMain;
    private final Callback mCallback;
    private final Runnable mPollTick = this::poll;
    private final Runnable mEndPause = this::pauseAtEnd;
    private final Runnable mEndWait = this::playToTheEnd;

    /** Read on the network thread */
    private volatile int mGen;
    private volatile String mMime;

    // Main thread only
    private boolean mReleased;
    private boolean mActive;
    private boolean mStarted;
    private Load mLoad;
    private long mLoadAt;
    private long mLastPlayAt;
    private boolean mUriSet;
    private boolean mPlayRefused;
    private boolean mHintShown;
    private boolean mStartBusy;
    private boolean mPollBusy;
    private long mLastAnswerAt;
    private int mRefusals;
    private String mLastError;
    private int mStopSentGen = -1;
    private String mState;
    private long mPositionMs = -1;
    private long mDurationMs = -1;
    /** When the TV last gave a position while playing, or -1 (paused, not started) */
    private long mPlayingAt = -1;
    /** When the position last changed */
    private long mMovedAt;
    private long mPendingStartMs;
    private long mSeekTarget = -1;
    private long mSeekSentAt;
    private long mSeekCheckAt;
    private int mSeekTries;
    /** The TV shows the last video, paused, while the next one is prepared */
    private boolean mHeld;
    /** The current video was opened over a paused one, without Stop */
    private boolean mDirect;
    private boolean mEndPausePending;
    private boolean mPausedAtEnd;
    private int mVolume = -1;
    private boolean mVolumeBusy;
    private boolean mMuted;

    public DlnaRenderer(DlnaDevice device, DlnaHttp http, Executor net, Clock main, Callback callback) {
        mDevice = device;
        mHttp = http;
        mNet = net;
        mMain = main;
        mCallback = callback;
    }

    public DlnaDevice getDevice() {
        return mDevice;
    }

    /** Asks the TV once which types it takes and its volume (the answers come later; nothing waits for them) */
    public void connect() {
        mNet.execute(() -> {
            ensureMime();
            int volume = -1;
            boolean muted = false;
            try {
                volume = Integer.parseInt(String.valueOf(DlnaXml.soapValue(Soap.call(mHttp, mDevice.renderingControlUrl,
                        Soap.RC, "GetVolume", "InstanceID", "0", "Channel", "Master"), "CurrentVolume")).trim());
                muted = "1".equals(DlnaXml.soapValue(Soap.call(mHttp, mDevice.renderingControlUrl, Soap.RC, "GetMute",
                        "InstanceID", "0", "Channel", "Master"), "CurrentMute"));
            } catch (IOException | NumberFormatException ignored) {
            }
            final int v = volume;
            final boolean m = muted;
            mMain.post(() -> {
                if (mVolume < 0) {
                    mVolume = v;
                }
                mMuted = m;
            });
        });
    }

    /** Opens a video (replacing the one before). Seeks to startMs once the TV plays. */
    public void load(Load load) {
        if (mReleased) {
            return;
        }
        final int g = ++mGen;
        mLoad = load;
        mActive = true;
        mStarted = false;
        mLoadAt = mMain.now();
        mLastPlayAt = mLoadAt;
        mUriSet = false;
        mPlayRefused = false;
        mHintShown = false;
        mStartBusy = true;
        mLastAnswerAt = mLoadAt;
        mRefusals = 0;
        mLastError = null;
        mState = null;
        mPositionMs = load.startMs > 0 ? load.startMs : 0;
        mDurationMs = load.durationMs;
        mPendingStartMs = load.startMs;
        mPlayingAt = -1;
        mMovedAt = mLoadAt;
        mSeekTarget = -1;
        mMain.cancel(mPollTick);
        cancelEnd();
        final boolean direct = mHeld;
        mDirect = direct;
        mHeld = false;
        mMain.postDelayed(mPollTick, POLL_MS);
        mNet.execute(() -> start(g, load, !direct, direct));
    }

    /**
     * Network thread: [Stop], SetAVTransportURI, then Play.
     *
     * @param direct over a paused video, without Stop: a TV that refuses gets Stop after all
     */
    private void start(int g, Load load, boolean stopFirst, boolean direct) {
        if (g != mGen) {
            return;
        }
        String mime = ensureMime();
        boolean uriSet = false;
        boolean refused = false;
        String error = null;
        boolean upnpError = false;
        try {
            if (stopFirst) {
                try {
                    Soap.call(mHttp, mDevice.avTransportUrl, Soap.AVT, "Stop", "InstanceID", "0");
                } catch (IOException ignored) {
                    // nothing was playing, or the TV does not mind
                }
            }
            if (g != mGen) {
                return;
            }
            if (load.mimeListener != null) {
                load.mimeListener.onMime(mime);
            }
            String didl = Didl.build(load.title, load.url, mime, load.durationMs, load.sizeBytes, load.srtUrl);
            try {
                setUri(load, didl);
            } catch (IOException e) {
                if (!direct || g != mGen) {
                    throw e;
                }
                try {
                    Soap.call(mHttp, mDevice.avTransportUrl, Soap.AVT, "Stop", "InstanceID", "0");
                } catch (IOException ignored) {
                    // the next call tells
                }
                if (g != mGen) {
                    return;
                }
                setUri(load, didl);
            }
            uriSet = true;
            if (g != mGen) {
                return;
            }
            refused = !sendPlay();
        } catch (Soap.UpnpException e) {
            // 705: locked, usually waiting for the user's OK on the TV. Others are tried again a few times too: some
            // TVs answer with an error while their question is on screen.
            refused = true;
            if (e.code != 705) {
                upnpError = true;
                error = e.getMessage();
            }
        } catch (IOException e) {
            // No answer in time (a TV may hold it while it asks the user): tried again; polling tells if it is gone
            refused = true;
            error = e.getMessage();
        }
        final boolean set = uriSet;
        final boolean wasRefused = refused;
        final String detail = error;
        final boolean isUpnpError = upnpError;
        mMain.post(() -> {
            if (g != mGen) {
                return;
            }
            mStartBusy = false;
            mUriSet = mUriSet || set;
            mPlayRefused = wasRefused;
            if (detail != null) {
                mLastError = detail;
            }
            mRefusals = isUpnpError ? mRefusals + 1 : 0;
            if (mRefusals >= MAX_REFUSALS && mActive && !mStarted) {
                fail(FAIL_REFUSED, mLastError);
            }
        });
    }

    private void setUri(Load load, String didl) throws IOException {
        Soap.call(mHttp, mDevice.avTransportUrl, Soap.AVT, "SetAVTransportURI", "InstanceID", "0",
                "CurrentURI", load.url, "CurrentURIMetaData", didl);
    }

    /** Network thread. @return false when the TV refused it (705) */
    private boolean sendPlay() throws IOException {
        try {
            Soap.call(mHttp, mDevice.avTransportUrl, Soap.AVT, "Play", "InstanceID", "0", "Speed", "1");
            return true;
        } catch (Soap.UpnpException e) {
            if (e.code == 705) {
                return false;
            }
            throw e;
        }
    }

    private String ensureMime() {
        String mime = mMime;
        if (mime == null) {
            String sink = null;
            try {
                sink = DlnaXml.soapValue(Soap.call(mHttp, mDevice.connectionManagerUrl, Soap.CM, "GetProtocolInfo"), "Sink");
            } catch (IOException ignored) {
            }
            mime = Soap.mp4MimeFor(sink);
            if (sink != null) {
                mMime = mime; // asked again next time when the TV did not answer
            }
        }
        return mime;
    }

    private void poll() {
        if (mReleased || !mActive) {
            return;
        }
        mMain.postDelayed(mPollTick, POLL_MS);
        if (mPollBusy) {
            return; // the TV is slow: never more than one question at a time
        }
        mPollBusy = true;
        final int g = mGen;
        mNet.execute(() -> {
            if (g != mGen) {
                mMain.post(() -> mPollBusy = false);
                return;
            }
            String state = null;
            long position = -1;
            long duration = -1;
            try {
                state = DlnaXml.soapValue(Soap.call(mHttp, mDevice.avTransportUrl, Soap.AVT, "GetTransportInfo",
                        "InstanceID", "0"), "CurrentTransportState");
                String info = Soap.call(mHttp, mDevice.avTransportUrl, Soap.AVT, "GetPositionInfo", "InstanceID", "0");
                position = Soap.parseTime(DlnaXml.soapValue(info, "RelTime"));
                duration = Soap.parseTime(DlnaXml.soapValue(info, "TrackDuration"));
            } catch (IOException ignored) {
            }
            final String s = state;
            final long p = position;
            final long d = duration;
            mMain.post(() -> {
                mPollBusy = false;
                if (g == mGen && mActive) {
                    onPolled(s, p, d);
                }
            });
        });
    }

    private void onPolled(String state, long position, long duration) {
        long now = mMain.now();
        if (state == null) {
            if (now - mLastAnswerAt >= NO_ANSWER_MS) {
                fail(FAIL_NO_ANSWER, mLastError);
            }
            return;
        }
        mLastAnswerAt = now;
        mState = state;

        if (!mStarted) {
            if ("PLAYING".equals(state)) {
                mStarted = true;
                mCallback.onPlaying();
                if (mPendingStartMs > 2_000) {
                    seekNow(mPendingStartMs);
                }
                mPendingStartMs = 0;
                return;
            }
            if (now - mLoadAt >= GIVE_UP_MS) {
                fail(FAIL_NOT_STARTED, mLastError);
                return;
            }
            if (!mHintShown && now - mLoadAt >= HINT_MS) {
                mHintShown = true;
                mCallback.onAwaitingPermission();
            }
            boolean stuck = mPlayRefused || "STOPPED".equals(state) || "TRANSITIONING".equals(state)
                    || "NO_MEDIA_PRESENT".equals(state) || "PAUSED_PLAYBACK".equals(state);
            if (stuck && !mStartBusy && now - mLastPlayAt >= RETRY_PLAY_MS) {
                retryStart();
            }
            return;
        }

        if ("PLAYING".equals(state) || "PAUSED_PLAYBACK".equals(state)) {
            boolean playing = "PLAYING".equals(state);
            if (duration > 0) {
                mDurationMs = duration;
            }
            // Going back to 0 at the end, before saying STOPPED, is not a position
            boolean reset = position == 0 && isAtEnd(mPositionMs, durationMs());
            if (position >= 0 && !reset) {
                if (position != mPositionMs) {
                    mMovedAt = now;
                }
                mPositionMs = position;
                mPlayingAt = playing ? now : -1;
            }
            checkSeek(now, position);
            if (playing && stillAtEnd(now)) {
                end();
                mCallback.onFinished();
                return;
            }
            if (playing && !reset && position > 0) {
                planEndPause(position);
            }
            mCallback.onProgress(playing, mPositionMs, mDurationMs);
        } else if ("STOPPED".equals(state) || "NO_MEDIA_PRESENT".equals(state)) {
            // The last position known is up to a few seconds old: count what played since
            long reached = mPositionMs + (mPlayingAt >= 0 ? Math.min(now - mPlayingAt, MAX_UNSEEN_MS) : 0);
            boolean atEnd = isAtEnd(reached, durationMs());
            end();
            if (atEnd) {
                mCallback.onFinished();
            } else {
                mCallback.onStoppedOnTv();
            }
        } else if (stillAtEnd(now)) {
            end();
            mCallback.onFinished();
        }
        // TRANSITIONING: buffering (after a seek): wait
    }

    /** Near the end, with another video to follow: pause just before it (positions come in whole seconds, once a second) */
    private void planEndPause(long position) {
        long left = mDurationMs - position - END_PAUSE_MS;
        if (mEndPausePending || mDurationMs < 10_000 || left > POLL_MS + 500 || !mCallback.isNextExpected()) {
            return;
        }
        mEndPausePending = true;
        mMain.postDelayed(mEndPause, Math.max(0, left));
    }

    private void pauseAtEnd() {
        mEndPausePending = false;
        if (mReleased || !mActive || !"PLAYING".equals(mState)) {
            return;
        }
        command("Pause", "InstanceID", "0");
        end();
        mPausedAtEnd = true;
        mMain.postDelayed(mEndWait, END_WAIT_MS);
        mCallback.onFinished();
    }

    /** No other video came: let this one end, and the TV do as it always does then */
    private void playToTheEnd() {
        if (mReleased || !mPausedAtEnd) {
            return;
        }
        mPausedAtEnd = false;
        final int g = mGen;
        mNet.execute(() -> {
            if (g != mGen) {
                return;
            }
            try {
                sendPlay();
            } catch (IOException ignored) {
                // it stays paused
            }
        });
    }

    private void cancelEnd() {
        mMain.cancel(mEndPause);
        mMain.cancel(mEndWait);
        mEndPausePending = false;
        mPausedAtEnd = false;
    }

    private boolean stillAtEnd(long now) {
        long duration = durationMs();
        return duration > 0 && mPositionMs >= duration - END_STILL_MARGIN_MS && now - mMovedAt >= END_STILL_MS;
    }

    /** The shorter of what the TV and the phone say: a TV may add a second or two that never play */
    private long durationMs() {
        long own = mLoad != null ? mLoad.durationMs : -1;
        return own > 0 && mDurationMs > 0 ? Math.min(own, mDurationMs) : Math.max(own, mDurationMs);
    }

    static boolean isAtEnd(long positionMs, long durationMs) {
        return durationMs > 0 && positionMs >= durationMs - END_MARGIN_MS;
    }

    private void retryStart() {
        mLastPlayAt = mMain.now();
        mStartBusy = true;
        final int g = mGen;
        final Load load = mLoad;
        if (mDirect) {
            if ("TRANSITIONING".equals(mState) && !mPlayRefused && mLastPlayAt - mLoadAt < DIRECT_LIMIT_MS) {
                mStartBusy = false; // loading: give it time
                return;
            }
            mDirect = false; // opening over the paused video did not work: the usual way
            mUriSet = false;
            mNet.execute(() -> start(g, load, true, false));
            return;
        }
        final boolean uriSet = mUriSet;
        if (!uriSet) {
            mNet.execute(() -> start(g, load, false, false));
            return;
        }
        mNet.execute(() -> {
            if (g != mGen) {
                return;
            }
            boolean refused;
            try {
                refused = !sendPlay();
            } catch (IOException e) {
                refused = true; // keeps trying until the limit
            }
            final boolean r = refused;
            mMain.post(() -> {
                if (g == mGen) {
                    mStartBusy = false;
                    mPlayRefused = r;
                }
            });
        });
    }

    private void fail(int reason, String detail) {
        end();
        mCallback.onFailed(reason, detail);
    }

    private void end() {
        mActive = false;
        mMain.cancel(mPollTick);
        mMain.cancel(mEndPause);
        mEndPausePending = false;
    }

    // --- commands (main thread) ---

    public void play() {
        command("Play", "InstanceID", "0", "Speed", "1");
        if (mStarted) {
            mState = "PLAYING";
        }
    }

    public void pause() {
        mMain.cancel(mEndPause);
        mEndPausePending = false;
        command("Pause", "InstanceID", "0");
        if (mStarted) {
            mState = "PAUSED_PLAYBACK";
        }
    }

    /** Before the TV plays, remembered and done once it does */
    public void seek(long positionMs) {
        if (!mActive) {
            return;
        }
        if (!mStarted) {
            mPendingStartMs = positionMs;
            mPositionMs = positionMs;
            return;
        }
        seekNow(positionMs);
    }

    private void seekNow(long positionMs) {
        mMain.cancel(mEndPause);
        mEndPausePending = false;
        mSeekTarget = Math.max(0, positionMs);
        mSeekTries = 1;
        mSeekSentAt = mMain.now();
        mSeekCheckAt = mSeekSentAt + SEEK_CHECK_MS;
        mPositionMs = mSeekTarget;
        mPlayingAt = -1;
        mMovedAt = mSeekSentAt;
        command("Seek", "InstanceID", "0", "Unit", "REL_TIME", "Target", Soap.formatTime(mSeekTarget));
    }

    /** Some TVs ignore a seek right after they start: checked a few seconds later, and sent again */
    private void checkSeek(long now, long position) {
        if (mSeekTarget < 0 || now < mSeekCheckAt || position < 0) {
            return;
        }
        long expected = mSeekTarget + ("PLAYING".equals(mState) ? now - mSeekSentAt : 0);
        if (Math.abs(position - expected) > SEEK_TOLERANCE_MS && mSeekTries < SEEK_TRIES) {
            mSeekTries++;
            mSeekSentAt = now;
            mSeekCheckAt = now + SEEK_CHECK_MS;
            command("Seek", "InstanceID", "0", "Unit", "REL_TIME", "Target", Soap.formatTime(mSeekTarget));
        } else {
            mSeekTarget = -1;
        }
    }

    private void command(String action, String... args) {
        if (!mActive) {
            return;
        }
        final int g = mGen;
        mNet.execute(() -> {
            if (g != mGen) {
                return;
            }
            try {
                Soap.call(mHttp, mDevice.avTransportUrl, Soap.AVT, action, args);
            } catch (IOException ignored) {
                // the next poll shows what the TV did
            }
        });
    }

    /** 0..100; the latest value wins when the TV is slow */
    public void setVolume(int volume) {
        mVolume = Math.max(0, Math.min(100, volume));
        sendVolume();
    }

    /** @return the new volume 0..1, or -1 while the TV's volume is not known yet (it is asked, then changed) */
    public double adjustVolume(double delta) {
        if (mVolume < 0) {
            final int step = (int) Math.round(delta * 100);
            mNet.execute(() -> {
                int v;
                try {
                    v = Integer.parseInt(String.valueOf(DlnaXml.soapValue(Soap.call(mHttp, mDevice.renderingControlUrl,
                            Soap.RC, "GetVolume", "InstanceID", "0", "Channel", "Master"), "CurrentVolume")).trim());
                } catch (IOException | NumberFormatException e) {
                    return;
                }
                final int known = v;
                mMain.post(() -> setVolume((mVolume >= 0 ? mVolume : known) + step));
            });
            return -1;
        }
        setVolume(mVolume + (int) Math.round(delta * 100));
        return mVolume / 100.0;
    }

    public int getVolume() {
        return mVolume;
    }

    private void sendVolume() {
        if (mVolumeBusy || mReleased) {
            return;
        }
        mVolumeBusy = true;
        final int v = mVolume;
        mNet.execute(() -> {
            try {
                Soap.call(mHttp, mDevice.renderingControlUrl, Soap.RC, "SetVolume", "InstanceID", "0",
                        "Channel", "Master", "DesiredVolume", String.valueOf(v));
            } catch (IOException ignored) {
            }
            mMain.post(() -> {
                mVolumeBusy = false;
                if (mVolume != v) {
                    sendVolume();
                }
            });
        });
    }

    public boolean isMuted() {
        return mMuted;
    }

    public void setMuted(boolean muted) {
        if (mReleased) {
            return;
        }
        mMuted = muted;
        mNet.execute(() -> {
            try {
                Soap.call(mHttp, mDevice.renderingControlUrl, Soap.RC, "SetMute", "InstanceID", "0",
                        "Channel", "Master", "DesiredMute", muted ? "1" : "0");
            } catch (IOException ignored) {
            }
        });
    }

    public boolean isPlaying() {
        return "PLAYING".equals(mState);
    }

    /** Started (the TV played the current video at least once) */
    public boolean isStarted() {
        return mStarted;
    }

    public long getPositionMs() {
        return mPositionMs;
    }

    public long getDurationMs() {
        return mDurationMs;
    }

    /**
     * Another video is being prepared: the TV stays on the current one, paused, so that it does not close its player.
     * Its file must stay until the next video plays.
     *
     * @return false when nothing was playing yet: stopped instead, the file can go
     */
    public boolean hold() {
        if (mReleased) {
            return false;
        }
        if (mHeld) {
            return true; // yet another video, before the last one was sent
        }
        if (!mStarted || mStopSentGen == mGen) {
            stop();
            return false;
        }
        final boolean paused = mPausedAtEnd;
        final int g = paused ? mGen : ++mGen; // at the end, its Pause may still be queued
        end();
        cancelEnd();
        mState = null;
        mHeld = true;
        if (!paused) {
            mNet.execute(() -> {
                if (g != mGen) {
                    return;
                }
                try {
                    Soap.call(mHttp, mDevice.avTransportUrl, Soap.AVT, "Pause", "InstanceID", "0");
                } catch (IOException ignored) {
                    // already paused or stopped
                }
            });
        }
        return true;
    }

    /**
     * Stops at once: nothing queued for the video reaches the TV after this, and Stop is sent last (the phone does not
     * wait for it). No callback after this.
     */
    public void stop() {
        mStopSentGen = ++mGen;
        mState = null;
        mHeld = false;
        end();
        cancelEnd();
        mNet.execute(() -> {
            try {
                Soap.call(mHttp, mDevice.avTransportUrl, Soap.AVT, "Stop", "InstanceID", "0");
            } catch (IOException ignored) {
            }
        });
    }

    /** Stop, and nothing else will be sent */
    public void release() {
        if (!mReleased) {
            if (mStopSentGen != mGen) {
                stop();
            }
            mReleased = true;
        }
    }
}

package app.castbridge;

/**
 * A video another app sent to this one (its Share menu, a YouTube link, an "external downloader" button), until the
 * player has it: then the list of TVs opens once, without a tap on the Cast button. Main thread only.
 */
public final class VideoHandOff {
    /** Marks the app's own "back to the video" links, which are not another app's */
    public static final String EXTRA_OWN = "castbridge_own";
    /** A video that takes longer than this to reach the player is no longer what the user is waiting for */
    static final long VALID_MS = 60_000;

    private static final VideoHandOff INSTANCE = new VideoHandOff();

    private String mVideoId;
    private long mSinceMs;

    VideoHandOff() {
    }

    public static VideoHandOff get() {
        return INSTANCE;
    }

    /** The app was opened with this video; null when it was opened with something else, or by itself */
    public void arrived(String videoId, long nowMs) {
        mVideoId = videoId;
        mSinceMs = nowMs;
    }

    /** The player has this video: true once, if it is the one that was sent */
    public boolean take(String videoId, long nowMs) {
        if (mVideoId == null) {
            return false;
        }
        if (nowMs - mSinceMs > VALID_MS) {
            mVideoId = null;
            return false;
        }
        if (!mVideoId.equals(videoId)) {
            return false;
        }
        mVideoId = null;
        return true;
    }
}

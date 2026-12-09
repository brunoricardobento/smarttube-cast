package app.castbridge;

import java.util.List;

/**
 * Picks streams a first-generation Chromecast (v2) plays: H.264 up to 1080p at 30 fps and AAC, in MP4.
 */
public final class StreamPicker {
    public static final int DEFAULT_MAX_HEIGHT = 1080;
    public static final int DEFAULT_MAX_FPS = 30;

    public static final class Selection {
        /** Adaptive pair (both set), or null */
        public final StreamCandidate video, audio;
        /** Single file with video and sound together (fallback, low quality), or null */
        public final StreamCandidate progressive;

        Selection(StreamCandidate video, StreamCandidate audio, StreamCandidate progressive) {
            this.video = video;
            this.audio = audio;
            this.progressive = progressive;
        }

        public boolean isAdaptive() {
            return video != null && audio != null;
        }

        public boolean isEmpty() {
            return !isAdaptive() && progressive == null;
        }

        @Override
        public String toString() {
            return isAdaptive() ? "video " + video + " + audio " + audio : "progressive " + progressive;
        }
    }

    private StreamPicker() {
    }

    public static Selection pick(List<StreamCandidate> adaptive, List<StreamCandidate> progressive) {
        return pick(adaptive, progressive, DEFAULT_MAX_HEIGHT, DEFAULT_MAX_FPS);
    }

    public static Selection pick(List<StreamCandidate> adaptive, List<StreamCandidate> progressive, int maxHeight, int maxFps) {
        StreamCandidate video = null;
        StreamCandidate audio = null;

        if (adaptive != null) {
            for (StreamCandidate c : adaptive) {
                if (!usable(c)) {
                    continue;
                }
                if (c.isVideo() && c.isH264() && c.height > 0 && c.height <= maxHeight && (c.fps <= 0 || c.fps <= maxFps)) {
                    if (video == null || betterVideo(c, video)) {
                        video = c;
                    }
                } else if (c.isAudio() && c.isAac()) {
                    if (audio == null || audioScore(c) > audioScore(audio)) {
                        audio = c;
                    }
                }
            }
        }

        StreamCandidate single = null;

        if (progressive != null) {
            for (StreamCandidate c : progressive) {
                if (c == null || c.url == null || !c.isMp4Container() || !c.isVideo()) {
                    continue;
                }
                if (c.height > maxHeight) {
                    continue;
                }
                if (single == null || c.height > single.height) {
                    single = c;
                }
            }
        }

        if (video == null || audio == null) {
            video = null;
            audio = null;
        }

        return new Selection(video, audio, single);
    }

    private static boolean usable(StreamCandidate c) {
        return c != null && c.url != null && c.isMp4Container() && !c.isOtf && c.hasIndex();
    }

    private static boolean betterVideo(StreamCandidate a, StreamCandidate b) {
        if (a.height != b.height) {
            return a.height > b.height;
        }
        return a.bitrate > b.bitrate;
    }

    private static int audioScore(StreamCandidate c) {
        int score = 0;
        if (!c.isDrc) {
            score += 1000;
        }
        if (!c.isVb) {
            score += 1000;
        }
        // Original language, not a dubbed track
        String x = c.xtags != null ? c.xtags : "";
        if (x.contains("acont=original")) {
            score += 500;
        } else if (!x.contains("acont=dubbed") && !x.contains("acont=descriptive") && !x.contains("acont=secondary")) {
            score += 400;
        }
        // itag 140 is AAC-LC 128 kbps 44.1 kHz stereo, the safest one for old receivers
        if ("140".equals(c.itag)) {
            score += 100;
        }
        score += (int) Math.min(c.bitrate / 10_000, 50);
        return score;
    }
}

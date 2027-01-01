package app.castbridge;

import java.util.List;

/**
 * Picks the streams to cast for a quality favourite: the best video in its codec up to its resolution and frame rate,
 * plus AAC sound. The built-in favourite is what a first-generation Chromecast (v2) plays: H.264 up to 1080p at 30 fps.
 * When the video has nothing in the favourite's codec, H.264 is used (YouTube always has it).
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

        /** WebM video (VP9) cannot be joined into one MP4: it goes as DASH */
        public boolean needsDash() {
            return isAdaptive() && video.isWebm();
        }

        /** What the TV gets: "2160p60 VP9 + AAC", "360p H.264" */
        public String label() {
            if (isAdaptive()) {
                QualityPreset.Codec codec = video.videoCodec();
                return video.height + "p" + (video.fps > 0 ? video.fps : "") + " "
                        + (codec != null ? codec.label : "?") + " + AAC";
            }
            if (progressive != null) {
                QualityPreset.Codec codec = progressive.videoCodec();
                return progressive.height + "p " + (codec != null ? codec.label : "MP4");
            }
            return "";
        }

        @Override
        public String toString() {
            return isAdaptive() ? "video " + video + " + audio " + audio : "progressive " + progressive;
        }
    }

    private StreamPicker() {
    }

    public static Selection pick(List<StreamCandidate> adaptive, List<StreamCandidate> progressive) {
        return pick(adaptive, progressive, QualityPreset.builtIn());
    }

    public static Selection pick(List<StreamCandidate> adaptive, List<StreamCandidate> progressive, int maxHeight, int maxFps) {
        return pick(adaptive, progressive, new QualityPreset("", "", QualityPreset.Codec.H264, maxHeight, maxFps));
    }

    public static Selection pick(List<StreamCandidate> adaptive, List<StreamCandidate> progressive, QualityPreset preset) {
        StreamCandidate video = bestVideo(adaptive, preset.codec, preset.maxHeight, preset.maxFps);
        if (video == null && preset.codec != QualityPreset.Codec.H264) {
            // Not in this video: H.264, which every receiver plays
            video = bestVideo(adaptive, QualityPreset.Codec.H264, Math.min(preset.maxHeight, DEFAULT_MAX_HEIGHT), preset.maxFps);
        }
        StreamCandidate audio = bestAudio(adaptive);

        StreamCandidate single = null;
        if (progressive != null) {
            for (StreamCandidate c : progressive) {
                if (c == null || c.url == null || !c.isMp4Container() || !c.isVideo()) {
                    continue;
                }
                if (c.height > Math.min(preset.maxHeight, DEFAULT_MAX_HEIGHT)) {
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

    /** Only the single file, as YouTube gives it (360p): nothing is joined */
    public static Selection pickSingle(List<StreamCandidate> progressive) {
        return pick(null, progressive, QualityPreset.builtIn());
    }

    private static StreamCandidate bestVideo(List<StreamCandidate> adaptive, QualityPreset.Codec codec, int maxHeight, int maxFps) {
        StreamCandidate best = null;
        if (adaptive == null) {
            return null;
        }
        for (StreamCandidate c : adaptive) {
            if (!usable(c) || !c.isVideo() || c.videoCodec() != codec) {
                continue;
            }
            if (c.height <= 0 || c.height > maxHeight || !withinFrameRate(c, maxHeight, maxFps)) {
                continue;
            }
            if (best == null || betterVideo(c, best)) {
                best = c;
            }
        }
        return best;
    }

    /**
     * Within the fps limit, or a smaller picture at a higher rate that needs no more pixels per second: a Chromecast v2
     * does 1080p30 and also 720p60. Matters for 60 fps videos, whose 720p and 1080p exist only at 60 fps on YouTube
     * (with a plain fps limit they would drop to 480p30).
     */
    private static boolean withinFrameRate(StreamCandidate c, int maxHeight, int maxFps) {
        if (c.fps <= 0 || c.fps <= maxFps) {
            return true;
        }
        return (long) c.height * c.height * c.fps <= (long) maxHeight * maxHeight * maxFps;
    }

    private static StreamCandidate bestAudio(List<StreamCandidate> adaptive) {
        StreamCandidate best = null;
        if (adaptive == null) {
            return null;
        }
        for (StreamCandidate c : adaptive) {
            if (usable(c) && c.isAudio() && c.isAac() && c.isMp4Container()) {
                if (best == null || audioScore(c) > audioScore(best)) {
                    best = c;
                }
            }
        }
        return best;
    }

    private static boolean usable(StreamCandidate c) {
        return c != null && c.url != null && (c.isMp4Container() || c.isWebm()) && !c.isOtf && c.hasIndex();
    }

    private static boolean betterVideo(StreamCandidate a, StreamCandidate b) {
        if (a.height != b.height) {
            return a.height > b.height;
        }
        if (a.fps != b.fps) {
            return a.fps > b.fps;
        }
        // HDR (VP9 profile 2) only when nothing else: most receivers show it with wrong colours
        boolean aHdr = a.mimeType != null && a.mimeType.contains("vp09.02");
        boolean bHdr = b.mimeType != null && b.mimeType.contains("vp09.02");
        if (aHdr != bHdr) {
            return !aHdr;
        }
        return a.bitrate > b.bitrate;
    }

    static boolean isOriginalAudio(StreamCandidate c) {
        String x = c.xtags != null ? c.xtags : "";
        String lang = c.language != null ? c.language : "";
        return x.contains("acont=original") || lang.contains("(original)")
                || (c.audioTrackId != null && c.audioTrackId.endsWith(".4"));
    }

    private static boolean isOtherAudio(StreamCandidate c) {
        String x = c.xtags != null ? c.xtags : "";
        String lang = c.language != null ? c.language : "";
        return x.contains("acont=dubbed") || x.contains("acont=descriptive") || x.contains("acont=secondary")
                || lang.contains("(dubbed") || lang.contains("(descriptive)") || lang.contains("(secondary)");
    }

    private static int audioScore(StreamCandidate c) {
        int score = 0;
        if (!c.isDrc) {
            score += 1000;
        }
        if (!c.isVb) {
            score += 1000;
        }
        // Original language, not a dubbed (often auto-dubbed) track. Some clients send no xtags: then the label SmartTube
        // makes ("pt-BR (original)", "en (dubbed-auto)") or the track id ("pt-BR.4": 4 = original) tells
        if (isOriginalAudio(c)) {
            score += 500;
        } else if (!isOtherAudio(c)) {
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

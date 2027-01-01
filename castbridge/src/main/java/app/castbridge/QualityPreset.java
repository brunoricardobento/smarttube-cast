package app.castbridge;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * A cast quality favourite: the highest resolution and frame rate in one codec, under a name the user chooses (e.g. the
 * TV it is meant for). The built-in one is what a Chromecast v2 plays: H.264 up to 1080p at 30 fps.
 */
public final class QualityPreset {
    public enum Codec {
        /** avc1 in MP4: every Chromecast; YouTube has it up to 1080p */
        H264("H.264"),
        /** vp9 in WebM: most 4K Android/Google TVs; sent as DASH */
        VP9("VP9"),
        /** av01 in MP4: recent TVs only */
        AV1("AV1");

        public final String label;

        Codec(String label) {
            this.label = label;
        }
    }

    public static final String BUILT_IN_ID = "chromecast_v2";
    private static final String SINGLE_FILE_ID = "single_360p";

    public final String id;
    public final String name;
    public final Codec codec;
    public final int maxHeight;
    public final int maxFps;

    public QualityPreset(String id, String name, Codec codec, int maxHeight, int maxFps) {
        this.id = id;
        this.name = name;
        this.codec = codec;
        this.maxHeight = maxHeight;
        this.maxFps = maxFps;
    }

    public static QualityPreset builtIn() {
        return new QualityPreset(BUILT_IN_ID, "Chromecast v2", Codec.H264, 1080, 30);
    }

    /**
     * The only choices offered: what was seen working on real TVs (H.264; the clients with plain addresses stop at
     * 1080p, AV1/VP9 never played), lowest first, then YouTube's own 360p file. The Chromecast v2 one is the default.
     */
    public static java.util.List<QualityPreset> choices() {
        return java.util.Arrays.asList(
                new QualityPreset("h264_720p30", "720p30 H.264", Codec.H264, 720, 30),
                new QualityPreset("h264_720p60", "720p60 H.264", Codec.H264, 720, 60),
                builtIn(),
                new QualityPreset("h264_1080p60", "1080p60 H.264", Codec.H264, 1080, 60),
                new QualityPreset(SINGLE_FILE_ID, "360p H.264", Codec.H264, 360, 30));
    }

    public boolean isBuiltIn() {
        return BUILT_IN_ID.equals(id);
    }

    /** YouTube's own file with image and sound (360p), as it is: the least data, for a slow Wi-Fi or a weak receiver */
    public boolean isSingleFile() {
        return SINGLE_FILE_ID.equals(id);
    }

    /** "2160p60 VP9" */
    public String qualityLabel() {
        return maxHeight + "p" + maxFps + " " + codec.label;
    }

    /** YouTube's heights with 60 fps streams */
    private static final int[] HIGH_FPS_HEIGHTS = {4320, 2160, 1440, 1080, 720};

    /**
     * The whole rule, as StreamPicker applies it: at 30 fps the same effort also allows a lower height at 60 fps,
     * e.g. "1080p30 or 720p60 H.264" (or = the word in the user's language). 60 fps favourites: as qualityLabel().
     */
    public String ruleLabel(String or) {
        if (isSingleFile()) {
            return name;
        }
        if (maxFps < 60) {
            long budget = (long) maxHeight * maxHeight * maxFps;
            for (int h : HIGH_FPS_HEIGHTS) {
                if (h < maxHeight && (long) h * h * 60 <= budget) {
                    return maxHeight + "p" + maxFps + " " + or + " " + h + "p60 " + codec.label;
                }
            }
        }
        return qualityLabel();
    }

    public QualityPreset renamed(String newName) {
        return new QualityPreset(id, newName, codec, maxHeight, maxFps);
    }

    JSONObject toJson() throws JSONException {
        return new JSONObject().put("id", id).put("name", name).put("codec", codec.name())
                .put("maxHeight", maxHeight).put("maxFps", maxFps);
    }

    static QualityPreset fromJson(JSONObject o) {
        Codec codec;
        try {
            codec = Codec.valueOf(o.optString("codec", Codec.H264.name()));
        } catch (IllegalArgumentException e) {
            codec = Codec.H264;
        }
        return new QualityPreset(o.optString("id"), o.optString("name"), codec, o.optInt("maxHeight", 1080), o.optInt("maxFps", 30));
    }

    @Override
    public String toString() {
        return name + " (" + qualityLabel() + ")";
    }
}

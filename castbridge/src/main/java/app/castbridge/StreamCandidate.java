package app.castbridge;

/**
 * One stream (format) a video offers, in plain fields: the app maps its own format objects to this.
 */
public final class StreamCandidate {
    public String url;
    /** E.g. {@code video/mp4; codecs="avc1.640028"} */
    public String mimeType;
    public String itag;
    public int width;
    public int height;
    public int fps;
    public long bitrate;
    /** Size of the whole file in bytes, -1 when unknown */
    public long contentLength = -1;
    /** Byte range of ftyp+moov, inclusive; -1 when unknown */
    public long initStart = -1, initEnd = -1;
    /** Byte range of the sidx box, inclusive; -1 when unknown */
    public long indexStart = -1, indexEnd = -1;
    /** Segments served from a template (live or "OTF"): no sidx, not supported */
    public boolean isOtf;
    /** Dynamic range compressed audio copy */
    public boolean isDrc;
    /** Voice boost audio copy */
    public boolean isVb;
    /** YouTube's xtags, e.g. contains "acont=original" or "acont=dubbed" */
    public String xtags;
    public String audioTrackId;
    public String language;
    public long approxDurationMs;
    public int audioSampleRate;

    public boolean isVideo() {
        return mimeType != null && mimeType.startsWith("video/");
    }

    public boolean isAudio() {
        return mimeType != null && mimeType.startsWith("audio/");
    }

    public boolean isMp4Container() {
        return mimeType != null && (mimeType.startsWith("video/mp4") || mimeType.startsWith("audio/mp4"));
    }

    public boolean isWebm() {
        return mimeType != null && (mimeType.startsWith("video/webm") || mimeType.startsWith("audio/webm"));
    }

    public boolean isH264() {
        return mimeType != null && mimeType.contains("avc1");
    }

    public boolean isVp9() {
        return mimeType != null && (mimeType.contains("vp9") || mimeType.contains("vp09"));
    }

    public boolean isAv1() {
        return mimeType != null && mimeType.contains("av01");
    }

    /** The codec family of a video stream, or null */
    public QualityPreset.Codec videoCodec() {
        if (isH264() && isMp4Container()) {
            return QualityPreset.Codec.H264;
        }
        if (isVp9() && isWebm()) {
            return QualityPreset.Codec.VP9;
        }
        if (isAv1() && isMp4Container()) {
            return QualityPreset.Codec.AV1;
        }
        return null;
    }

    public boolean isAac() {
        return mimeType != null && mimeType.contains("mp4a");
    }

    public boolean hasIndex() {
        return initEnd > 0 && indexEnd > indexStart && indexStart > initEnd - 1;
    }

    /** The codecs part of the MIME type, e.g. {@code avc1.640028}; null when absent */
    public String codecs() {
        if (mimeType == null) {
            return null;
        }
        int i = mimeType.indexOf("codecs=");
        if (i < 0) {
            return null;
        }
        String c = mimeType.substring(i + 7).trim();
        if (c.startsWith("\"")) {
            c = c.substring(1);
        }
        int end = c.indexOf('"');
        return end >= 0 ? c.substring(0, end) : c;
    }

    /** Parses a range such as {@code "0-740"} into {start, end}; null when malformed */
    public static long[] parseRange(String range) {
        if (range == null) {
            return null;
        }
        int dash = range.indexOf('-');
        if (dash <= 0) {
            return null;
        }
        try {
            return new long[]{Long.parseLong(range.substring(0, dash).trim()), Long.parseLong(range.substring(dash + 1).trim())};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static long parseLong(String value, long fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    @Override
    public String toString() {
        return "itag " + itag + " " + mimeType + " " + width + "x" + height + "@" + fps + " " + bitrate + "bps";
    }
}

package app.castbridge;

import java.util.Locale;

import app.castbridge.mp4.TrackIndex;

/**
 * A static DASH manifest for the two cached tracks as they are (no remux): the fallback mode, for receivers that seek
 * badly in a single fragmented MP4. The Cast Default Media Receiver plays it with its own DASH player.
 */
final class DashManifest {
    private DashManifest() {
    }

    /** Where the init segment and the index (sidx / WebM Cues) are in a track file */
    static final class Ranges {
        final long initEnd, indexStart, indexEnd;

        Ranges(long initEnd, long indexStart, long indexEnd) {
            this.initEnd = initEnd;
            this.indexStart = indexStart;
            this.indexEnd = indexEnd;
        }

        /** MP4 we parsed: init = ftyp+moov, then the sidx up to the first fragment */
        static Ranges of(TrackIndex index) {
            return new Ranges(index.init.length - 1, index.init.length, index.header.length - 1);
        }

        /** As YouTube gives them (WebM: init = EBML+Segment info+Tracks, index = Cues) */
        static Ranges of(StreamCandidate c) {
            return new Ranges(c.initEnd, c.indexStart, c.indexEnd);
        }
    }

    static String build(StreamCandidate video, TrackIndex videoIndex, String videoUrl,
                        StreamCandidate audio, TrackIndex audioIndex, String audioUrl, long durationMs) {
        return build(video, Ranges.of(videoIndex), videoUrl, audio, Ranges.of(audioIndex), audioUrl, durationMs);
    }

    static String build(StreamCandidate video, Ranges videoRanges, String videoUrl,
                        StreamCandidate audio, Ranges audioRanges, String audioUrl, long durationMs) {
        String videoMime = video.isWebm() ? "video/webm" : "video/mp4";
        StringBuilder sb = new StringBuilder(2048);
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\" type=\"static\" profiles=\"urn:mpeg:dash:profile:isoff-on-demand:2011\"")
                .append(" minBufferTime=\"PT4S\" mediaPresentationDuration=\"").append(duration(durationMs)).append("\">\n");
        sb.append(" <Period>\n");

        sb.append("  <AdaptationSet contentType=\"video\" mimeType=\"").append(videoMime)
                .append("\" segmentAlignment=\"true\" startWithSAP=\"1\">\n");
        sb.append("   <Representation id=\"v\" bandwidth=\"").append(Math.max(video.bitrate, 1)).append('"')
                .append(" codecs=\"").append(orDefault(video.codecs(), "avc1.640028")).append('"')
                .append(" width=\"").append(video.width).append("\" height=\"").append(video.height).append('"');
        if (video.fps > 0) {
            sb.append(" frameRate=\"").append(video.fps).append('"');
        }
        sb.append(">\n");
        segmentBase(sb, videoRanges, videoUrl);
        sb.append("   </Representation>\n  </AdaptationSet>\n");

        sb.append("  <AdaptationSet contentType=\"audio\" mimeType=\"audio/mp4\" segmentAlignment=\"true\" startWithSAP=\"1\"");
        if (audio.language != null && !audio.language.isEmpty()) {
            sb.append(" lang=\"").append(escape(audio.language)).append('"');
        }
        sb.append(">\n");
        sb.append("   <Representation id=\"a\" bandwidth=\"").append(Math.max(audio.bitrate, 1)).append('"')
                .append(" codecs=\"").append(orDefault(audio.codecs(), "mp4a.40.2")).append('"');
        if (audio.audioSampleRate > 0) {
            sb.append(" audioSamplingRate=\"").append(audio.audioSampleRate).append('"');
        }
        sb.append(">\n");
        sb.append("    <AudioChannelConfiguration schemeIdUri=\"urn:mpeg:dash:23003:3:audio_channel_configuration:2011\" value=\"2\"/>\n");
        segmentBase(sb, audioRanges, audioUrl);
        sb.append("   </Representation>\n  </AdaptationSet>\n");

        sb.append(" </Period>\n</MPD>\n");
        return sb.toString();
    }

    private static void segmentBase(StringBuilder sb, Ranges ranges, String url) {
        long initEnd = ranges.initEnd;
        long indexStart = ranges.indexStart;
        long indexEnd = ranges.indexEnd;
        sb.append("    <BaseURL>").append(escape(url)).append("</BaseURL>\n");
        sb.append("    <SegmentBase indexRange=\"").append(indexStart).append('-').append(indexEnd).append("\">\n");
        sb.append("     <Initialization range=\"0-").append(initEnd).append("\"/>\n");
        sb.append("    </SegmentBase>\n");
    }

    private static String duration(long ms) {
        return String.format(Locale.US, "PT%.3fS", ms / 1000.0);
    }

    private static String orDefault(String value, String fallback) {
        return value != null && !value.isEmpty() ? escape(value) : fallback;
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}

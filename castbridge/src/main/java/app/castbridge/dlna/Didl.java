package app.castbridge.dlna;

/**
 * The DIDL-Lite description sent with SetAVTransportURI: title, the video address and, for Samsung TVs, the subtitle
 * address in their own tags (a Samsung reads subtitles only when the video is opened).
 */
public final class Didl {
    /** Byte seeking, streaming, no conversion: the same flags the server sends */
    public static final String DLNA_FEATURES = "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000";

    private Didl() {
    }

    public static String build(String title, String videoUrl, String mime, long durationMs, long sizeBytes, String srtUrl) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append("<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\"")
                .append(" xmlns:dc=\"http://purl.org/dc/elements/1.1/\"")
                .append(" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\"")
                .append(" xmlns:sec=\"http://www.sec.co.kr/\">")
                .append("<item id=\"0\" parentID=\"-1\" restricted=\"1\">")
                .append("<dc:title>").append(DlnaXml.escape(title != null && !title.isEmpty() ? title : "Video")).append("</dc:title>")
                .append("<upnp:class>object.item.videoItem</upnp:class>")
                .append("<res protocolInfo=\"http-get:*:").append(DlnaXml.escape(mime)).append(':').append(DLNA_FEATURES).append('"');
        if (durationMs > 0) {
            sb.append(" duration=\"").append(Soap.formatDuration(durationMs)).append('"');
        }
        if (sizeBytes > 0) {
            sb.append(" size=\"").append(sizeBytes).append('"');
        }
        sb.append('>').append(DlnaXml.escape(videoUrl)).append("</res>");
        if (srtUrl != null) {
            String u = DlnaXml.escape(srtUrl);
            sb.append("<res protocolInfo=\"http-get:*:text/srt:*\">").append(u).append("</res>")
                    .append("<sec:CaptionInfoEx sec:type=\"srt\">").append(u).append("</sec:CaptionInfoEx>")
                    .append("<sec:CaptionInfo sec:type=\"srt\">").append(u).append("</sec:CaptionInfo>");
        }
        sb.append("</item></DIDL-Lite>");
        return sb.toString();
    }
}

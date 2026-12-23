package app.castbridge.dlna;

import java.io.IOException;

/** UPnP actions over SOAP: AVTransport, RenderingControl, ConnectionManager */
public final class Soap {
    public static final String AVT = "urn:schemas-upnp-org:service:AVTransport:1";
    public static final String RC = "urn:schemas-upnp-org:service:RenderingControl:1";
    public static final String CM = "urn:schemas-upnp-org:service:ConnectionManager:1";

    /** A TV that answered with a UPnP error, e.g. 705 (transport locked: often "waiting for the user's OK") */
    public static final class UpnpException extends IOException {
        public final int code;

        public UpnpException(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    private Soap() {
    }

    /** args: name, value, name, value... (values are escaped) */
    public static String envelope(String serviceType, String action, String... args) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
                .append("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" ")
                .append("s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>")
                .append("<u:").append(action).append(" xmlns:u=\"").append(serviceType).append("\">");
        for (int i = 0; i + 1 < args.length; i += 2) {
            sb.append('<').append(args[i]).append('>').append(DlnaXml.escape(args[i + 1]))
                    .append("</").append(args[i]).append('>');
        }
        sb.append("</u:").append(action).append("></s:Body></s:Envelope>");
        return sb.toString();
    }

    /**
     * Calls action and returns the answer's XML.
     *
     * @throws UpnpException when the TV answered with a UPnP error
     * @throws IOException   when it did not answer in time, or not with SOAP
     */
    public static String call(DlnaHttp http, String controlUrl, String serviceType, String action, String... args)
            throws IOException {
        if (controlUrl == null) {
            throw new IOException(action + ": the TV has no " + serviceType.replaceAll(".*:service:", ""));
        }
        DlnaHttp.Response r = http.post(controlUrl, serviceType + "#" + action, envelope(serviceType, action, args));
        if (r.code >= 200 && r.code < 300) {
            return r.body;
        }
        int code = DlnaXml.faultCode(r.body);
        if (code > 0) {
            String description = DlnaXml.soapValue(r.body, "errorDescription");
            throw new UpnpException(code, action + ": UPnP error " + code + (description != null && !description.isEmpty()
                    ? " (" + description + ")" : ""));
        }
        throw new IOException(action + ": HTTP " + r.code);
    }

    /** "0:01:02", "00:01:02.500", "1:02" -> ms; -1 when unknown ("NOT_IMPLEMENTED", empty) */
    public static long parseTime(String s) {
        if (s == null) {
            return -1;
        }
        s = s.trim();
        if (s.isEmpty() || !Character.isDigit(s.charAt(0))) {
            return -1;
        }
        try {
            String[] parts = s.split(":");
            double total = 0;
            for (String part : parts) {
                total = total * 60 + Double.parseDouble(part);
            }
            return (long) Math.round(total * 1000);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** ms -> "H:MM:SS" (what Seek REL_TIME takes) */
    public static String formatTime(long ms) {
        long s = Math.max(0, ms) / 1000;
        return String.format(java.util.Locale.ROOT, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
    }

    /** ms -> "H:MM:SS.mmm" (DIDL duration) */
    public static String formatDuration(long ms) {
        return formatTime(ms) + String.format(java.util.Locale.ROOT, ".%03d", Math.max(0, ms) % 1000);
    }

    /**
     * The MIME type the TV takes for our MP4, from its GetProtocolInfo Sink list: video/mp4 when listed (or when the
     * list is empty / unknown), else another MP4 name it lists.
     */
    public static String mp4MimeFor(String sink) {
        if (sink == null || sink.trim().isEmpty()) {
            return "video/mp4";
        }
        String fallback = null;
        for (String entry : sink.split(",")) {
            String[] f = entry.trim().split(":", 4);
            if (f.length < 3 || !"http-get".equalsIgnoreCase(f[0].trim())) {
                continue;
            }
            String mime = f[2].trim().toLowerCase(java.util.Locale.ROOT);
            if ("video/mp4".equals(mime)) {
                return mime;
            }
            if (fallback == null && (mime.equals("video/x-mp4") || mime.equals("video/mpeg4") || mime.equals("video/x-m4v"))) {
                fallback = mime;
            }
        }
        return fallback != null ? fallback : "video/mp4";
    }
}

package app.castbridge.dlna;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A DLNA TV in memory: answers like a Samsung, can ask for the user's OK first, or stop answering */
final class FakeTv implements DlnaHttp {
    final List<String> actions = new ArrayList<>();
    final List<Integer> volumes = new ArrayList<>();
    String state = "NO_MEDIA_PRESENT";
    long positionMs;
    long durationMs = 600_000;
    /** Play answers 705 until allowed */
    boolean needsPermission;
    boolean allowed;
    /** Every call times out */
    boolean dead;
    String lastUri;
    String lastMetadata;
    String sink = "http-get:*:video/mp4:*,http-get:*:video/x-mkv:*";
    Runnable onSetUri;
    /** SetAVTransportURI is refused unless stopped */
    boolean onlyWhenStopped;
    /** Opened over another video, it accepts everything but never plays */
    boolean stuckWhenDirect;
    private boolean stuck;

    @Override
    public Response get(String url) throws IOException {
        if (dead) {
            throw new SocketTimeoutException("timeout");
        }
        return new Response(404, "");
    }

    @Override
    public Response post(String url, String soapAction, String body) throws IOException {
        if (dead) {
            throw new SocketTimeoutException("timeout");
        }
        String action = soapAction.substring(soapAction.indexOf('#') + 1);
        actions.add(action);
        switch (action) {
            case "Stop":
                state = "STOPPED";
                return ok(action, "");
            case "SetAVTransportURI":
                boolean direct = "PLAYING".equals(state) || "PAUSED_PLAYBACK".equals(state);
                if (direct && onlyWhenStopped) {
                    return fault(701, "Transition not available");
                }
                stuck = direct && stuckWhenDirect;
                lastUri = arg(body, "CurrentURI");
                lastMetadata = arg(body, "CurrentURIMetaData");
                state = "STOPPED";
                positionMs = 0;
                if (onSetUri != null) {
                    onSetUri.run();
                }
                return ok(action, "");
            case "Play":
                if (needsPermission && !allowed) {
                    return fault(705, "Transport is locked");
                }
                if (!stuck) {
                    state = "PLAYING";
                }
                return ok(action, "");
            case "Pause":
                state = "PAUSED_PLAYBACK";
                return ok(action, "");
            case "Seek":
                positionMs = Soap.parseTime(arg(body, "Target"));
                return ok(action, "");
            case "GetTransportInfo":
                return ok(action, "<CurrentTransportState>" + state + "</CurrentTransportState>");
            case "GetPositionInfo":
                return ok(action, "<RelTime>" + Soap.formatTime(positionMs) + "</RelTime><TrackDuration>"
                        + Soap.formatTime(durationMs) + "</TrackDuration>");
            case "GetProtocolInfo":
                return ok(action, "<Source></Source><Sink>" + sink + "</Sink>");
            case "SetVolume":
                volumes.add(Integer.parseInt(arg(body, "DesiredVolume")));
                return ok(action, "");
            case "GetVolume":
                return ok(action, "<CurrentVolume>12</CurrentVolume>");
            case "GetMute":
                return ok(action, "<CurrentMute>0</CurrentMute>");
            default:
                return ok(action, "");
        }
    }

    int count(String action) {
        int n = 0;
        for (String a : actions) {
            if (a.equals(action)) {
                n++;
            }
        }
        return n;
    }

    String last() {
        return actions.isEmpty() ? null : actions.get(actions.size() - 1);
    }

    private static String arg(String body, String name) {
        Matcher m = Pattern.compile("<" + name + ">(.*?)</" + name + ">", Pattern.DOTALL).matcher(body);
        return m.find() ? m.group(1) : null;
    }

    private static Response ok(String action, String inner) {
        return new Response(200, "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\">"
                + "<s:Body><u:" + action + "Response xmlns:u=\"x\">" + inner + "</u:" + action + "Response></s:Body></s:Envelope>");
    }

    private static Response fault(int code, String description) {
        return new Response(500, "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\">"
                + "<s:Body><s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail>"
                + "<UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\"><errorCode>" + code + "</errorCode>"
                + "<errorDescription>" + description + "</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>");
    }
}

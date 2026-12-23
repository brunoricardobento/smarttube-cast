package app.castbridge.dlna;

import java.io.IOException;

/**
 * Notes in a {@link DlnaLog} what is asked of a TV and what it answers. The state, asked every second, is noted only
 * when it changes. The calls themselves go through unchanged.
 */
public final class LoggedHttp implements DlnaHttp {
    private static final int MAX_TYPES = 20;

    private final DlnaHttp mHttp;
    private final DlnaLog mLog;
    private volatile String mLastState = "";

    public LoggedHttp(DlnaHttp http, DlnaLog log) {
        mHttp = http;
        mLog = log;
    }

    @Override
    public Response get(String url) throws IOException {
        return mHttp.get(url);
    }

    @Override
    public Response post(String url, String soapAction, String body) throws IOException {
        String action = soapAction.substring(soapAction.indexOf('#') + 1);
        boolean polled = "GetTransportInfo".equals(action) || "GetPositionInfo".equals(action);
        long start = System.nanoTime();
        Response r;
        try {
            r = mHttp.post(url, soapAction, body);
        } catch (IOException e) {
            String text = "no answer (" + e.getMessage() + ")";
            if (polled) {
                state(text);
            } else {
                mLog.add(action + ": " + text);
            }
            throw e;
        }
        boolean ok = r.code >= 200 && r.code < 300;
        if ("GetTransportInfo".equals(action) && ok) {
            state(DlnaXml.soapValue(r.body, "CurrentTransportState") + " / "
                    + DlnaXml.soapValue(r.body, "CurrentTransportStatus"));
        } else if ("GetProtocolInfo".equals(action) && ok) {
            mLog.takes(videoTypes(DlnaXml.soapValue(r.body, "Sink")));
        } else if (!polled) {
            long ms = (System.nanoTime() - start) / 1_000_000;
            mLog.add(action + ": " + (ok ? "OK" : "error " + r.code + " UPnP " + DlnaXml.faultCode(r.body) + " "
                    + DlnaXml.soapValue(r.body, "errorDescription")) + " (" + ms + " ms)");
        }
        return r;
    }

    private void state(String state) {
        if (!state.equals(mLastState)) {
            mLastState = state;
            mLog.add("State: " + state);
        }
    }

    /** "video/mp4:*, video/x-mkv:DLNA.ORG_PN=..." from a Sink list: the MP4, TS and MKV ones, each once */
    static String videoTypes(String sink) {
        if (sink == null) {
            return "?";
        }
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        for (String entry : sink.split(",")) {
            String[] f = entry.trim().split(":", 4);
            if (f.length < 3 || !f[2].startsWith("video/")) {
                continue;
            }
            String profile = "";
            if (f.length == 4) {
                int pn = f[3].indexOf("DLNA.ORG_PN=");
                profile = pn >= 0 ? " " + f[3].substring(pn + 12).split(";")[0] : "";
            }
            if (f[2].contains("mp4") || profile.contains("MP4") || profile.contains("AVC_TS") || !profile.contains("_")) {
                out.add(f[2] + profile);
            }
            if (out.size() >= MAX_TYPES) {
                break;
            }
        }
        String text = out.toString();
        return text.substring(1, text.length() - 1);
    }
}

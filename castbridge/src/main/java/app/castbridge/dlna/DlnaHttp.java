package app.castbridge.dlna;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;

/** HTTP to a TV: small documents only, short time limits, no redirects. An interface so tests use a fake TV. */
public interface DlnaHttp {
    /** Time to connect to a TV */
    int CONNECT_TIMEOUT_MS = 3_000;
    /** Time for its answer */
    int READ_TIMEOUT_MS = 5_000;
    int MAX_BYTES = 256 * 1024;

    final class Response {
        public final int code;
        public final String body;

        public Response(int code, String body) {
            this.code = code;
            this.body = body;
        }
    }

    Response get(String url) throws IOException;

    Response post(String url, String soapAction, String body) throws IOException;

    /** The real one */
    final class Url implements DlnaHttp {
        private static final Charset UTF8 = Charset.forName("UTF-8");

        @Override
        public Response get(String url) throws IOException {
            return send(url, null, null);
        }

        @Override
        public Response post(String url, String soapAction, String body) throws IOException {
            return send(url, soapAction, body);
        }

        private static Response send(String url, String soapAction, String body) throws IOException {
            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            try {
                conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(READ_TIMEOUT_MS);
                conn.setInstanceFollowRedirects(false);
                conn.setUseCaches(false);
                conn.setRequestProperty("User-Agent", "Android UPnP/1.1 SmartTubeCast/1.0");
                conn.setRequestProperty("Connection", "close");
                if (body != null) {
                    byte[] data = body.getBytes(UTF8);
                    conn.setRequestMethod("POST");
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
                    conn.setRequestProperty("SOAPACTION", "\"" + soapAction + "\"");
                    conn.setFixedLengthStreamingMode(data.length);
                    try (OutputStream out = conn.getOutputStream()) {
                        out.write(data);
                    }
                }
                int code = conn.getResponseCode();
                InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
                return new Response(code, in != null ? readAll(in) : "");
            } finally {
                conn.disconnect();
            }
        }

        private static String readAll(InputStream in) throws IOException {
            try (InputStream input = in) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8 * 1024];
                int n;
                while ((n = input.read(buf)) > 0) {
                    if (out.size() + n > MAX_BYTES) {
                        throw new IOException("answer too big");
                    }
                    out.write(buf, 0, n);
                }
                return new String(out.toByteArray(), UTF8);
            }
        }
    }
}

package app.castbridge.net;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;

/**
 * Default fetcher on HttpURLConnection, for when the app does not pass its own.
 */
public final class HttpUrlFetcher implements Fetcher {
    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 30_000;

    @Override
    public Response open(String url, long start, long end, Map<String, String> headers) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setInstanceFollowRedirects(true);
        // Compressed bodies would break byte offsets
        conn.setRequestProperty("Accept-Encoding", "identity");
        if (headers != null) {
            for (Map.Entry<String, String> h : headers.entrySet()) {
                conn.setRequestProperty(h.getKey(), h.getValue());
            }
        }
        conn.setRequestProperty("Range", "bytes=" + start + "-" + (end >= 0 ? end : ""));

        int code = conn.getResponseCode();
        if (code != 200 && code != 206) {
            conn.disconnect();
            throw new IOException("HTTP " + code + " for range " + start + "-" + end);
        }

        InputStream body = conn.getInputStream();
        long total = Fetcher.totalFromContentRange(conn.getHeaderField("Content-Range"));

        if (code == 200) {
            // Server ignored the range: skip to start ourselves
            if (total < 0) {
                total = conn.getContentLength();
            }
            long skipped = 0;
            while (skipped < start) {
                long n = body.skip(start - skipped);
                if (n <= 0) {
                    if (body.read() < 0) {
                        conn.disconnect();
                        throw new IOException("EOF while skipping to " + start);
                    }
                    n = 1;
                }
                skipped += n;
            }
        }

        return new Response(body, total, conn::disconnect);
    }
}

package app.castbridge.net;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;

/**
 * Downloads a byte range. The app can pass its own (SmartTube's OkHttp client, with its proxy and DNS settings).
 */
public interface Fetcher {
    final class Response {
        public final InputStream body;
        /** Total size of the resource from Content-Range, -1 when unknown */
        public final long totalLength;
        private final Runnable mOnClose;

        public Response(InputStream body, long totalLength, Runnable onClose) {
            this.body = body;
            this.totalLength = totalLength;
            mOnClose = onClose;
        }

        public void close() {
            try {
                body.close();
            } catch (IOException ignored) {
            }
            if (mOnClose != null) {
                mOnClose.run();
            }
        }
    }

    /**
     * Opens bytes {@code start..end} (inclusive) of url. end -1 means to the end.
     * Must fail with an IOException on any status other than 200/206.
     */
    Response open(String url, long start, long end, Map<String, String> headers) throws IOException;

    /** Parses "bytes 0-99/12345" into 12345; -1 when absent */
    static long totalFromContentRange(String contentRange) {
        if (contentRange == null) {
            return -1;
        }
        int slash = contentRange.lastIndexOf('/');
        if (slash < 0 || slash == contentRange.length() - 1) {
            return -1;
        }
        String total = contentRange.substring(slash + 1).trim();
        if ("*".equals(total)) {
            return -1;
        }
        try {
            return Long.parseLong(total);
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}

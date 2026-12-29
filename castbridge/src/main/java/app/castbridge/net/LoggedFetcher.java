package app.castbridge.net;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import app.castbridge.server.HttpLog;

/**
 * Notes how long YouTube took to answer and to send each of the first downloads of a video, to see where a slow start
 * goes. No addresses: only the itag and the bytes asked for.
 */
public final class LoggedFetcher implements Fetcher {
    /** The start of the video is what matters; a whole video has hundreds */
    static final int MAX = 14;

    /** Where a new line goes */
    public interface Log {
        HttpLog.Line begin(String text);
    }

    private final Fetcher mFetcher;
    private final Log mLog;
    private final AtomicInteger mCount = new AtomicInteger();

    public LoggedFetcher(Fetcher fetcher, Log log) {
        mFetcher = fetcher;
        mLog = log;
    }

    @Override
    public Response open(String url, long start, long end, Map<String, String> headers) throws IOException {
        if (mCount.incrementAndGet() > MAX) {
            return mFetcher.open(url, start, end, headers);
        }
        final HttpLog.Line line = mLog.begin("YouTube > itag " + itag(url) + ", bytes " + start + "-" + end);
        final long startNs = System.nanoTime();
        line.result("waiting for an answer");
        final Response response;
        try {
            response = mFetcher.open(url, start, end, headers);
        } catch (IOException e) {
            line.result("failed after " + seconds(startNs) + ": " + e.getClass().getSimpleName()
                    + (e.getMessage() != null && e.getMessage().startsWith("HTTP ") ? " " + e.getMessage() : ""));
            throw e;
        }
        final String answered = "answered in " + seconds(startNs);
        line.result(answered);
        Counter body = new Counter(response.body);
        return new Response(body, response.totalLength, () -> {
            line.result(answered + ", " + body.count / 1024 + " KB in " + seconds(startNs));
            response.close();
        });
    }

    private static String seconds(long startNs) {
        return String.format(Locale.ROOT, "%.1f s", (System.nanoTime() - startNs) / 1e9);
    }

    static String itag(String url) {
        int at = Math.max(url.indexOf("?itag="), url.indexOf("&itag="));
        if (at < 0) {
            return "?";
        }
        int from = at + 6;
        int to = from;
        while (to < url.length() && Character.isDigit(url.charAt(to))) {
            to++;
        }
        return url.substring(from, to);
    }

    private static final class Counter extends FilterInputStream {
        volatile long count;

        Counter(InputStream in) {
            super(in);
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) {
                count++;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n > 0) {
                count += n;
            }
            return n;
        }
    }
}

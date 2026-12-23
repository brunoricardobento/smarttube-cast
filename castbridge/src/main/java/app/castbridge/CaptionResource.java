package app.castbridge;

import android.util.Log;

import app.castbridge.net.Fetcher;
import app.castbridge.server.MediaResource;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.Map;

/**
 * A subtitle track, downloaded from YouTube when the TV first asks for it, cleaned for the Chromecast (WebVTT) or
 * turned into SubRip for a DLNA TV.
 */
final class CaptionResource implements MediaResource {
    private static final String TAG = "CaptionResource";
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private final Caption mCaption;
    private final Fetcher mFetcher;
    private final Map<String, String> mHeaders;
    private final boolean mSrt;
    private byte[] mBytes;

    CaptionResource(Caption caption, Fetcher fetcher, Map<String, String> headers) {
        this(caption, fetcher, headers, false);
    }

    CaptionResource(Caption caption, Fetcher fetcher, Map<String, String> headers, boolean srt) {
        mCaption = caption;
        mFetcher = fetcher;
        mHeaders = headers;
        mSrt = srt;
    }

    private synchronized byte[] bytes() {
        if (mBytes == null) {
            String text = null;
            Fetcher.Response response = null;
            try {
                response = mFetcher.open(mCaption.url, 0, -1, mHeaders);
                InputStream in = response.body;
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16 * 1024];
                int n;
                while ((n = in.read(buf)) > 0 && out.size() < 8 * 1024 * 1024) {
                    out.write(buf, 0, n);
                }
                text = new String(out.toByteArray(), UTF8);
            } catch (Exception e) {
                Log.w(TAG, "Subtitles " + mCaption.language + ": " + e);
            } finally {
                if (response != null) {
                    response.close();
                }
            }
            String vtt = VttCleaner.clean(text, mCaption.auto);
            mBytes = (mSrt ? SrtWriter.fromVtt(vtt) : vtt).getBytes(UTF8);
        }
        return mBytes;
    }

    @Override
    public long length() {
        return bytes().length;
    }

    @Override
    public String contentType() {
        return mSrt ? "text/srt; charset=utf-8" : "text/vtt; charset=utf-8";
    }

    @Override
    public int read(long pos, byte[] buf, int off, int len) {
        byte[] bytes = bytes();
        if (pos >= bytes.length) {
            return -1;
        }
        int n = (int) Math.min(len, bytes.length - pos);
        System.arraycopy(bytes, (int) pos, buf, off, n);
        return n;
    }
}

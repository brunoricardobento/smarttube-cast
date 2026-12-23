package app.castbridge.server;

import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** The same bytes as another resource, under the MIME type a DLNA TV asked for and with extra headers */
public final class RenamedResource implements HeaderResource {
    private final MediaResource mSource;
    private final String mContentType;
    private final Map<String, String> mHeaders;

    public RenamedResource(MediaResource source, String contentType, Map<String, String> headers) {
        mSource = source instanceof RenamedResource ? ((RenamedResource) source).mSource : source;
        mContentType = contentType;
        mHeaders = headers != null ? new LinkedHashMap<>(headers) : Collections.<String, String>emptyMap();
    }

    @Override
    public long length() {
        return mSource.length();
    }

    @Override
    public String contentType() {
        return mContentType;
    }

    @Override
    public int read(long pos, byte[] buf, int off, int len) throws IOException, InterruptedException {
        return mSource.read(pos, buf, off, len);
    }

    @Override
    public Map<String, String> extraHeaders() {
        return mHeaders;
    }
}

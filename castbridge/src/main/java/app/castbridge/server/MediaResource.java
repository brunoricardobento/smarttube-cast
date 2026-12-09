package app.castbridge.server;

import java.io.IOException;

/**
 * Something the local server serves with byte ranges.
 */
public interface MediaResource {
    long length();

    String contentType();

    /**
     * Reads up to len bytes at pos. May block while the bytes are downloaded.
     *
     * @return bytes read (at least 1), or -1 at the end
     */
    int read(long pos, byte[] buf, int off, int len) throws IOException, InterruptedException;
}

package app.castbridge.cache;

/**
 * A byte range of a remote file that is downloaded and cached as one piece.
 */
public final class Segment {
    /** Which remote file (e.g. "v", "a", "p") */
    public final String source;
    public final int index;
    /** Inclusive start, exclusive end, in the remote file */
    public final long start, end;
    /** Media time this piece starts at, for prefetch order */
    public final double timeSec;
    public final double endSec;

    public Segment(String source, int index, long start, long end, double timeSec, double endSec) {
        this.source = source;
        this.index = index;
        this.start = start;
        this.end = end;
        this.timeSec = timeSec;
        this.endSec = endSec;
    }

    public long length() {
        return end - start;
    }

    String key() {
        return source + "_" + index;
    }
}

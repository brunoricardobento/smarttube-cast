package app.castbridge.server;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import app.castbridge.cache.Segment;
import app.castbridge.cache.SegmentCache;
import app.castbridge.mp4.FragmentPatcher;

/**
 * A file made of pieces laid end to end: bytes held in memory, and cached segments (optionally patched on the way out).
 */
public final class PieceResource implements MediaResource {
    abstract static class Piece {
        final long outStart;

        Piece(long outStart) {
            this.outStart = outStart;
        }

        abstract long length();

        abstract int read(long offsetInPiece, byte[] buf, int off, int len) throws IOException, InterruptedException;

        long outEnd() {
            return outStart + length();
        }
    }

    static final class BytesPiece extends Piece {
        final byte[] bytes;

        BytesPiece(long outStart, byte[] bytes) {
            super(outStart);
            this.bytes = bytes;
        }

        @Override
        long length() {
            return bytes.length;
        }

        @Override
        int read(long offsetInPiece, byte[] buf, int off, int len) {
            int n = (int) Math.min(len, bytes.length - offsetInPiece);
            System.arraycopy(bytes, (int) offsetInPiece, buf, off, n);
            return n;
        }
    }

    /** Patch parameters for a fragment that goes into the combined MP4 */
    public static final class PatchSpec {
        final int trackId;
        final long firstSequence;
        final long srcOffset;
        final long outOffset;

        public PatchSpec(int trackId, long firstSequence, long srcOffset, long outOffset) {
            this.trackId = trackId;
            this.firstSequence = firstSequence;
            this.srcOffset = srcOffset;
            this.outOffset = outOffset;
        }
    }

    static final class SegmentPiece extends Piece {
        final SegmentCache cache;
        final Segment segment;
        final PatchSpec patchSpec;
        /** The part of the segment used: from this byte, this many */
        final long from;
        final long count;
        /** What the TV is playing when it reads this */
        final double timeSec;
        private List<FragmentPatcher.Patch> mPatches;

        SegmentPiece(long outStart, SegmentCache cache, Segment segment, PatchSpec patchSpec) {
            this(outStart, cache, segment, patchSpec, 0, segment.length(), segment.timeSec);
        }

        SegmentPiece(long outStart, SegmentCache cache, Segment segment, PatchSpec patchSpec, long from, long count,
                     double timeSec) {
            super(outStart);
            this.from = from;
            this.count = count;
            this.timeSec = timeSec;
            this.cache = cache;
            this.segment = segment;
            this.patchSpec = patchSpec;
        }

        @Override
        long length() {
            return count;
        }

        @Override
        int read(long offsetInPiece, byte[] buf, int off, int len) throws IOException, InterruptedException {
            for (int attempt = 0; ; attempt++) {
                File file = cache.get(segment, timeSec);
                try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
                    List<FragmentPatcher.Patch> patches = patches(raf);
                    int n = (int) Math.min(len, count - offsetInPiece);
                    raf.seek(from + offsetInPiece);
                    raf.readFully(buf, off, n);
                    if (patches != null) {
                        FragmentPatcher.apply(patches, offsetInPiece, buf, off, n);
                    }
                    return n;
                } catch (FileNotFoundException e) {
                    // Evicted between get() and open: fetch it again, once
                    if (attempt > 0) {
                        throw e;
                    }
                }
            }
        }

        private synchronized List<FragmentPatcher.Patch> patches(RandomAccessFile raf) throws IOException {
            if (patchSpec == null) {
                return null;
            }
            if (mPatches == null) {
                mPatches = FragmentPatcher.compute(raf, segment.length(), patchSpec.trackId, patchSpec.firstSequence,
                        patchSpec.srcOffset, patchSpec.outOffset);
            }
            return mPatches;
        }
    }

    /** Builds a PieceResource piece by piece */
    public static final class Builder {
        private final List<Piece> mPieces = new ArrayList<>();
        private long mLength;

        public Builder bytes(byte[] bytes) {
            mPieces.add(new BytesPiece(mLength, bytes));
            mLength += bytes.length;
            return this;
        }

        public Builder segment(SegmentCache cache, Segment segment, PatchSpec patch) {
            mPieces.add(new SegmentPiece(mLength, cache, segment, patch));
            mLength += segment.length();
            return this;
        }

        /** Only count bytes of the segment, from this one on; timeSec: what they play */
        public Builder part(SegmentCache cache, Segment segment, long from, long count, double timeSec) {
            if (from < 0 || count <= 0 || from + count > segment.length()) {
                throw new IllegalArgumentException("Part outside its segment");
            }
            mPieces.add(new SegmentPiece(mLength, cache, segment, null, from, count, timeSec));
            mLength += count;
            return this;
        }

        public long length() {
            return mLength;
        }

        public PieceResource build(String contentType) {
            return new PieceResource(mPieces, mLength, contentType);
        }
    }

    private final List<Piece> mPieces;
    private final long mLength;
    private final String mContentType;

    private PieceResource(List<Piece> pieces, long length, String contentType) {
        mPieces = Collections.unmodifiableList(new ArrayList<>(pieces));
        mLength = length;
        mContentType = contentType;
    }

    public static PieceResource ofText(String text, String contentType) {
        return new Builder().bytes(text.getBytes(Charset.forName("UTF-8"))).build(contentType);
    }

    @Override
    public long length() {
        return mLength;
    }

    @Override
    public String contentType() {
        return mContentType;
    }

    @Override
    public int read(long pos, byte[] buf, int off, int len) throws IOException, InterruptedException {
        if (pos >= mLength) {
            return -1;
        }
        Piece piece = find(pos);
        long inPiece = pos - piece.outStart;
        int n = (int) Math.min(len, piece.length() - inPiece);
        return piece.read(inPiece, buf, off, n);
    }

    private Piece find(long pos) {
        int lo = 0;
        int hi = mPieces.size() - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (mPieces.get(mid).outStart <= pos) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return mPieces.get(lo);
    }
}

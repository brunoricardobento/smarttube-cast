package app.castbridge.mp4;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The layout of one fragmented MP4 track file (as YouTube serves DASH on demand):
 * ftyp+moov at the start, a sidx that lists every fragment's byte range and duration, then moof+mdat pairs.
 * Built from the first bytes of the file only (up to the end of the sidx).
 */
public final class TrackIndex {
    /** A fragment (sidx "subsegment"): one or more moof+mdat pairs */
    public static final class Fragment {
        public final int index;
        /** Absolute byte offset in the source file */
        public final long offset;
        public final long size;
        /** Earliest presentation time in the track's timescale */
        public final long time;
        public final long duration;

        Fragment(int index, long offset, long size, long time, long duration) {
            this.index = index;
            this.offset = offset;
            this.size = size;
            this.time = time;
            this.duration = duration;
        }

        public long end() {
            return offset + size;
        }
    }

    /** The raw ftyp+moov bytes */
    public final byte[] init;
    /** The raw moov box */
    public final byte[] moov;
    /** Bytes [0, firstFragmentOffset) of the file: init, sidx and anything in between */
    public final byte[] header;
    public final long timescale;
    public final List<Fragment> fragments;
    public final long totalLength;

    private TrackIndex(byte[] init, byte[] moov, byte[] header, long timescale, List<Fragment> fragments) {
        this.init = init;
        this.moov = moov;
        this.header = header;
        this.timescale = timescale;
        this.fragments = Collections.unmodifiableList(fragments);
        Fragment last = fragments.get(fragments.size() - 1);
        this.totalLength = last.end();
    }

    public long durationUs() {
        long d = 0;
        for (Fragment f : fragments) {
            d += f.duration;
        }
        return d * 1_000_000L / timescale;
    }

    public double timeSec(Fragment f) {
        return f.time / (double) timescale;
    }

    public double endSec(Fragment f) {
        return (f.time + f.duration) / (double) timescale;
    }

    public long firstFragmentOffset() {
        return fragments.get(0).offset;
    }

    /**
     * @param head bytes [0, head.length) of the file; must reach at least the end of the sidx
     */
    public static TrackIndex parse(byte[] head) throws IOException {
        Mp4.Box moovBox = null;
        Mp4.Box sidxBox = null;
        int initEnd = -1;

        int pos = 0;
        while (pos < head.length) {
            Mp4.Box box = Mp4.boxAt(head, pos, head.length);
            if (box == null) {
                break;
            }
            if ("moov".equals(box.type)) {
                moovBox = box;
                initEnd = box.end();
            } else if ("sidx".equals(box.type)) {
                sidxBox = box;
                break;
            } else if ("moof".equals(box.type) || "mdat".equals(box.type)) {
                break;
            }
            pos = box.end();
        }

        if (moovBox == null) {
            throw new IOException("No moov in track header");
        }
        if (sidxBox == null) {
            throw new IOException("No sidx in track header (live or OTF stream?)");
        }

        // sidx: version/flags, reference_ID, timescale, earliest_presentation_time, first_offset, reserved, count
        int o = sidxBox.contentStart();
        int version = head[o] & 0xFF;
        o += 4;
        o += 4; // reference_ID
        long timescale = Mp4.u32(head, o);
        o += 4;
        long ept;
        long firstOffset;
        if (version == 0) {
            ept = Mp4.u32(head, o);
            firstOffset = Mp4.u32(head, o + 4);
            o += 8;
        } else {
            ept = Mp4.u64(head, o);
            firstOffset = Mp4.u64(head, o + 8);
            o += 16;
        }
        o += 2; // reserved
        int count = Mp4.u16(head, o);
        o += 2;

        if (timescale == 0 || count == 0) {
            throw new IOException("Empty sidx");
        }

        List<Fragment> fragments = new ArrayList<>(count);
        long offset = sidxBox.end() + firstOffset;
        long time = ept;
        for (int i = 0; i < count; i++) {
            long ref = Mp4.u32(head, o);
            long duration = Mp4.u32(head, o + 4);
            o += 12;
            if ((ref & 0x80000000L) != 0) {
                throw new IOException("Hierarchical sidx is not supported");
            }
            long size = ref & 0x7FFFFFFFL;
            fragments.add(new Fragment(i, offset, size, time, duration));
            offset += size;
            time += duration;
        }

        long first = fragments.get(0).offset;
        if (first > head.length) {
            throw new IOException("Header ends before the first fragment: " + head.length + " < " + first);
        }

        byte[] init = new byte[initEnd];
        System.arraycopy(head, 0, init, 0, initEnd);
        byte[] moov = Mp4.copy(head, moovBox);
        byte[] header = new byte[(int) first];
        System.arraycopy(head, 0, header, 0, (int) first);

        return new TrackIndex(init, moov, header, timescale, fragments);
    }
}

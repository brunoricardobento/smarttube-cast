package app.castbridge.mp4;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Plans one ordinary (not fragmented) MP4 with both tracks out of two single-track fragmented MP4s, for DLNA TVs that
 * do not play fragments. The frames are copied as they are, nothing is encoded.
 * <p>
 * Output: ftyp, moov with the size, place and time of every frame, then one mdat with about a second of sound, a second
 * of video, and so on. All that is needed is the fragments' own headers ({@link FragmentSamples}), so the whole file is
 * known, to the byte, before the video is downloaded.
 */
public final class IndexedLayout {
    public static final int VIDEO_TRACK_ID = 1;
    public static final int AUDIO_TRACK_ID = 2;
    private static final double CHUNK_SEC = 1.0;
    private static final long MAX_32 = 0xFFFFFFFFL;

    /** Bytes of a source fragment placed in the output, right after the part before */
    public static final class Part {
        /** {@link #VIDEO_TRACK_ID} or {@link #AUDIO_TRACK_ID} */
        public final int trackId;
        /** Which fragment of the track */
        public final int fragment;
        /** From the fragment's first byte */
        public final long offset;
        public long length;
        public final double timeSec;
        int samples;
        long outOffset;

        Part(int trackId, int fragment, long offset, double timeSec) {
            this.trackId = trackId;
            this.fragment = fragment;
            this.offset = offset;
            this.timeSec = timeSec;
        }
    }

    /** ftyp, moov and the start of the mdat */
    public final byte[] header;
    public final List<Part> parts;
    public final long totalLength;

    private IndexedLayout(byte[] header, List<Part> parts, long totalLength) {
        this.header = header;
        this.parts = Collections.unmodifiableList(parts);
        this.totalLength = totalLength;
    }

    /** One track: its sample tables and its parts */
    private static final class Track {
        final int id;
        final byte[] moov;
        final Mp4.Box trak;
        final long timescale;
        final List<FragmentSamples> fragments;
        final List<Part> parts = new ArrayList<>();
        int count;
        long duration;
        long firstTime;
        /** Added to every shift so that none is negative (older players do not take negative ones) */
        int shiftFix;

        Track(int id, byte[] moov, List<FragmentSamples> fragments) throws IOException {
            this.id = id;
            this.moov = moov;
            this.fragments = fragments;
            this.trak = need(moov, need(moov, null, "moov"), "trak");
            Mp4.Box mdhd = need(moov, need(moov, trak, "mdia"), "mdhd");
            this.timescale = Mp4.u32(moov, mdhd.contentStart() + (Mp4.version(moov, mdhd) == 1 ? 20 : 12));
            if (timescale == 0 || fragments.isEmpty()) {
                throw new IOException("Empty track");
            }
            plan();
        }

        private void plan() {
            joinTimes();
            firstTime = Math.max(0, fragments.get(0).decodeTime);
            long time = firstTime;
            int minShift = 0;
            double lastSec = 0;
            for (int f = 0; f < fragments.size(); f++) {
                FragmentSamples s = fragments.get(f);
                Part part = null;
                long slot = -1;
                for (int i = 0; i < s.count; i++) {
                    double sec = time / (double) timescale;
                    long now = (long) (sec / CHUNK_SEC);
                    if (part == null || now != slot || s.offsets[i] != part.offset + part.length) {
                        lastSec = Math.max(lastSec, sec);
                        part = new Part(id, f, s.offsets[i], lastSec);
                        parts.add(part);
                        slot = now;
                    }
                    part.length += s.sizes[i];
                    part.samples++;
                    minShift = Math.min(minShift, s.shifts[i]);
                    time += s.durations[i];
                    count++;
                }
            }
            duration = time - firstTime;
            shiftFix = -minShift;
        }

        /** Each fragment says when it starts: the last frame before it lasts until then, so sound and image never drift */
        private void joinTimes() {
            long expected = -1;
            FragmentSamples before = null;
            for (FragmentSamples s : fragments) {
                if (s.decodeTime >= 0 && expected >= 0) {
                    int last = before.count - 1;
                    long fixed = before.durations[last] + (s.decodeTime - expected);
                    if (fixed >= 0 && fixed <= Integer.MAX_VALUE) {
                        before.durations[last] = (int) fixed;
                        expected = s.decodeTime;
                    }
                } else if (s.decodeTime >= 0) {
                    expected = s.decodeTime;
                } else if (expected < 0) {
                    expected = 0;
                }
                expected += sum(s.durations);
                before = s;
            }
        }

        private static long sum(int[] values) {
            long total = 0;
            for (int v : values) {
                total += v;
            }
            return total;
        }
    }

    /** Big-endian table under construction */
    private static final class Table {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();

        Table put(long v) {
            out.write((int) (v >>> 24));
            out.write((int) (v >>> 16));
            out.write((int) (v >>> 8));
            out.write((int) v);
            return this;
        }

        byte[] bytes() {
            return out.toByteArray();
        }
    }

    /** Pairs {run length, value} */
    private static final class Runs {
        final Table table = new Table();
        int entries;
        private long mRun;
        private long mValue;

        void add(long value) {
            if (mRun > 0 && value != mValue) {
                flush();
            }
            mValue = value;
            mRun++;
        }

        private void flush() {
            if (mRun > 0) {
                table.put(mRun).put(mValue);
                entries++;
                mRun = 0;
            }
        }

        byte[] box(String type) {
            flush();
            return Mp4.box(type, new Table().put(0).put(entries).bytes(), table.bytes());
        }
    }

    public static IndexedLayout build(TrackIndex video, List<FragmentSamples> videoSamples,
                                      TrackIndex audio, List<FragmentSamples> audioSamples) throws IOException {
        Track v = new Track(VIDEO_TRACK_ID, video.moov, videoSamples);
        Track a = new Track(AUDIO_TRACK_ID, audio.moov, audioSamples);

        // By time; on a tie the sound goes first (small, and needed to start). The sort keeps each track's order.
        List<Part> parts = new ArrayList<>(a.parts);
        parts.addAll(v.parts);
        Collections.sort(parts, (x, y) -> Double.compare(x.timeSec, y.timeSec));
        long data = 0;
        for (Part p : parts) {
            p.outOffset = data;
            data += p.length;
        }

        byte[] ftyp = Mp4.box("ftyp", Mp4.fourcc("mp42"), new byte[4], Mp4.fourcc("isom"), Mp4.fourcc("mp42"), Mp4.fourcc("avc1"));
        boolean big = data + 64L * 1024 * 1024 > MAX_32;
        byte[] mdat;
        if (big) {
            mdat = new byte[16];
            Mp4.put32(mdat, 0, 1);
            Mp4.put64(mdat, 8, data + 16);
        } else {
            mdat = new byte[8];
            Mp4.put32(mdat, 0, data + 8);
        }
        System.arraycopy(Mp4.fourcc("mdat"), 0, mdat, 4, 4);

        // The places depend on the moov's size, which does not depend on them: once to measure, once for real
        long dataStart = ftyp.length + moov(v, a, 0, big).length + mdat.length;
        byte[] moov = moov(v, a, dataStart, big);
        byte[] header = Mp4.concat(ftyp, moov, mdat);
        if (header.length != dataStart) {
            throw new IllegalStateException("moov size changed");
        }
        return new IndexedLayout(header, parts, dataStart + data);
    }

    private static byte[] moov(Track v, Track a, long dataStart, boolean big) throws IOException {
        Mp4.Box root = need(v.moov, null, "moov");
        byte[] mvhd = Mp4.copy(v.moov, need(v.moov, root, "mvhd"));
        boolean v1 = mvhd[8] == 1;
        long timescale = Mp4.u32(mvhd, 8 + (v1 ? 20 : 12));
        byte[] trakV = trak(v, timescale, dataStart, big);
        byte[] trakA = trak(a, timescale, dataStart, big);
        long duration = Math.max(movieDuration(v, timescale), movieDuration(a, timescale));
        putDuration(mvhd, 8 + (v1 ? 24 : 16), v1, duration);
        Mp4.put32(mvhd, mvhd.length - 4, 3); // next_track_ID
        return Mp4.box("moov", mvhd, trakV, trakA);
    }

    private static byte[] trak(Track t, long movieTimescale, long dataStart, boolean big) throws IOException {
        byte[] b = t.moov;
        long[] edit = edit(t);
        byte[] tkhd = Mp4.copy(b, need(b, t.trak, "tkhd"));
        boolean v1 = tkhd[8] == 1;
        tkhd[11] |= 7; // enabled, in movie, in preview
        Mp4.put32(tkhd, 8 + (v1 ? 20 : 12), t.id);
        putDuration(tkhd, 8 + (v1 ? 28 : 20), v1, movieDuration(t, movieTimescale));

        Mp4.Box mdia = need(b, t.trak, "mdia");
        byte[] mdhd = Mp4.copy(b, need(b, mdia, "mdhd"));
        v1 = mdhd[8] == 1;
        putDuration(mdhd, 8 + (v1 ? 24 : 16), v1, t.duration);

        Mp4.Box minf = need(b, mdia, "minf");
        List<byte[]> minfParts = new ArrayList<>();
        for (Mp4.Box child : Mp4.children(b, minf)) {
            if (!"stbl".equals(child.type)) {
                minfParts.add(Mp4.copy(b, child));
            }
        }
        minfParts.add(stbl(t, need(b, minf, "stbl"), dataStart, big));

        byte[] newMdia = Mp4.box("mdia", mdhd, Mp4.copy(b, need(b, mdia, "hdlr")),
                Mp4.box("minf", minfParts.toArray(new byte[0][])));
        byte[] edts = edts(t, edit, movieTimescale);
        return edts != null ? Mp4.box("trak", tkhd, edts, newMdia) : Mp4.box("trak", tkhd, newMdia);
    }

    /**
     * Where the track starts: {media time to start at, delay before it}, in its timescale. Keeps the source's
     * edit list (e.g. the AAC encoder's silent start is skipped), so sound and image stay together.
     */
    private static long[] edit(Track t) {
        long start = 0;
        Mp4.Box edts = Mp4.find(t.moov, t.trak, "edts");
        Mp4.Box elst = edts != null ? Mp4.find(t.moov, edts, "elst") : null;
        if (elst != null) {
            boolean v1 = Mp4.version(t.moov, elst) == 1;
            int c = elst.contentStart();
            long n = Mp4.u32(t.moov, c + 4);
            int step = v1 ? 20 : 12;
            for (int i = 0, o = c + 8; i < n && o + step <= elst.end(); i++, o += step) {
                long media = v1 ? Mp4.u64(t.moov, o + 8) : (int) Mp4.u32(t.moov, o + 4);
                if (media >= 0) {
                    start = media;
                    break;
                }
            }
        }
        long media = start + t.shiftFix - t.firstTime;
        return new long[]{Math.max(0, media), Math.max(0, -media)};
    }

    private static long movieDuration(Track t, long movieTimescale) {
        long[] edit = edit(t);
        return scale(Math.max(0, t.duration - edit[0]) + edit[1], t.timescale, movieTimescale);
    }

    private static long scale(long value, long from, long to) {
        return Math.round(value * (double) to / from);
    }

    private static byte[] edts(Track t, long[] edit, long movieTimescale) {
        long delay = scale(edit[1], t.timescale, movieTimescale);
        if (edit[0] == 0 && delay == 0) {
            return null;
        }
        Table e = new Table().put(0).put(delay > 0 ? 2 : 1);
        if (delay > 0) {
            e.put(delay).put(-1).put(0x10000);
        }
        e.put(Math.min(MAX_32, scale(Math.max(0, t.duration - edit[0]), t.timescale, movieTimescale))).put(edit[0]).put(0x10000);
        return Mp4.box("edts", Mp4.box("elst", e.bytes()));
    }

    private static byte[] stbl(Track t, Mp4.Box source, long dataStart, boolean big) throws IOException {
        Runs stts = new Runs();
        Runs ctts = new Runs();
        Table stss = new Table();
        Table stsz = new Table().put(0).put(0).put(t.count);
        int syncCount = 0;
        int number = 0;
        boolean shifted = false;
        for (FragmentSamples s : t.fragments) {
            for (int i = 0; i < s.count; i++) {
                number++;
                stts.add(s.durations[i]);
                int shift = s.shifts[i] + t.shiftFix;
                ctts.add(shift);
                shifted |= shift != 0;
                stsz.put(s.sizes[i]);
                if (s.sync[i]) {
                    stss.put(number);
                    syncCount++;
                }
            }
        }

        Table stsc = new Table();
        Table stco = new Table();
        int stscCount = 0;
        int before = -1;
        for (int i = 0; i < t.parts.size(); i++) {
            Part p = t.parts.get(i);
            if (p.samples != before) {
                stsc.put(i + 1).put(p.samples).put(1);
                stscCount++;
                before = p.samples;
            }
            long at = dataStart + p.outOffset;
            if (big) {
                stco.put(at >>> 32);
            }
            stco.put(at);
        }

        List<byte[]> boxes = new ArrayList<>();
        boxes.add(Mp4.copy(t.moov, need(t.moov, source, "stsd")));
        boxes.add(stts.box("stts"));
        if (shifted) {
            boxes.add(ctts.box("ctts"));
        }
        if (t.id == VIDEO_TRACK_ID && syncCount < t.count) { // without it, every frame is a place to start (sound)
            boxes.add(Mp4.box("stss", new Table().put(0).put(syncCount).bytes(), stss.bytes()));
        }
        boxes.add(Mp4.box("stsc", new Table().put(0).put(stscCount).bytes(), stsc.bytes()));
        boxes.add(Mp4.box("stsz", stsz.bytes()));
        boxes.add(Mp4.box(big ? "co64" : "stco", new Table().put(0).put(t.parts.size()).bytes(), stco.bytes()));
        return Mp4.box("stbl", boxes.toArray(new byte[0][]));
    }

    private static void putDuration(byte[] box, int offset, boolean is64, long duration) {
        if (is64) {
            Mp4.put64(box, offset, duration);
        } else {
            Mp4.put32(box, offset, Math.min(duration, MAX_32));
        }
    }

    /** parent null: b is the box itself */
    private static Mp4.Box need(byte[] b, Mp4.Box parent, String type) throws IOException {
        Mp4.Box box = parent == null ? Mp4.boxAt(b, 0, b.length) : Mp4.find(b, parent, type);
        if (box == null || !type.equals(box.type)) {
            throw new IOException("No " + type + " in the track header");
        }
        return box;
    }
}

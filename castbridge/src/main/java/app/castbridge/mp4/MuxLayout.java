package app.castbridge.mp4;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Plans one fragmented MP4 with both tracks out of two single-track fragmented MP4s, without touching the samples.
 * <p>
 * Output: ftyp, moov (both traks), one sidx (the seek index), then every source fragment (moof+mdat) copied as is,
 * interleaved by time. Only a few header fields change (track IDs, sequence numbers), never a size, so every byte offset
 * of the output, and its total length, is known before any fragment is downloaded. That is what lets the local server
 * answer any byte range (seeking) and give a Content-Length up front.
 */
public final class MuxLayout {
    public static final int VIDEO_TRACK_ID = 1;
    public static final int AUDIO_TRACK_ID = 2;

    /** A source fragment placed in the output */
    public static final class OutFragment {
        /** {@link #VIDEO_TRACK_ID} or {@link #AUDIO_TRACK_ID} */
        public final int trackId;
        public final TrackIndex.Fragment source;
        public final long outOffset;
        /** Order in the output, from 0 */
        public final int position;
        public final double startSec;

        OutFragment(int trackId, TrackIndex.Fragment source, long outOffset, int position, double startSec) {
            this.trackId = trackId;
            this.source = source;
            this.outOffset = outOffset;
            this.position = position;
            this.startSec = startSec;
        }

        public long outEnd() {
            return outOffset + source.size;
        }

        /** First moof sequence number to use in this fragment (several moofs in one fragment count up from it) */
        public long firstSequence() {
            return position * 16L + 1;
        }
    }

    public final byte[] header;
    public final List<OutFragment> fragments;
    public final long totalLength;

    private MuxLayout(byte[] header, List<OutFragment> fragments, long totalLength) {
        this.header = header;
        this.fragments = Collections.unmodifiableList(fragments);
        this.totalLength = totalLength;
    }

    public static MuxLayout build(TrackIndex video, TrackIndex audio, long durationMs) throws IOException {
        byte[] ftyp = ftyp();
        byte[] moov = mergeMoov(video.moov, audio.moov, durationMs);

        // Interleave by start time; on a tie the audio goes first (it is small and the player needs it to start)
        List<Object[]> order = new ArrayList<>();
        for (TrackIndex.Fragment f : video.fragments) {
            order.add(new Object[]{VIDEO_TRACK_ID, f, video.timeSec(f)});
        }
        for (TrackIndex.Fragment f : audio.fragments) {
            order.add(new Object[]{AUDIO_TRACK_ID, f, audio.timeSec(f)});
        }
        Collections.sort(order, (a, b) -> {
            int c = Double.compare((Double) a[2], (Double) b[2]);
            if (c != 0) {
                return c;
            }
            return Integer.compare((Integer) b[0], (Integer) a[0]);
        });

        // Seek points: see buildSidx. Count them first, the sidx size depends on it.
        long[] seekTimes = seekTimes(order, video.timescale);
        int refCount = 0;
        long last = Long.MIN_VALUE;
        for (long t : seekTimes) {
            if (t > last) {
                refCount++;
                last = t;
            }
        }

        int sidxSize = 40 + 12 * refCount;
        long headerSize = ftyp.length + moov.length + sidxSize;

        List<OutFragment> out = new ArrayList<>(order.size());
        long pos = headerSize;
        for (int i = 0; i < order.size(); i++) {
            Object[] o = order.get(i);
            TrackIndex.Fragment f = (TrackIndex.Fragment) o[1];
            out.add(new OutFragment((Integer) o[0], f, pos, i, (Double) o[2]));
            pos += f.size;
        }
        long total = pos;

        byte[] sidx = buildSidx(out, seekTimes, refCount, video.timescale, ftyp.length + moov.length + sidxSize, total);
        if (sidx.length != sidxSize) {
            throw new IllegalStateException("sidx size mismatch");
        }

        return new MuxLayout(Mp4.concat(ftyp, moov, sidx), out, total);
    }

    /**
     * For each output position k: the earliest time from which playback can start reading at that position, i.e. the
     * latest of each track's first fragment start at or after k. Seeking to t uses the last position whose time is <= t,
     * so the fragments that cover t, for every track, come at or after it. In the given timescale.
     */
    private static long[] seekTimes(List<Object[]> order, long timescale) {
        int n = order.size();
        long[] result = new long[n];
        double nextVideo = Double.MAX_VALUE;
        double nextAudio = Double.MAX_VALUE;
        double[] times = new double[n];
        for (int k = n - 1; k >= 0; k--) {
            Object[] o = order.get(k);
            double start = (Double) o[2];
            if ((Integer) o[0] == VIDEO_TRACK_ID) {
                nextVideo = start;
            } else {
                nextAudio = start;
            }
            double t = Math.max(nextVideo == Double.MAX_VALUE ? 0 : nextVideo, nextAudio == Double.MAX_VALUE ? 0 : nextAudio);
            times[k] = t;
        }
        // Monotonic, as the format requires
        double max = 0;
        for (int k = 0; k < n; k++) {
            max = Math.max(max, times[k]);
            result[k] = (long) Math.floor(max * timescale);
        }
        return result;
    }

    private static byte[] buildSidx(List<OutFragment> out, long[] seekTimes, int refCount, long timescale, long sidxEnd, long total) {
        byte[] b = new byte[40 + 12 * refCount];
        Mp4.put32(b, 0, b.length);
        System.arraycopy(Mp4.fourcc("sidx"), 0, b, 4, 4);
        b[8] = 1; // version 1, flags 0
        Mp4.put32(b, 12, VIDEO_TRACK_ID);
        Mp4.put32(b, 16, timescale);
        Mp4.put64(b, 20, seekTimes[0]);
        Mp4.put64(b, 28, out.get(0).outOffset - sidxEnd);
        // reserved (2) = 0
        b[38] = (byte) (refCount >>> 8);
        b[39] = (byte) refCount;

        // Group consecutive positions sharing a seek time into one reference
        List<long[]> refs = new ArrayList<>(refCount); // {offset, time}
        long lastTime = Long.MIN_VALUE;
        for (int k = 0; k < out.size(); k++) {
            if (seekTimes[k] > lastTime) {
                refs.add(new long[]{out.get(k).outOffset, seekTimes[k]});
                lastTime = seekTimes[k];
            }
        }

        long endTime = seekTimes[seekTimes.length - 1];
        for (OutFragment f : out) {
            // the end of the media, for the last reference's duration
            if (f.trackId == VIDEO_TRACK_ID) {
                endTime = Math.max(endTime, f.source.time + f.source.duration);
            }
        }

        int o = 40;
        for (int i = 0; i < refs.size(); i++) {
            long start = refs.get(i)[0];
            long end = i + 1 < refs.size() ? refs.get(i + 1)[0] : total;
            long t = refs.get(i)[1];
            long tNext = i + 1 < refs.size() ? refs.get(i + 1)[1] : Math.max(endTime, t);
            long size = end - start;
            if (size > 0x7FFFFFFFL) {
                throw new IllegalStateException("Reference too big: " + size);
            }
            Mp4.put32(b, o, size); // reference_type 0
            Mp4.put32(b, o + 4, tNext - t);
            Mp4.put32(b, o + 8, 0x90000000L); // starts_with_SAP=1, SAP_type=1
            o += 12;
        }
        return b;
    }

    private static byte[] ftyp() {
        return Mp4.box("ftyp",
                Mp4.fourcc("isom"), new byte[]{0, 0, 2, 0},
                Mp4.fourcc("isom"), Mp4.fourcc("iso2"), Mp4.fourcc("iso6"), Mp4.fourcc("avc1"), Mp4.fourcc("mp41"));
    }

    /** moov with mvhd from the video, the video trak as track 1, the audio trak as track 2, and an mvex for both */
    static byte[] mergeMoov(byte[] videoMoov, byte[] audioMoov, long durationMs) throws IOException {
        Mp4.Box vMoov = Mp4.boxAt(videoMoov, 0, videoMoov.length);
        Mp4.Box aMoov = Mp4.boxAt(audioMoov, 0, audioMoov.length);
        if (vMoov == null || aMoov == null) {
            throw new IOException("Bad moov");
        }

        Mp4.Box mvhdBox = Mp4.find(videoMoov, vMoov, "mvhd");
        Mp4.Box vTrak = Mp4.find(videoMoov, vMoov, "trak");
        Mp4.Box aTrak = Mp4.find(audioMoov, aMoov, "trak");
        if (mvhdBox == null || vTrak == null || aTrak == null) {
            throw new IOException("moov without mvhd or trak");
        }

        byte[] mvhd = Mp4.copy(videoMoov, mvhdBox);
        int c = mvhdBox.headerSize;
        int version = mvhd[c] & 0xFF;
        long timescale;
        if (version == 1) {
            timescale = Mp4.u32(mvhd, c + 20);
            Mp4.put64(mvhd, c + 24, durationMs * timescale / 1000);
        } else {
            timescale = Mp4.u32(mvhd, c + 12);
            Mp4.put32(mvhd, c + 16, Math.min(durationMs * timescale / 1000, 0xFFFFFFFFL));
        }
        Mp4.put32(mvhd, mvhd.length - 4, 3); // next_track_ID

        byte[] trakV = Mp4.copy(videoMoov, vTrak);
        byte[] trakA = Mp4.copy(audioMoov, aTrak);
        setTkhdTrackId(trakV, VIDEO_TRACK_ID);
        setTkhdTrackId(trakA, AUDIO_TRACK_ID);

        byte[] mehd = new byte[20];
        Mp4.put32(mehd, 0, 20);
        System.arraycopy(Mp4.fourcc("mehd"), 0, mehd, 4, 4);
        mehd[8] = 1; // version 1
        Mp4.put64(mehd, 12, durationMs * timescale / 1000);

        byte[] mvex = Mp4.box("mvex", mehd, trex(videoMoov, vMoov, VIDEO_TRACK_ID), trex(audioMoov, aMoov, AUDIO_TRACK_ID));

        return Mp4.box("moov", mvhd, trakV, trakA, mvex);
    }

    private static void setTkhdTrackId(byte[] trak, int trackId) throws IOException {
        Mp4.Box root = Mp4.boxAt(trak, 0, trak.length);
        Mp4.Box tkhd = root != null ? Mp4.find(trak, root, "tkhd") : null;
        if (tkhd == null) {
            throw new IOException("trak without tkhd");
        }
        int c = tkhd.contentStart();
        int version = trak[c] & 0xFF;
        Mp4.put32(trak, c + (version == 1 ? 20 : 12), trackId);
    }

    /** The source's trex for its track with the new track ID, or a default one */
    private static byte[] trex(byte[] moov, Mp4.Box moovBox, int trackId) {
        Mp4.Box mvex = Mp4.find(moov, moovBox, "mvex");
        Mp4.Box trexBox = mvex != null ? Mp4.find(moov, mvex, "trex") : null;
        byte[] trex;
        if (trexBox != null) {
            trex = Mp4.copy(moov, trexBox);
        } else {
            trex = new byte[32];
            Mp4.put32(trex, 0, 32);
            System.arraycopy(Mp4.fourcc("trex"), 0, trex, 4, 4);
            Mp4.put32(trex, 16, 1); // default_sample_description_index
        }
        Mp4.put32(trex, 12, trackId);
        return trex;
    }
}

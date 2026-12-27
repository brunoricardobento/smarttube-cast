package app.castbridge.mp4;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/** A single-track fragmented MP4 laid out as YouTube's: ftyp, moov, sidx, then moof + mdat for each fragment */
public final class FakeTrack {
    public static final class Sample {
        public final byte[] data;
        /** In the track's timescale, as the source gives them */
        public final long decode;
        public final int shift;
        public final boolean sync;

        Sample(byte[] data, long decode, int shift, boolean sync) {
            this.data = data;
            this.decode = decode;
            this.shift = shift;
            this.sync = sync;
        }
    }

    public byte[] file;
    /** Last byte of the sidx */
    public long indexEnd;
    public long initEnd;
    public final List<Sample> samples = new ArrayList<>();

    /** H.264-like: 5 s fragments, a keyframe first, frames shown out of order, an edit list */
    public static FakeTrack video(int fragments, int fps) {
        return new FakeTrack(true, fragments, 90000, 5 * fps, 90000 / fps, 3000);
    }

    /** AAC-like: 1024-sample frames, about 10 s per fragment */
    public static FakeTrack audio(int fragments) {
        return new FakeTrack(false, fragments, 44100, 431, 1024, 370);
    }

    private FakeTrack(boolean video, int fragments, int timescale, int perFragment, int duration, int size) {
        Random random = new Random(video ? 1 : 2);
        List<byte[]> bodies = new ArrayList<>();
        long decode = 0;
        for (int f = 0; f < fragments; f++) {
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            byte[] trun = new byte[(video ? 16 : 12) + perFragment * (video ? 8 : 4)];
            int flags = video ? 0x1 | 0x4 | 0x200 | 0x800 : 0x1 | 0x200;
            Mp4.put32(trun, 0, flags);
            Mp4.put32(trun, 4, perFragment);
            int o = video ? 16 : 12;
            if (video) {
                Mp4.put32(trun, 12, 0x02000000); // the first one is a keyframe
            }
            long start = decode;
            for (int i = 0; i < perFragment; i++) {
                byte[] bytes = new byte[size / 2 + random.nextInt(size)];
                random.nextBytes(bytes);
                data.write(bytes, 0, bytes.length);
                int shift = video ? (i % 3) * duration : 0;
                samples.add(new Sample(bytes, decode, shift, !video || i == 0));
                Mp4.put32(trun, o, bytes.length);
                o += 4;
                if (video) {
                    Mp4.put32(trun, o, shift);
                    o += 4;
                }
                decode += duration;
            }
            byte[] tfhd = ints(0x020000 | 0x8 | 0x20, 1, duration, video ? 0x01010000 : 0x02000000);
            byte[] tfdt = ints(0x01000000, start >>> 32, start);
            int moofSize = 8 + 16 + 8 + (8 + tfhd.length) + (8 + tfdt.length) + (8 + trun.length);
            Mp4.put32(trun, 8, moofSize + 8);
            byte[] moof = Mp4.box("moof", Mp4.box("mfhd", ints(0, f + 1)),
                    Mp4.box("traf", Mp4.box("tfhd", tfhd), Mp4.box("tfdt", tfdt), Mp4.box("trun", trun)));
            if (moof.length != moofSize) {
                throw new IllegalStateException();
            }
            bodies.add(Mp4.concat(moof, Mp4.box("mdat", data.toByteArray())));
        }

        byte[] ftyp = Mp4.box("ftyp", Mp4.fourcc("dash"), new byte[4]);
        byte[] mvhd = new byte[100];
        Mp4.put32(mvhd, 12, 1000);
        Mp4.put32(mvhd, 96, 2);
        byte[] tkhd = new byte[84];
        Mp4.put32(tkhd, 0, 3);
        Mp4.put32(tkhd, 12, 1);
        byte[] mdhd = new byte[24];
        Mp4.put32(mdhd, 12, timescale);
        byte[] stbl = Mp4.box("stbl", Mp4.box("stsd", ints(0, 1), Mp4.box(video ? "avc1" : "mp4a", new byte[78])),
                Mp4.box("stts", ints(0, 0)), Mp4.box("stsc", ints(0, 0)), Mp4.box("stsz", ints(0, 0, 0)), Mp4.box("stco", ints(0, 0)));
        byte[] mdia = Mp4.box("mdia", Mp4.box("mdhd", mdhd), Mp4.box("hdlr", new byte[24]),
                Mp4.box("minf", Mp4.box(video ? "vmhd" : "smhd", new byte[8]), Mp4.box("dinf", new byte[4]), stbl));
        byte[] edts = Mp4.box("edts", Mp4.box("elst", ints(0, 1, 0, 1024, 0x10000)));
        byte[] trak = Mp4.box("trak", Mp4.box("tkhd", tkhd), edts, mdia);
        byte[] moov = Mp4.box("moov", Mp4.box("mvhd", mvhd), trak,
                Mp4.box("mvex", Mp4.box("trex", ints(0, 1, 1, 0, 0, 0))));

        byte[] sidx = new byte[24 + 12 * fragments];
        Mp4.put32(sidx, 4, 1);
        Mp4.put32(sidx, 8, timescale);
        sidx[22] = (byte) (fragments >> 8);
        sidx[23] = (byte) fragments;
        for (int f = 0; f < fragments; f++) {
            Mp4.put32(sidx, 24 + 12 * f, bodies.get(f).length);
            Mp4.put32(sidx, 28 + 12 * f, (long) perFragment * duration);
        }
        byte[] head = Mp4.concat(ftyp, moov, Mp4.box("sidx", sidx));
        initEnd = ftyp.length + moov.length - 1;
        indexEnd = head.length - 1;
        List<byte[]> all = new ArrayList<>();
        all.add(head);
        all.addAll(bodies);
        file = Mp4.concat(all.toArray(new byte[0][]));
    }

    public TrackIndex index() throws java.io.IOException {
        return TrackIndex.parse(Arrays.copyOf(file, (int) indexEnd + 1));
    }

    static byte[] ints(long... values) {
        byte[] b = new byte[values.length * 4];
        for (int i = 0; i < values.length; i++) {
            Mp4.put32(b, i * 4, values[i]);
        }
        return b;
    }
}

package app.castbridge.mp4;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Reads an ordinary MP4 the way a player does: every frame found through the index in the moov */
public final class Mp4Reader {
    private final byte[] mFile;
    private final Mp4.Box mMoov;

    public Mp4Reader(byte[] file) {
        mFile = file;
        List<Mp4.Box> top = Mp4.children(file, 0, file.length);
        List<String> types = new ArrayList<>();
        for (Mp4.Box b : top) {
            types.add(b.type);
        }
        assertEquals("index first, and nothing left over", Arrays.asList("ftyp", "moov", "mdat"), types);
        assertEquals(file.length, top.get(2).end());
        mMoov = top.get(1);
        assertTrue("no trace of fragments", Mp4.find(file, mMoov, "mvex") == null);
    }

    private Mp4.Box path(Mp4.Box from, String... types) {
        Mp4.Box box = from;
        for (String type : types) {
            box = Mp4.find(mFile, box, type);
            assertNotNull(type, box);
        }
        return box;
    }

    private int at(Mp4.Box box, int index) {
        return (int) Mp4.u32(mFile, box.contentStart() + index * 4);
    }

    private Mp4.Box trak(int number) {
        int n = 0;
        for (Mp4.Box b : Mp4.children(mFile, mMoov)) {
            if ("trak".equals(b.type) && ++n == number) {
                return b;
            }
        }
        throw new AssertionError("no track " + number);
    }

    /** {segment duration, media time} of the only edit */
    public long[] edit(int track) {
        Mp4.Box elst = path(trak(track), "edts", "elst");
        assertEquals(1, at(elst, 1));
        return new long[]{at(elst, 2), at(elst, 3)};
    }

    public List<FakeTrack.Sample> samples(int track) {
        Mp4.Box stbl = path(trak(track), "mdia", "minf", "stbl");
        Mp4.Box stsz = path(stbl, "stsz");
        Mp4.Box stco = path(stbl, "stco");
        Mp4.Box stsc = path(stbl, "stsc");
        Mp4.Box stts = path(stbl, "stts");
        Mp4.Box ctts = Mp4.find(mFile, stbl, "ctts");
        Mp4.Box stss = Mp4.find(mFile, stbl, "stss");
        int count = at(stsz, 2);
        int[] durations = runs(stts, count);
        int[] shifts = ctts != null ? runs(ctts, count) : new int[count];
        boolean[] sync = new boolean[count];
        Arrays.fill(sync, stss == null);
        for (int i = 0; stss != null && i < at(stss, 1); i++) {
            sync[at(stss, 2 + i) - 1] = true;
        }

        List<FakeTrack.Sample> out = new ArrayList<>();
        int entry = 0;
        long decode = 0;
        for (int chunk = 1; chunk <= at(stco, 1); chunk++) {
            if (entry + 1 < at(stsc, 1) && at(stsc, 2 + 3 * (entry + 1)) == chunk) {
                entry++;
            }
            int pos = at(stco, 1 + chunk);
            for (int i = 0; i < at(stsc, 3 + 3 * entry); i++) {
                int n = out.size();
                int size = at(stsz, 3 + n);
                out.add(new FakeTrack.Sample(Arrays.copyOfRange(mFile, pos, pos + size), decode, shifts[n], sync[n]));
                pos += size;
                decode += durations[n];
            }
        }
        assertEquals(count, out.size());
        return out;
    }

    private int[] runs(Mp4.Box box, int count) {
        int[] out = new int[count];
        int n = 0;
        for (int e = 0; e < at(box, 1); e++) {
            for (int i = 0; i < at(box, 2 + 2 * e); i++) {
                out[n++] = at(box, 3 + 2 * e);
            }
        }
        assertEquals(count, n);
        return out;
    }

    public static void assertSame(List<FakeTrack.Sample> expected, List<FakeTrack.Sample> actual) {
        assertEquals(expected.size(), actual.size());
        for (int i = 0; i < expected.size(); i++) {
            FakeTrack.Sample e = expected.get(i);
            FakeTrack.Sample a = actual.get(i);
            assertTrue("bytes of frame " + i, Arrays.equals(e.data, a.data));
            assertEquals("time of frame " + i, e.decode, a.decode);
            assertEquals("shift of frame " + i, e.shift, a.shift);
            assertEquals("keyframe " + i, e.sync, a.sync);
        }
    }
}

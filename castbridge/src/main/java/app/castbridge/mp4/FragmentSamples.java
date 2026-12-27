package app.castbridge.mp4;

import java.io.IOException;
import java.util.Arrays;

/**
 * The samples (frames) of one fragment: size, place, time. Read from its moof boxes only, a few KB, without the frames.
 */
public final class FragmentSamples {
    /** Reads bytes of the fragment; offset is relative to its first byte */
    public interface Reader {
        byte[] read(long offset, int length) throws IOException;
    }

    /** What a fragment may leave out (the source's trex) */
    public static final class Defaults {
        final long duration;
        final long size;
        final long flags;

        Defaults(long duration, long size, long flags) {
            this.duration = duration;
            this.size = size;
            this.flags = flags;
        }

        public static Defaults of(TrackIndex index) {
            byte[] moov = index.moov;
            Mp4.Box root = Mp4.boxAt(moov, 0, moov.length);
            Mp4.Box mvex = root != null ? Mp4.find(moov, root, "mvex") : null;
            Mp4.Box trex = mvex != null ? Mp4.find(moov, mvex, "trex") : null;
            if (trex == null) {
                return new Defaults(0, 0, 0);
            }
            int c = trex.contentStart();
            return new Defaults(Mp4.u32(moov, c + 12), Mp4.u32(moov, c + 16), Mp4.u32(moov, c + 20));
        }
    }

    private static final int MAX_MOOF = 4 * 1024 * 1024;
    private static final int MAX_SAMPLES = 1_000_000;
    private static final long NOT_SYNC = 0x10000;

    int count;
    int[] sizes = new int[256];
    /** From the fragment's first byte */
    int[] offsets = new int[256];
    int[] durations = new int[256];
    /** Presentation time minus decoding time */
    int[] shifts = new int[256];
    boolean[] sync = new boolean[256];
    /** Decoding time of the first sample, or -1 when the fragment does not say */
    long decodeTime = -1;
    private long mTotalDuration;

    private FragmentSamples() {
    }

    /**
     * @param guess bytes to ask for at first: enough for a usual moof, so that one request does
     */
    public static FragmentSamples read(Reader reader, TrackIndex.Fragment fragment, Defaults defaults, int guess) throws IOException {
        FragmentSamples out = new FragmentSamples();
        long size = fragment.size;
        long bufStart = 0;
        byte[] buf = new byte[0];
        long pos = 0;
        while (pos + 8 <= size) {
            int need = (int) Math.min(16, size - pos);
            if (pos < bufStart || pos + need > bufStart + buf.length) {
                buf = reader.read(pos, (int) Math.min(guess, size - pos));
                bufStart = pos;
            }
            int o = (int) (pos - bufStart);
            long boxSize = Mp4.u32(buf, o);
            String type = Mp4.type(buf, o + 4);
            int header = 8;
            if (boxSize == 1 && need == 16) {
                boxSize = Mp4.u64(buf, o + 8);
                header = 16;
            } else if (boxSize == 0) {
                boxSize = size - pos;
            }
            if (boxSize < header || pos + boxSize > size) {
                throw new IOException("Bad " + type + " in fragment " + fragment.index);
            }
            if ("moof".equals(type)) {
                if (boxSize > MAX_MOOF) {
                    throw new IOException("moof too big: " + boxSize);
                }
                if (o + boxSize > buf.length) {
                    // ... and the next box's header, so that skipping the mdat takes no other request
                    long until = Math.min(size, pos + boxSize + 16);
                    byte[] rest = reader.read(bufStart + buf.length, (int) (until - bufStart - buf.length));
                    buf = Mp4.concat(buf, rest);
                }
                out.addMoof(Arrays.copyOfRange(buf, o, o + (int) boxSize), pos, fragment, defaults);
            }
            pos += boxSize;
        }
        if (out.count == 0) {
            throw new IOException("No samples in fragment " + fragment.index);
        }
        out.trim();
        boolean anySync = false;
        for (boolean s : out.sync) {
            anySync |= s;
        }
        if (!anySync) {
            out.sync[0] = true; // a fragment starts where one can seek to
        }
        return out;
    }

    private void addMoof(byte[] b, long moofPos, TrackIndex.Fragment fragment, Defaults d) throws IOException {
        Mp4.Box root = Mp4.boxAt(b, 0, b.length);
        if (root == null) {
            throw new IOException("Bad moof");
        }
        try {
            for (Mp4.Box traf : Mp4.children(b, root)) {
                if ("traf".equals(traf.type)) {
                    addTraf(b, traf, moofPos, fragment, d);
                }
            }
        } catch (ArrayIndexOutOfBoundsException e) {
            throw new IOException("moof cut short in fragment " + fragment.index);
        }
    }

    private void addTraf(byte[] b, Mp4.Box traf, long moofPos, TrackIndex.Fragment fragment, Defaults d) throws IOException {
        Mp4.Box tfhd = Mp4.find(b, traf, "tfhd");
        if (tfhd == null) {
            throw new IOException("traf without tfhd");
        }
        int flags = Mp4.flags(b, tfhd);
        int o = tfhd.contentStart() + 8;
        long base = moofPos;
        if ((flags & 0x1) != 0) {
            base = Mp4.u64(b, o) - fragment.offset;
            o += 8;
        }
        if ((flags & 0x2) != 0) {
            o += 4; // sample description: the source has one
        }
        long duration = d.duration;
        long size = d.size;
        long sampleFlags = d.flags;
        if ((flags & 0x8) != 0) {
            duration = Mp4.u32(b, o);
            o += 4;
        }
        if ((flags & 0x10) != 0) {
            size = Mp4.u32(b, o);
            o += 4;
        }
        if ((flags & 0x20) != 0) {
            sampleFlags = Mp4.u32(b, o);
        }

        Mp4.Box tfdt = Mp4.find(b, traf, "tfdt");
        if (tfdt != null) {
            int c = tfdt.contentStart();
            long time = Mp4.version(b, tfdt) == 1 ? Mp4.u64(b, c + 4) : Mp4.u32(b, c + 4);
            if (count == 0) {
                decodeTime = time;
            } else if (decodeTime >= 0) {
                // A second moof in the same fragment: the last sample lasts until its start
                long fix = time - (decodeTime + mTotalDuration);
                if (durations[count - 1] + fix >= 0) {
                    durations[count - 1] += (int) fix;
                    mTotalDuration += fix;
                }
            }
        }

        long pos = base;
        for (Mp4.Box trun : Mp4.children(b, traf)) {
            if (!"trun".equals(trun.type)) {
                continue;
            }
            int tf = Mp4.flags(b, trun);
            int c = trun.contentStart() + 4;
            long n = Mp4.u32(b, c);
            c += 4;
            if (n + count > MAX_SAMPLES) {
                throw new IOException("Too many samples: " + n);
            }
            if ((tf & 0x1) != 0) {
                pos = base + (int) Mp4.u32(b, c);
                c += 4;
            }
            long firstFlags = -1;
            if ((tf & 0x4) != 0) {
                firstFlags = Mp4.u32(b, c);
                c += 4;
            }
            for (int i = 0; i < n; i++) {
                long sDuration = duration;
                long sSize = size;
                long sFlags = i == 0 && firstFlags >= 0 ? firstFlags : sampleFlags;
                int shift = 0;
                if ((tf & 0x100) != 0) {
                    sDuration = Mp4.u32(b, c);
                    c += 4;
                }
                if ((tf & 0x200) != 0) {
                    sSize = Mp4.u32(b, c);
                    c += 4;
                }
                if ((tf & 0x400) != 0) {
                    sFlags = Mp4.u32(b, c);
                    c += 4;
                }
                if ((tf & 0x800) != 0) {
                    shift = (int) Mp4.u32(b, c);
                    c += 4;
                }
                if (pos < 0 || pos + sSize > fragment.size || sSize > Integer.MAX_VALUE) {
                    throw new IOException("Sample outside fragment " + fragment.index);
                }
                add((int) sSize, (int) pos, (int) sDuration, shift, (sFlags & NOT_SYNC) == 0);
                pos += sSize;
            }
        }
    }

    private void add(int size, int offset, int duration, int shift, boolean isSync) {
        if (count == sizes.length) {
            resize(count * 2);
        }
        sizes[count] = size;
        offsets[count] = offset;
        durations[count] = duration;
        shifts[count] = shift;
        sync[count] = isSync;
        count++;
        mTotalDuration += duration;
    }

    private void trim() {
        resize(count);
    }

    private void resize(int n) {
        sizes = Arrays.copyOf(sizes, n);
        offsets = Arrays.copyOf(offsets, n);
        durations = Arrays.copyOf(durations, n);
        shifts = Arrays.copyOf(shifts, n);
        sync = Arrays.copyOf(sync, n);
    }

    public int count() {
        return count;
    }
}

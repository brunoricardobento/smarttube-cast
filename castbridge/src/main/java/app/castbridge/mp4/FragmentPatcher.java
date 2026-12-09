package app.castbridge.mp4;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The few bytes to change in a downloaded fragment so it fits in the combined file: the track ID in each tfhd,
 * the moof sequence numbers, an absolute base_data_offset if the source uses one, and segment-level boxes
 * (styp, sidx, ...) turned into "free". Never changes a size.
 */
public final class FragmentPatcher {
    /** Bytes to write over the fragment at an offset relative to its first byte */
    public static final class Patch {
        public final long offset;
        public final byte[] bytes;

        Patch(long offset, byte[] bytes) {
            this.offset = offset;
            this.bytes = bytes;
        }
    }

    private static final int TFHD_BASE_DATA_OFFSET_PRESENT = 0x000001;

    private FragmentPatcher() {
    }

    /**
     * @param file      the raw fragment, exactly {@code length} bytes
     * @param srcOffset where the fragment was in its source file
     * @param outOffset where it goes in the combined file
     */
    public static List<Patch> compute(RandomAccessFile file, long length, int trackId, long firstSequence,
                                      long srcOffset, long outOffset) throws IOException {
        List<Patch> patches = new ArrayList<>();
        long pos = 0;
        long sequence = firstSequence;
        byte[] head = new byte[16];

        while (pos + 8 <= length) {
            file.seek(pos);
            file.readFully(head, 0, 8);
            long size = Mp4.u32(head, 0);
            String type = Mp4.type(head, 4);
            int headerSize = 8;
            if (size == 1) {
                file.readFully(head, 8, 8);
                size = Mp4.u64(head, 8);
                headerSize = 16;
            } else if (size == 0) {
                size = length - pos;
            }
            if (size < headerSize || pos + size > length) {
                break;
            }

            if ("moof".equals(type)) {
                if (size > 4 * 1024 * 1024) {
                    throw new IOException("moof too big: " + size);
                }
                byte[] moof = new byte[(int) size];
                file.seek(pos);
                file.readFully(moof);
                patchMoof(moof, pos, trackId, sequence++, srcOffset, outOffset, patches);
            } else if ("styp".equals(type) || "sidx".equals(type) || "ssix".equals(type) || "prft".equals(type) || "emsg".equals(type)) {
                patches.add(new Patch(pos + 4, Mp4.fourcc("free")));
            }

            pos += size;
        }

        return Collections.unmodifiableList(patches);
    }

    private static void patchMoof(byte[] moof, long moofPos, int trackId, long sequence, long srcOffset, long outOffset,
                                  List<Patch> patches) {
        Mp4.Box root = Mp4.boxAt(moof, 0, moof.length);
        if (root == null) {
            return;
        }
        for (Mp4.Box child : Mp4.children(moof, root)) {
            if ("mfhd".equals(child.type)) {
                byte[] seq = new byte[4];
                Mp4.put32(seq, 0, sequence);
                patches.add(new Patch(moofPos + child.contentStart() + 4, seq));
            } else if ("traf".equals(child.type)) {
                Mp4.Box tfhd = Mp4.find(moof, child, "tfhd");
                if (tfhd == null) {
                    continue;
                }
                int c = tfhd.contentStart();
                byte[] id = new byte[4];
                Mp4.put32(id, 0, trackId);
                patches.add(new Patch(moofPos + c + 4, id));

                int flags = Mp4.flags(moof, tfhd);
                if ((flags & TFHD_BASE_DATA_OFFSET_PRESENT) != 0) {
                    long base = Mp4.u64(moof, c + 8);
                    byte[] newBase = new byte[8];
                    Mp4.put64(newBase, 0, base - srcOffset + outOffset);
                    patches.add(new Patch(moofPos + c + 8, newBase));
                }
            }
        }
    }

    /** Writes the patches that overlap [fragPos, fragPos + len) into buf (which holds those bytes at bufOffset) */
    public static void apply(List<Patch> patches, long fragPos, byte[] buf, int bufOffset, int len) {
        long end = fragPos + len;
        for (Patch p : patches) {
            long pEnd = p.offset + p.bytes.length;
            if (pEnd <= fragPos || p.offset >= end) {
                continue;
            }
            long from = Math.max(p.offset, fragPos);
            long to = Math.min(pEnd, end);
            System.arraycopy(p.bytes, (int) (from - p.offset), buf, bufOffset + (int) (from - fragPos), (int) (to - from));
        }
    }
}

package app.castbridge.mp4;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

/**
 * Minimal ISO-BMFF (MP4) box helpers on byte arrays. Big-endian throughout.
 */
public final class Mp4 {
    private static final Charset ASCII = Charset.forName("US-ASCII");

    private Mp4() {
    }

    /** A box inside a byte array */
    public static final class Box {
        public final String type;
        /** Offset of the box's first byte (its size field) */
        public final int offset;
        public final int size;
        public final int headerSize;

        Box(String type, int offset, int size, int headerSize) {
            this.type = type;
            this.offset = offset;
            this.size = size;
            this.headerSize = headerSize;
        }

        public int contentStart() {
            return offset + headerSize;
        }

        public int end() {
            return offset + size;
        }
    }

    public static long u32(byte[] b, int o) {
        return ((b[o] & 0xFFL) << 24) | ((b[o + 1] & 0xFFL) << 16) | ((b[o + 2] & 0xFFL) << 8) | (b[o + 3] & 0xFFL);
    }

    public static long u64(byte[] b, int o) {
        return (u32(b, o) << 32) | u32(b, o + 4);
    }

    public static int u16(byte[] b, int o) {
        return ((b[o] & 0xFF) << 8) | (b[o + 1] & 0xFF);
    }

    public static void put32(byte[] b, int o, long v) {
        b[o] = (byte) (v >>> 24);
        b[o + 1] = (byte) (v >>> 16);
        b[o + 2] = (byte) (v >>> 8);
        b[o + 3] = (byte) v;
    }

    public static void put64(byte[] b, int o, long v) {
        put32(b, o, v >>> 32);
        put32(b, o + 4, v);
    }

    public static String type(byte[] b, int o) {
        return new String(b, o, 4, ASCII);
    }

    public static byte[] fourcc(String type) {
        return type.getBytes(ASCII);
    }

    /** Reads the box header at offset; null when it does not fit in [offset, limit) */
    public static Box boxAt(byte[] b, int offset, int limit) {
        if (offset + 8 > limit) {
            return null;
        }
        long size = u32(b, offset);
        String type = type(b, offset + 4);
        int header = 8;
        if (size == 1) {
            if (offset + 16 > limit) {
                return null;
            }
            size = u64(b, offset + 8);
            header = 16;
        } else if (size == 0) {
            size = limit - offset;
        }
        if (size < header || offset + size > limit) {
            return null;
        }
        return new Box(type, offset, (int) size, header);
    }

    /** Boxes one after another in [start, end) */
    public static List<Box> children(byte[] b, int start, int end) {
        List<Box> result = new ArrayList<>();
        int pos = start;
        while (pos < end) {
            Box box = boxAt(b, pos, end);
            if (box == null) {
                break;
            }
            result.add(box);
            pos = box.end();
        }
        return result;
    }

    public static List<Box> children(byte[] b, Box parent) {
        return children(b, parent.contentStart(), parent.end());
    }

    public static Box find(byte[] b, int start, int end, String type) {
        for (Box box : children(b, start, end)) {
            if (box.type.equals(type)) {
                return box;
            }
        }
        return null;
    }

    public static Box find(byte[] b, Box parent, String type) {
        return find(b, parent.contentStart(), parent.end(), type);
    }

    public static byte[] copy(byte[] b, Box box) {
        byte[] out = new byte[box.size];
        System.arraycopy(b, box.offset, out, 0, box.size);
        return out;
    }

    /** Builds a box from a type and its content */
    public static byte[] box(String type, byte[]... parts) {
        int len = 8;
        for (byte[] p : parts) {
            len += p.length;
        }
        byte[] out = new byte[len];
        put32(out, 0, len);
        System.arraycopy(fourcc(type), 0, out, 4, 4);
        int pos = 8;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, pos, p.length);
            pos += p.length;
        }
        return out;
    }

    public static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) {
            try {
                out.write(p);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
        return out.toByteArray();
    }

    /** Version byte of a full box */
    public static int version(byte[] b, Box box) {
        return b[box.contentStart()] & 0xFF;
    }

    /** 24-bit flags of a full box */
    public static int flags(byte[] b, Box box) {
        int o = box.contentStart();
        return ((b[o + 1] & 0xFF) << 16) | ((b[o + 2] & 0xFF) << 8) | (b[o + 3] & 0xFF);
    }
}

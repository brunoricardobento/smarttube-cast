package app.castbridge.dlna;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;

import app.castbridge.server.HttpLog;

/**
 * What happened between the phone and a TV (DLNA, or a Chromecast's start), for the diagnostic the user can copy: what the phone asked the TV,
 * the states it went through, and what the TV downloaded. One section per video sent, the last few kept, so two tries
 * can be compared. No addresses or tokens. Any thread.
 */
public final class DlnaLog implements HttpLog {
    static final int MAX_SECTIONS = 4;
    /** The start of a section tells the most, then the end: what is between is dropped */
    static final int KEEP_FIRST = 60;
    static final int KEEP_LAST = 60;

    private static final class Entry implements Line {
        final String text;
        final long atMs;
        volatile String result;

        Entry(String text, long atMs) {
            this.text = text;
            this.atMs = atMs;
        }

        @Override
        public void result(String text) {
            result = text;
        }
    }

    private static final class Section {
        final String title;
        final long startNs = System.nanoTime();
        final List<Entry> first = new ArrayList<>();
        final Deque<Entry> last = new ArrayDeque<>();
        int dropped;

        Section(String title) {
            this.title = title;
        }

        Entry add(String text) {
            Entry e = new Entry(text, (System.nanoTime() - startNs) / 1_000_000);
            if (first.size() < KEEP_FIRST) {
                first.add(e);
            } else {
                last.add(e);
                if (last.size() > KEEP_LAST) {
                    last.poll();
                    dropped++;
                }
            }
            return e;
        }
    }

    private final Deque<Section> mSections = new ArrayDeque<>();
    private final String mKind;
    private String mDevice = "";
    private String mTakes = "";

    public DlnaLog() {
        this("DLNA");
    }

    /** kind: what the report is about, its first word */
    public DlnaLog(String kind) {
        mKind = kind;
    }

    /** The TV in use */
    public synchronized void device(String name) {
        mDevice = name;
        mTakes = "";
    }

    /** The video types it says it takes */
    public synchronized void takes(String types) {
        mTakes = types;
    }

    /** Another video (or the same one again) is being sent */
    public synchronized void start(String title) {
        mSections.add(new Section(title));
        if (mSections.size() > MAX_SECTIONS) {
            mSections.poll();
        }
    }

    public void add(String text) {
        entry(text);
    }

    /** A line whose result comes later */
    public Line begin(String text) {
        return entry(text);
    }

    @Override
    public Line request(String text) {
        // Which program a Chromecast uses is known, and long
        int agent = "DLNA".equals(mKind) ? -1 : text.indexOf(" user-agent=");
        return entry("TV > " + (agent > 0 ? text.substring(0, agent) : text));
    }

    private synchronized Entry entry(String text) {
        if (mSections.isEmpty()) {
            mSections.add(new Section("connect"));
        }
        return mSections.getLast().add(text);
    }

    public synchronized boolean isEmpty() {
        return mSections.isEmpty();
    }

    public synchronized String text() {
        StringBuilder sb = new StringBuilder();
        sb.append(mKind).append(": ").append(mDevice).append('\n');
        if (!mTakes.isEmpty()) {
            sb.append("Takes: ").append(mTakes).append('\n');
        }
        for (Section s : mSections) {
            sb.append("\n== ").append(s.title).append(" ==\n");
            for (Entry e : s.first) {
                line(sb, e);
            }
            if (s.dropped > 0) {
                sb.append("... ").append(s.dropped).append(" lines ...\n");
            }
            for (Entry e : s.last) {
                line(sb, e);
            }
        }
        return sb.toString();
    }

    private static void line(StringBuilder sb, Entry e) {
        sb.append(String.format(Locale.ROOT, "%.1fs ", e.atMs / 1000.0)).append(e.text);
        String result = e.result;
        if (result != null) {
            sb.append(" -> ").append(result);
        }
        sb.append('\n');
    }
}

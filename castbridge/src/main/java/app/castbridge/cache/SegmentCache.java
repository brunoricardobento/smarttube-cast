package app.castbridge.cache;

import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

import app.castbridge.net.Fetcher;

/**
 * Temporary on-disk cache of one video's segments, downloaded ahead of what the TV is reading.
 * <ul>
 *     <li>A read that needs a segment not yet here jumps the queue and waits for it.</li>
 *     <li>After each read, the segments of every source up to {@link #mAheadSec} past that point are queued, in time order.</li>
 *     <li>Over {@link #mMaxBytes}, the segments farthest behind what is being read go first.</li>
 *     <li>{@link #close()} stops the downloads and deletes the folder: call it when the video changes or casting stops.</li>
 * </ul>
 */
public final class SegmentCache {
    private static final String TAG = "CastBridge.Cache";
    private static final int DOWNLOAD_THREADS = 2;
    private static final int MAX_ATTEMPTS = 4;
    private static final long READ_WAIT_MS = 60_000;

    private enum State {QUEUED, DOWNLOADING, DONE, FAILED}

    private static final class Entry {
        final Segment segment;
        State state;
        File file;
        IOException error;
        /** Smaller runs first */
        long priority;
        long order;

        Entry(Segment segment) {
            this.segment = segment;
        }
    }

    private final File mDir;
    private final Fetcher mFetcher;
    private final Map<String, String> mHeaders;
    private final Map<String, String> mUrls;
    private final Map<String, List<Segment>> mSegments;
    private final Map<String, Entry> mEntries = new HashMap<>();
    private final PriorityBlockingQueue<Entry> mQueue = new PriorityBlockingQueue<>(64, (a, b) -> {
        int c = Long.compare(a.priority, b.priority);
        return c != 0 ? c : Long.compare(a.order, b.order);
    });
    private final ExecutorService mExecutor;
    private final AtomicLong mOrder = new AtomicLong();
    /** Every byte downloaded so far (to show the download speed) */
    private final AtomicLong mDownloadedBytes = new AtomicLong();
    private final double mAheadSec;
    private final long mMaxBytes;
    /** While the video starts on the TV: less than {@link #mAheadSec}; 0 = no longer starting */
    private volatile double mStartAheadSec;
    private volatile boolean mClosed;
    private volatile double mPlayheadSec;
    /**
     * Download speed cap in bytes per second (0 = none). Full-speed bursts on the phone's Wi-Fi leave little airtime
     * for serving the TV, which then stalls: once enough is ready, download steadily instead.
     */
    private volatile long mRateLimit;
    /** Less than {@link #LOW_BUFFER_SEC} ready ahead (start, after a seek): no cap */
    private volatile boolean mLowBuffer = true;
    private static final double LOW_BUFFER_SEC = 20;
    private final Object mThrottleLock = new Object();
    private long mThrottleNextNs;
    private long mCachedBytes;

    /**
     * @param urls     source name -> URL
     * @param segments source name -> its segments in order
     */
    public SegmentCache(File dir, Fetcher fetcher, Map<String, String> headers, Map<String, String> urls,
                        Map<String, List<Segment>> segments, double aheadSec, long maxBytes) {
        mDir = dir;
        mFetcher = fetcher;
        mHeaders = headers;
        mUrls = urls;
        mSegments = segments;
        mAheadSec = aheadSec;
        mMaxBytes = maxBytes;
        deleteRecursive(dir);
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        mExecutor = Executors.newFixedThreadPool(DOWNLOAD_THREADS, r -> {
            Thread t = new Thread(r, "CastBridge-download");
            t.setDaemon(true);
            return t;
        });
        for (int i = 0; i < DOWNLOAD_THREADS; i++) {
            mExecutor.execute(this::downloadLoop);
        }
    }

    /**
     * Until {@link #started()}, downloads only this far ahead. The phone receives from YouTube and sends to the TV over
     * the same Wi-Fi: a TV that is filling its buffer should not share it with a minute and a half of video.
     */
    public void starting(double aheadSec) {
        mStartAheadSec = aheadSec;
    }

    /** The TV plays: goes on downloading as far ahead as usual */
    public void started() {
        if (mStartAheadSec > 0) {
            mStartAheadSec = 0;
            onRead(mPlayheadSec);
        }
    }

    /** Queues the first seconds of every source, so the TV does not wait at the start */
    public void prefetchFrom(double timeSec) {
        onRead(timeSec);
    }

    /**
     * Blocks until the segment is on disk and returns its file. Also moves the playhead there and queues what follows.
     */
    public File get(Segment segment) throws IOException, InterruptedException {
        return get(segment, segment.timeSec);
    }

    /** The same, when what is read plays at timeSec (a point inside the segment) */
    public File get(Segment segment, double timeSec) throws IOException, InterruptedException {
        Entry entry;
        synchronized (this) {
            checkOpen();
            entry = mEntries.get(segment.key());
            if (entry == null || entry.state == State.FAILED) {
                entry = new Entry(segment);
                mEntries.put(segment.key(), entry);
                enqueue(entry, -1);
            } else if (entry.state == State.QUEUED) {
                // Re-queue in front
                mQueue.remove(entry);
                enqueue(entry, -1);
            }
        }

        onRead(timeSec);

        long deadline = System.currentTimeMillis() + READ_WAIT_MS;
        synchronized (this) {
            while (entry.state != State.DONE) {
                checkOpen();
                if (entry.state == State.FAILED) {
                    throw entry.error != null ? entry.error : new IOException("Download failed");
                }
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) {
                    throw new InterruptedIOException("Timed out waiting for " + segment.key());
                }
                wait(left);
            }
            return entry.file;
        }
    }

    public synchronized boolean isCached(Segment segment) {
        Entry e = mEntries.get(segment.key());
        return e != null && e.state == State.DONE;
    }

    public double getPlayheadSec() {
        return mPlayheadSec;
    }

    /** Caps the download speed once enough is ready ahead (0 = no cap) */
    public void setRateLimit(long bytesPerSec) {
        mRateLimit = bytesPerSec;
    }

    private void updateLowBuffer() {
        mLowBuffer = bufferedAheadSec() < LOW_BUFFER_SEC;
    }

    /** Sleeps so that all download threads together stay under the cap */
    private void throttle(int bytes) throws InterruptedIOException {
        long limit = mRateLimit;
        if (limit <= 0 || mLowBuffer) {
            return;
        }
        long sleepNs;
        synchronized (mThrottleLock) {
            long now = System.nanoTime();
            mThrottleNextNs = Math.max(mThrottleNextNs, now) + bytes * 1_000_000_000L / limit;
            sleepNs = mThrottleNextNs - now;
        }
        if (sleepNs > 1_000_000) {
            try {
                Thread.sleep(sleepNs / 1_000_000);
            } catch (InterruptedException e) {
                throw new InterruptedIOException("closed");
            }
        }
    }

    public long getDownloadedBytes() {
        return mDownloadedBytes.get();
    }

    /** How far past what the TV last read every track is already downloaded, in seconds */
    public synchronized double bufferedAheadSec() {
        double playhead = mPlayheadSec;
        double ahead = Double.MAX_VALUE;
        for (List<Segment> segments : mSegments.values()) {
            double end = playhead;
            for (Segment s : segments) {
                if (s.endSec <= playhead) {
                    continue;
                }
                Entry e = mEntries.get(s.key());
                if (e == null || e.state != State.DONE) {
                    break;
                }
                end = s.endSec;
            }
            ahead = Math.min(ahead, end - playhead);
        }
        return ahead == Double.MAX_VALUE ? 0 : Math.max(0, ahead);
    }

    /** Stops the downloads and deletes every cached file */
    public void close() {
        synchronized (this) {
            mClosed = true;
            mQueue.clear();
            notifyAll();
        }
        mExecutor.shutdownNow();
        deleteRecursive(mDir);
    }

    private void onRead(double timeSec) {
        mPlayheadSec = timeSec;
        synchronized (this) {
            if (mClosed) {
                return;
            }
            // After a seek, drop prefetches that are now behind (reads that wait have priority < 0 and stay)
            List<Entry> stale = new ArrayList<>();
            for (Entry e : mQueue) {
                if (e.priority >= 0 && e.segment.endSec < timeSec) {
                    stale.add(e);
                }
            }
            for (Entry e : stale) {
                mQueue.remove(e);
                mEntries.remove(e.segment.key());
            }
            // Queue everything in [timeSec, timeSec + ahead], by time across sources
            double aheadSec = mStartAheadSec > 0 ? Math.min(mStartAheadSec, mAheadSec) : mAheadSec;
            for (Map.Entry<String, List<Segment>> source : mSegments.entrySet()) {
                for (Segment s : source.getValue()) {
                    if (s.endSec <= timeSec) {
                        continue;
                    }
                    if (s.timeSec > timeSec + aheadSec) {
                        break;
                    }
                    Entry e = mEntries.get(s.key());
                    if (e == null || e.state == State.FAILED) {
                        e = new Entry(s);
                        mEntries.put(s.key(), e);
                        enqueue(e, (long) (s.timeSec * 1000));
                    }
                }
            }
            updateLowBuffer();
        }
    }

    private void enqueue(Entry entry, long priority) {
        entry.state = State.QUEUED;
        entry.priority = priority;
        entry.order = mOrder.incrementAndGet();
        mQueue.add(entry);
    }

    private void downloadLoop() {
        while (!mClosed) {
            Entry entry;
            try {
                entry = mQueue.take();
            } catch (InterruptedException e) {
                return;
            }
            synchronized (this) {
                if (mClosed) {
                    return;
                }
                if (entry.state != State.QUEUED || mEntries.get(entry.segment.key()) != entry) {
                    continue;
                }
                entry.state = State.DOWNLOADING;
            }

            File file = new File(mDir, entry.segment.key() + ".bin");
            IOException error = null;
            for (int attempt = 1; attempt <= MAX_ATTEMPTS && !mClosed; attempt++) {
                try {
                    download(entry.segment, file);
                    error = null;
                    break;
                } catch (IOException e) {
                    error = e;
                    Log.w(TAG, "Download " + entry.segment.key() + " attempt " + attempt + " failed: " + e.getMessage());
                    try {
                        Thread.sleep(500L * attempt);
                    } catch (InterruptedException ie) {
                        return;
                    }
                }
            }

            synchronized (this) {
                if (mClosed) {
                    //noinspection ResultOfMethodCallIgnored
                    file.delete();
                    return;
                }
                if (error == null) {
                    entry.file = file;
                    entry.state = State.DONE;
                    mCachedBytes += entry.segment.length();
                    evictIfNeeded();
                    updateLowBuffer();
                } else {
                    entry.error = error;
                    entry.state = State.FAILED;
                }
                notifyAll();
            }
        }
    }

    private void download(Segment segment, File file) throws IOException {
        File tmp = new File(file.getPath() + ".part");
        String url = mUrls.get(segment.source);
        Fetcher.Response response = mFetcher.open(url, segment.start, segment.end - 1, mHeaders);
        long written = 0;
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            InputStream in = response.body;
            byte[] buf = new byte[64 * 1024];
            long want = segment.length();
            while (written < want) {
                if (mClosed) {
                    throw new InterruptedIOException("closed");
                }
                int n = in.read(buf, 0, (int) Math.min(buf.length, want - written));
                if (n < 0) {
                    break;
                }
                out.write(buf, 0, n);
                written += n;
                mDownloadedBytes.addAndGet(n);
                throttle(n);
            }
        } finally {
            response.close();
        }
        if (written != segment.length()) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("Short read for " + segment.key() + ": " + written + " of " + segment.length());
        }
        if (!tmp.renameTo(file)) {
            throw new IOException("Cannot rename " + tmp);
        }
    }

    /** Must hold the lock */
    private void evictIfNeeded() {
        if (mCachedBytes <= mMaxBytes) {
            return;
        }
        double playhead = mPlayheadSec;
        List<Entry> done = new ArrayList<>();
        for (Entry e : mEntries.values()) {
            if (e.state == State.DONE) {
                done.add(e);
            }
        }
        // Farthest behind the playhead first, then farthest ahead
        java.util.Collections.sort(done, (a, b) -> Double.compare(distance(b.segment, playhead), distance(a.segment, playhead)));
        for (Entry e : done) {
            if (mCachedBytes <= mMaxBytes * 0.8) {
                break;
            }
            // Keep what is being played now
            if (e.segment.timeSec <= playhead && e.segment.endSec >= playhead) {
                continue;
            }
            //noinspection ResultOfMethodCallIgnored
            e.file.delete();
            mEntries.remove(e.segment.key());
            mCachedBytes -= e.segment.length();
        }
    }

    private static double distance(Segment s, double playhead) {
        if (s.endSec < playhead) {
            return (playhead - s.endSec) * 4; // behind counts more: it is less likely to be read again
        }
        return Math.max(0, s.timeSec - playhead);
    }

    private void checkOpen() throws IOException {
        if (mClosed) {
            throw new InterruptedIOException("Cache closed");
        }
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) {
            return;
        }
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) {
                deleteRecursive(c);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}

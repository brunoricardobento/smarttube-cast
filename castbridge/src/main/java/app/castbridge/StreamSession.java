package app.castbridge;

import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

import app.castbridge.cache.Segment;
import app.castbridge.cache.SegmentCache;
import app.castbridge.mp4.IndexedLayout;
import app.castbridge.mp4.MuxLayout;
import app.castbridge.mp4.TrackIndex;
import app.castbridge.net.Fetcher;
import app.castbridge.server.LocalHttpServer;
import app.castbridge.server.PieceResource;

/**
 * One video being cast: its cache, and the paths it has on the local server. {@link #close()} deletes both.
 */
public final class StreamSession {
    private static final String TAG = "CastBridge.Session";
    /** Download this far ahead of what the TV reads */
    private static final double AHEAD_SEC = 90;
    /** The same until a Chromecast plays: it asks for about three pieces of 5 s before it starts */
    private static final double START_AHEAD_SEC = 12;
    private static final long MAX_CACHE_BYTES = 400L * 1024 * 1024;
    /** Block size for the single-file fallback */
    private static final long PROGRESSIVE_BLOCK = 2L * 1024 * 1024;
    /** Block size for a WebM (VP9) video track served as it is: big streams (4K) */
    private static final long WEBM_BLOCK = 4L * 1024 * 1024;

    public enum Mode {
        /** Video and sound joined into one fragmented MP4 */
        MUXED_MP4,
        /** Video and sound joined into one ordinary MP4 with a full index at the start, for DLNA TVs */
        INDEXED_MP4,
        /** Both tracks as they are, plus a DASH manifest */
        DASH
    }

    private final LocalHttpServer mServer;
    private final String mPrefix;
    private final SegmentCache mCache;
    private final String mUrl;
    private final String mContentType;
    private final long mDurationMs;
    /** How it was prepared, for the diagnostic, or null */
    private String mNote;

    private StreamSession(LocalHttpServer server, String prefix, SegmentCache cache, String url, String contentType, long durationMs) {
        mServer = server;
        mPrefix = prefix;
        mCache = cache;
        mUrl = url;
        mContentType = contentType;
        mDurationMs = durationMs;
    }

    /** Serves something else with this video (e.g. a subtitle track) and returns its address */
    public String serve(String name, app.castbridge.server.MediaResource resource) {
        mServer.register(mPrefix + name, resource);
        return mUrl.substring(0, mUrl.lastIndexOf('/') + 1) + name;
    }

    /**
     * DLNA: serves the main file again under the MIME type the TV takes, with extra headers (e.g. its subtitles).
     * The bytes stay the same.
     */
    public String serveMainAs(String contentType, java.util.Map<String, String> headers) {
        String path = mPrefix + mUrl.substring(mUrl.lastIndexOf('/') + 1);
        app.castbridge.server.MediaResource main = mServer.get(path);
        if (main != null) {
            mServer.register(path, new app.castbridge.server.RenamedResource(main, contentType, headers));
        }
        return mUrl;
    }

    /** The address the TV opens */
    public String getUrl() {
        return mUrl;
    }

    public String getNote() {
        return mNote;
    }

    public String getContentType() {
        return mContentType;
    }

    public long getDurationMs() {
        return mDurationMs;
    }

    /** Download speed and what is ready ahead of the TV */
    public static final class Stats {
        public final double bytesPerSec;
        public final double aheadSec;

        Stats(double bytesPerSec, double aheadSec) {
            this.bytesPerSec = bytesPerSec;
            this.aheadSec = aheadSec;
        }
    }

    private long mStatsBytes = -1;
    private long mStatsTimeMs;
    private double mRate;

    /** Call about once a second: the speed is averaged over the last few calls */
    public synchronized Stats stats() {
        long now = android.os.SystemClock.elapsedRealtime();
        long bytes = mCache.getDownloadedBytes();
        if (mStatsBytes >= 0 && now > mStatsTimeMs) {
            double rate = (bytes - mStatsBytes) * 1000.0 / (now - mStatsTimeMs);
            mRate = mRate == 0 ? rate : mRate * 0.7 + rate * 0.3;
        }
        mStatsBytes = bytes;
        mStatsTimeMs = now;
        return new Stats(mRate, mCache.bufferedAheadSec());
    }

    /** The TV plays it: downloads as far ahead as usual from now on */
    public void started() {
        mCache.started();
    }

    public long getDownloadedBytes() {
        return mCache.getDownloadedBytes();
    }

    public void close() {
        mServer.unregisterPrefix(mPrefix);
        mCache.close();
    }

    /**
     * Downloads the headers of the chosen streams, plans the output and registers it on the server.
     * Network: runs on a background thread.
     */
    public static StreamSession open(MediaSpec spec, Mode mode, Fetcher fetcher, LocalHttpServer server,
                                     File cacheRoot, String hostAddress, FragmentHeaders.Cancel cancel) throws IOException {
        String token = randomToken();
        String prefix = "/" + token + "/";
        String base = "http://" + hostAddress + ":" + server.getPort() + prefix;
        File dir = new File(cacheRoot, token);
        double startSec = spec.startPositionMs / 1000.0;

        StreamPicker.Selection sel = spec.streams;

        if (sel.isAdaptive() && sel.video.isWebm()) {
            return openWebmDash(spec, sel, fetcher, server, prefix, base, dir, startSec);
        }

        if (sel.isAdaptive()) {
            // Both at the same time, so that a Chromecast starts sooner
            FutureTask<TrackIndex> audioIndex = null;
            if (mode != Mode.INDEXED_MP4) {
                audioIndex = new FutureTask<>(() -> readIndex(fetcher, sel.audio, spec.headers));
                Thread t = new Thread(audioIndex, "CastBridge-index");
                t.setDaemon(true);
                t.start();
            }
            TrackIndex video = readIndex(fetcher, sel.video, spec.headers);
            TrackIndex audio = audioIndex != null ? await(audioIndex) : readIndex(fetcher, sel.audio, spec.headers);
            long durationMs = spec.durationMs > 0 ? spec.durationMs : Math.max(video.durationUs(), audio.durationUs()) / 1000;

            Map<String, String> urls = new HashMap<>();
            urls.put("v", sel.video.url);
            urls.put("a", sel.audio.url);
            Map<String, List<Segment>> segments = new LinkedHashMap<>();
            segments.put("v", segmentsOf("v", video));
            segments.put("a", segmentsOf("a", audio));

            SegmentCache cache = new SegmentCache(dir, fetcher, spec.headers, urls, segments,
                    aheadSec(video.totalLength + audio.totalLength, durationMs), MAX_CACHE_BYTES);

            try {
                StreamSession session;
                if (mode == Mode.DASH) {
                    server.register(prefix + "v.mp4", rawTrack(cache, video, segments.get("v"), "video/mp4"));
                    server.register(prefix + "a.mp4", rawTrack(cache, audio, segments.get("a"), "audio/mp4"));
                    String mpd = DashManifest.build(sel.video, video, "v.mp4", sel.audio, audio, "a.mp4", durationMs);
                    server.register(prefix + "manifest.mpd", PieceResource.ofText(mpd, "application/dash+xml"));
                    session = new StreamSession(server, prefix, cache, base + "manifest.mpd", "application/dash+xml", durationMs);
                } else if (mode == Mode.INDEXED_MP4) {
                    FragmentHeaders read = FragmentHeaders.read(fetcher, spec.headers, video, sel.video.url, audio, sel.audio.url, cancel);
                    IndexedLayout layout = IndexedLayout.build(video, read.video, audio, read.audio);
                    PieceResource.Builder b = new PieceResource.Builder().bytes(layout.header);
                    for (IndexedLayout.Part p : layout.parts) {
                        Segment s = segments.get(p.trackId == IndexedLayout.VIDEO_TRACK_ID ? "v" : "a").get(p.fragment);
                        b.part(cache, s, p.offset, p.length, p.timeSec);
                    }
                    if (b.length() != layout.totalLength) {
                        throw new IllegalStateException("Layout length mismatch: " + b.length() + " != " + layout.totalLength);
                    }
                    server.register(prefix + "video.mp4", b.build("video/mp4"));
                    session = new StreamSession(server, prefix, cache, base + "video.mp4", "video/mp4", durationMs);
                    session.mNote = read.note + ", index " + layout.header.length / 1024 + " KB";
                } else {
                    MuxLayout layout = MuxLayout.build(video, audio, durationMs);
                    PieceResource.Builder b = new PieceResource.Builder().bytes(layout.header);
                    for (MuxLayout.OutFragment f : layout.fragments) {
                        boolean isVideo = f.trackId == MuxLayout.VIDEO_TRACK_ID;
                        Segment s = segments.get(isVideo ? "v" : "a").get(f.source.index);
                        b.segment(cache, s, new PieceResource.PatchSpec(f.trackId, f.firstSequence(), f.source.offset, f.outOffset));
                    }
                    if (b.length() != layout.totalLength) {
                        throw new IllegalStateException("Layout length mismatch: " + b.length() + " != " + layout.totalLength);
                    }
                    server.register(prefix + "video.mp4", b.build("video/mp4"));
                    session = new StreamSession(server, prefix, cache, base + "video.mp4", "video/mp4", durationMs);
                }
                cache.setRateLimit(rateLimit(sel));
                if (mode != Mode.INDEXED_MP4) {
                    cache.starting(START_AHEAD_SEC); // until started()
                }
                cache.prefetchFrom(startSec);
                Log.d(TAG, "Adaptive " + mode + ": " + sel + " -> " + session.getUrl());
                return session;
            } catch (IOException | RuntimeException e) {
                server.unregisterPrefix(prefix);
                cache.close();
                throw e;
            }
        }

        if (sel.progressive != null) {
            long length = sel.progressive.contentLength;
            if (length <= 0) {
                length = probeLength(fetcher, sel.progressive.url, spec.headers);
            }
            long durationMs = spec.durationMs > 0 ? spec.durationMs : sel.progressive.approxDurationMs;
            double totalSec = durationMs > 0 ? durationMs / 1000.0 : 3600;

            List<Segment> blocks = new ArrayList<>();
            int i = 0;
            for (long pos = 0; pos < length; pos += PROGRESSIVE_BLOCK, i++) {
                long end = Math.min(length, pos + PROGRESSIVE_BLOCK);
                blocks.add(new Segment("p", i, pos, end, totalSec * pos / length, totalSec * end / length));
            }
            Map<String, String> urls = new HashMap<>();
            urls.put("p", sel.progressive.url);
            Map<String, List<Segment>> segments = new LinkedHashMap<>();
            segments.put("p", blocks);
            SegmentCache cache = new SegmentCache(dir, fetcher, spec.headers, urls, segments, AHEAD_SEC, MAX_CACHE_BYTES);

            PieceResource.Builder b = new PieceResource.Builder();
            for (Segment s : blocks) {
                b.segment(cache, s, null);
            }
            server.register(prefix + "video.mp4", b.build("video/mp4"));
            cache.setRateLimit(rateLimit(sel));
            cache.prefetchFrom(0); // the moov is at the start (or the end): the TV reads it first
            Log.d(TAG, "Progressive: " + sel.progressive);
            return new StreamSession(server, prefix, cache, base + "video.mp4", "video/mp4", durationMs);
        }

        throw new IOException("No stream to cast");
    }

    /**
     * VP9 comes in WebM, which is not joined into one MP4: the video file is served as it is (in cached blocks), the
     * AAC track as in DASH mode, and a manifest points to both with the init / Cues ranges YouTube gives.
     */
    private static StreamSession openWebmDash(MediaSpec spec, StreamPicker.Selection sel, Fetcher fetcher,
                                              LocalHttpServer server, String prefix, String base, File dir,
                                              double startSec) throws IOException {
        TrackIndex audio = readIndex(fetcher, sel.audio, spec.headers);
        long videoLength = sel.video.contentLength > 0 ? sel.video.contentLength : probeLength(fetcher, sel.video.url, spec.headers);
        long durationMs = spec.durationMs > 0 ? spec.durationMs : audio.durationUs() / 1000;
        double totalSec = durationMs > 0 ? durationMs / 1000.0 : 3600;

        List<Segment> videoBlocks = blocks("v", videoLength, WEBM_BLOCK, totalSec);
        Map<String, String> urls = new HashMap<>();
        urls.put("v", sel.video.url);
        urls.put("a", sel.audio.url);
        Map<String, List<Segment>> segments = new LinkedHashMap<>();
        segments.put("v", videoBlocks);
        segments.put("a", segmentsOf("a", audio));
        SegmentCache cache = new SegmentCache(dir, fetcher, spec.headers, urls, segments,
                aheadSec(videoLength + audio.totalLength, durationMs), MAX_CACHE_BYTES);
        try {
            PieceResource.Builder v = new PieceResource.Builder();
            for (Segment s : videoBlocks) {
                v.segment(cache, s, null);
            }
            server.register(prefix + "v.webm", v.build("video/webm"));
            server.register(prefix + "a.mp4", rawTrack(cache, audio, segments.get("a"), "audio/mp4"));
            String mpd = DashManifest.build(sel.video, DashManifest.Ranges.of(sel.video), "v.webm",
                    sel.audio, DashManifest.Ranges.of(audio), "a.mp4", durationMs);
            server.register(prefix + "manifest.mpd", PieceResource.ofText(mpd, "application/dash+xml"));
            cache.setRateLimit(rateLimit(sel));
            cache.prefetchFrom(startSec);
            StreamSession session = new StreamSession(server, prefix, cache, base + "manifest.mpd", "application/dash+xml", durationMs);
            Log.d(TAG, "WebM DASH: " + sel + " -> " + session.getUrl());
            return session;
        } catch (RuntimeException e) {
            server.unregisterPrefix(prefix);
            cache.close();
            throw e;
        }
    }

    /** A file cut in blocks, each given the share of the duration its bytes have (good enough to prefetch ahead) */
    private static List<Segment> blocks(String source, long length, long blockSize, double totalSec) {
        List<Segment> blocks = new ArrayList<>();
        int i = 0;
        for (long pos = 0; pos < length; pos += blockSize, i++) {
            long end = Math.min(length, pos + blockSize);
            blocks.add(new Segment(source, i, pos, end, totalSec * pos / length, totalSec * end / length));
        }
        return blocks;
    }

    /** 3x what the streams need, at least 2.5 MB/s (bitrates are in bits per second) */
    private static long rateLimit(StreamPicker.Selection sel) {
        long bits = sel.isAdaptive() ? sel.video.bitrate + sel.audio.bitrate
                : sel.progressive != null ? sel.progressive.bitrate : 0;
        return Math.max(2_500_000L, bits / 8 * 3);
    }

    /** How far ahead to download: 90 s, less for big streams so that it stays well inside the cache */
    private static double aheadSec(long totalBytes, long durationMs) {
        if (totalBytes <= 0 || durationMs <= 0) {
            return AHEAD_SEC;
        }
        double bytesPerSec = totalBytes / (durationMs / 1000.0);
        double fit = MAX_CACHE_BYTES * 0.4 / bytesPerSec;
        return Math.max(20, Math.min(AHEAD_SEC, fit));
    }

    private static PieceResource rawTrack(SegmentCache cache, TrackIndex index, List<Segment> segments, String type) {
        PieceResource.Builder b = new PieceResource.Builder().bytes(index.header);
        for (Segment s : segments) {
            b.segment(cache, s, null);
        }
        return b.build(type);
    }

    private static List<Segment> segmentsOf(String source, TrackIndex index) {
        List<Segment> list = new ArrayList<>(index.fragments.size());
        for (TrackIndex.Fragment f : index.fragments) {
            list.add(new Segment(source, f.index, f.offset, f.end(), index.timeSec(f), index.endSec(f)));
        }
        return list;
    }

    /** Downloads ftyp+moov+sidx (and anything up to the first fragment) and parses it */
    private static TrackIndex readIndex(Fetcher fetcher, StreamCandidate c, Map<String, String> headers) throws IOException {
        byte[] head = fetch(fetcher, c.url, 0, c.indexEnd, headers);
        TrackIndex index;
        try {
            index = TrackIndex.parse(head);
        } catch (IOException e) {
            throw new IOException("itag " + c.itag + ": " + e.getMessage(), e);
        }
        return index;
    }

    private static TrackIndex await(FutureTask<TrackIndex> task) throws IOException {
        try {
            return task.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException) {
                throw (IOException) e.getCause();
            }
            throw new IOException(e.getCause());
        }
    }

    static byte[] fetch(Fetcher fetcher, String url, long start, long end, Map<String, String> headers) throws IOException {
        IOException last = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            Fetcher.Response r = null;
            try {
                r = fetcher.open(url, start, end, headers);
                ByteArrayOutputStream out = new ByteArrayOutputStream((int) (end - start + 1));
                InputStream in = r.body;
                byte[] buf = new byte[16 * 1024];
                long want = end - start + 1;
                while (out.size() < want) {
                    int n = in.read(buf, 0, (int) Math.min(buf.length, want - out.size()));
                    if (n < 0) {
                        break;
                    }
                    out.write(buf, 0, n);
                }
                if (out.size() != want) {
                    throw new IOException("Short header read: " + out.size() + " of " + want);
                }
                return out.toByteArray();
            } catch (IOException e) {
                last = e;
            } finally {
                if (r != null) {
                    r.close();
                }
            }
        }
        throw last;
    }

    private static long probeLength(Fetcher fetcher, String url, Map<String, String> headers) throws IOException {
        Fetcher.Response r = fetcher.open(url, 0, 0, headers);
        try {
            if (r.totalLength <= 0) {
                throw new IOException("Unknown stream length");
            }
            return r.totalLength;
        } finally {
            r.close();
        }
    }

    private static String randomToken() {
        byte[] b = new byte[12];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            sb.append(String.format("%02x", x & 0xFF));
        }
        return sb.toString();
    }
}

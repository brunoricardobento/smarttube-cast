package app.castbridge;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import app.castbridge.mp4.FragmentSamples;
import app.castbridge.mp4.TrackIndex;
import app.castbridge.net.Fetcher;

/**
 * Downloads only the headers of every fragment of the two tracks (a few KB each, several at a time), which say where
 * every frame is. Not the video itself.
 */
final class FragmentHeaders {
    /** Asked by the caller to give up (another video was chosen, casting stopped) */
    interface Cancel {
        boolean isCancelled();
    }

    private static final int THREADS = 8;
    private static final int FIRST_GUESS = 4 * 1024;
    private static final long TIME_LIMIT_MS = 90_000;

    final List<FragmentSamples> video;
    final List<FragmentSamples> audio;
    /** For the diagnostic: "468 headers, 1530 KB in 3400 ms" */
    final String note;

    private FragmentHeaders(List<FragmentSamples> video, List<FragmentSamples> audio, String note) {
        this.video = video;
        this.audio = audio;
        this.note = note;
    }

    static FragmentHeaders read(Fetcher fetcher, Map<String, String> headers, TrackIndex video, String videoUrl,
                                TrackIndex audio, String audioUrl, Cancel cancel) throws IOException {
        long start = System.nanoTime();
        AtomicLong bytes = new AtomicLong();
        ExecutorService pool = Executors.newFixedThreadPool(THREADS, r -> {
            Thread t = new Thread(r, "CastBridge-headers");
            t.setDaemon(true);
            return t;
        });
        try {
            CompletionService<Void> done = new ExecutorCompletionService<>(pool);
            FragmentSamples[] v = submit(done, fetcher, headers, video, videoUrl, bytes);
            FragmentSamples[] a = submit(done, fetcher, headers, audio, audioUrl, bytes);
            int left = v.length + a.length;
            while (left > 0) {
                if (cancel != null && cancel.isCancelled()) {
                    throw new IOException("Cancelled");
                }
                if ((System.nanoTime() - start) / 1_000_000 > TIME_LIMIT_MS) {
                    throw new IOException("Reading the video's index took too long");
                }
                Future<Void> f = done.poll(200, TimeUnit.MILLISECONDS);
                if (f != null) {
                    f.get(); // also makes what the task wrote visible here
                    left--;
                }
            }
            String note = (v.length + a.length) + " headers, " + bytes.get() / 1024 + " KB in "
                    + (System.nanoTime() - start) / 1_000_000 + " ms";
            return new FragmentHeaders(list(v), list(a), note);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            throw cause instanceof IOException ? (IOException) cause : new IOException(String.valueOf(cause), cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted");
        } finally {
            pool.shutdownNow();
        }
    }

    private static FragmentSamples[] submit(CompletionService<Void> done, Fetcher fetcher, Map<String, String> headers,
                                            TrackIndex index, String url, AtomicLong bytes) {
        FragmentSamples[] out = new FragmentSamples[index.fragments.size()];
        FragmentSamples.Defaults defaults = FragmentSamples.Defaults.of(index);
        // The largest first answer needed so far, so that later fragments take one request
        AtomicInteger guess = new AtomicInteger(FIRST_GUESS);
        for (TrackIndex.Fragment f : index.fragments) {
            done.submit(() -> {
                out[f.index] = FragmentSamples.read((offset, length) -> {
                    if (offset > 0) {
                        int seen = (int) Math.min(64 * 1024, offset + length);
                        int now = guess.get();
                        if (offset <= now && seen > now) {
                            guess.compareAndSet(now, seen + 512);
                        }
                    }
                    byte[] b = StreamSession.fetch(fetcher, url, f.offset + offset, f.offset + offset + length - 1, headers);
                    bytes.addAndGet(b.length);
                    return b;
                }, f, defaults, guess.get());
                return null;
            });
        }
        return out;
    }

    private static List<FragmentSamples> list(FragmentSamples[] a) {
        List<FragmentSamples> out = new ArrayList<>(a.length);
        java.util.Collections.addAll(out, a);
        return out;
    }
}

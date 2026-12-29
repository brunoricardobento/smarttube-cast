package app.castbridge.cache;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import app.castbridge.net.Fetcher;

/** What is downloaded while a video starts, and after */
public class SegmentCacheTest {
    private static final int SIZE = 100;

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();
    private final List<Segment> mSegments = new ArrayList<>();
    private SegmentCache mCache;

    @Before
    public void setUp() {
        for (int i = 0; i < 40; i++) {
            mSegments.add(new Segment("v", i, i * SIZE, (i + 1) * SIZE, i * 5, (i + 1) * 5));
        }
        Fetcher fetcher = (url, start, end, headers) ->
                new Fetcher.Response(new ByteArrayInputStream(new byte[(int) (end - start + 1)]), 40 * SIZE, null);
        mCache = new SegmentCache(folder.getRoot(), fetcher, null, Collections.singletonMap("v", "v"),
                Collections.singletonMap("v", mSegments), 90, 1_000_000);
    }

    @After
    public void tearDown() {
        mCache.close();
    }

    private int cached() {
        int n = 0;
        for (Segment s : mSegments) {
            n += mCache.isCached(s) ? 1 : 0;
        }
        return n;
    }

    /** Waits for that many, then a little more, to see that no others follow */
    private void assertSettlesAt(int expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (cached() < expected && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        Thread.sleep(150);
        assertEquals(expected, cached());
    }

    @Test
    public void onlyTheFirstSecondsUntilItPlays() throws Exception {
        mCache.starting(12);
        mCache.prefetchFrom(0);
        assertSettlesAt(3); // at 0, 5 and 10 s
        mCache.started();
        assertSettlesAt(19); // up to 90 s
    }

    @Test
    public void whatTheTvAsksForComesWhileStarting() throws Exception {
        mCache.starting(12);
        mCache.prefetchFrom(0);
        assertEquals(SIZE, mCache.get(mSegments.get(10)).length()); // 50 s: a jump right at the start
        assertTrue(mCache.isCached(mSegments.get(10)));
    }

    @Test
    public void withoutAStartAsUsual() throws Exception {
        mCache.prefetchFrom(0);
        assertSettlesAt(19);
        mCache.started(); // changes nothing
        assertSettlesAt(19);
    }

    @Test
    public void startedAfterClosingDoesNothing() {
        mCache.starting(12);
        mCache.close();
        mCache.started();
        assertEquals(0, cached());
    }
}

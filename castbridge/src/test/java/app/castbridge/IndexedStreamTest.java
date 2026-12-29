package app.castbridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicLong;

import app.castbridge.mp4.FakeTrack;
import app.castbridge.mp4.Mp4Reader;
import app.castbridge.net.Fetcher;
import app.castbridge.server.LocalHttpServer;

/** The whole way of a DLNA video, over real connections: headers, index, cache, server */
public class IndexedStreamTest {
    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();
    private final FakeTrack mVideo = FakeTrack.video(4, 30);
    private final FakeTrack mAudio = FakeTrack.audio(2);
    private final AtomicLong mFetched = new AtomicLong();
    private final LocalHttpServer mServer = new LocalHttpServer();
    private StreamSession mSession;

    private final Fetcher mFetcher = (url, start, end, headers) -> {
        byte[] file = url.equals("v") ? mVideo.file : mAudio.file;
        int to = end < 0 ? file.length : (int) Math.min(file.length, end + 1);
        mFetched.addAndGet(to - start);
        return new Fetcher.Response(new ByteArrayInputStream(file, (int) start, (int) (to - start)), file.length, null);
    };

    @Before
    public void setUp() throws IOException {
        mServer.start();
    }

    @After
    public void tearDown() {
        if (mSession != null) {
            mSession.close();
        }
        mServer.stop();
    }

    private static StreamCandidate candidate(String url, String mime, FakeTrack track) {
        StreamCandidate c = new StreamCandidate();
        c.url = url;
        c.mimeType = mime;
        c.height = 720;
        c.width = 1280;
        c.fps = 30;
        c.initStart = 0;
        c.initEnd = track.initEnd;
        c.indexStart = track.initEnd + 1;
        c.indexEnd = track.indexEnd;
        return c;
    }

    private StreamSession open(FragmentHeaders.Cancel cancel) throws IOException {
        return open(StreamSession.Mode.INDEXED_MP4, mFetcher, cancel);
    }

    private StreamSession open(StreamSession.Mode mode, Fetcher fetcher, FragmentHeaders.Cancel cancel) throws IOException {
        MediaSpec spec = new MediaSpec("id", Arrays.asList(
                candidate("v", "video/mp4; codecs=\"avc1.64001f\"", mVideo),
                candidate("a", "audio/mp4; codecs=\"mp4a.40.2\"", mAudio)), Collections.<StreamCandidate>emptyList(),
                "Title", null, null, 20_000, 0, null)
                .pickedFor(new QualityPreset("test", "test", QualityPreset.Codec.H264, 1080, 60));
        assertTrue(spec.streams.isAdaptive());
        return StreamSession.open(spec, mode, fetcher, mServer, folder.getRoot(), "127.0.0.1", cancel);
    }

    private static byte[] all(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        for (int n; (n = in.read(buf)) >= 0; ) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private HttpURLConnection connect(String method, String range) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(mSession.getUrl()).openConnection();
        c.setReadTimeout(20_000);
        c.setRequestMethod(method);
        if (range != null) {
            c.setRequestProperty("Range", range);
        }
        return c;
    }

    /** As the Samsung does: HEAD, then GET without a range; then ranges, as when seeking */
    @Test
    public void headThenGetThenRanges() throws IOException {
        mSession = open(() -> false);
        HttpURLConnection head = connect("HEAD", null);
        assertEquals(200, head.getResponseCode());
        int length = head.getContentLength();

        HttpURLConnection get = connect("GET", null);
        assertEquals(200, get.getResponseCode());
        assertEquals(length, get.getContentLength());
        byte[] file = all(get.getInputStream());
        assertEquals(length, file.length);
        Mp4Reader reader = new Mp4Reader(file);
        Mp4Reader.assertSame(mVideo.samples, reader.samples(1));
        Mp4Reader.assertSame(mAudio.samples, reader.samples(2));

        for (int start : new int[]{0, 1, length / 3, length - 100_000, length - 1}) {
            HttpURLConnection part = connect("GET", "bytes=" + start + "-");
            assertEquals(206, part.getResponseCode());
            assertEquals("bytes " + start + "-" + (length - 1) + "/" + length, part.getHeaderField("Content-Range"));
            assertArrayEquals(Arrays.copyOfRange(file, start, length), all(part.getInputStream()));
        }
        assertEquals(416, connect("GET", "bytes=" + length + "-").getResponseCode());
    }

    /** The TV may open the address twice and drop one half way: the other one goes on */
    @Test
    public void oneOfTwoConnectionsDropped() throws Exception {
        mSession = open(() -> false);
        URI uri = URI.create(mSession.getUrl());
        for (int i = 0; i < 20; i++) {
            try (Socket dropped = new Socket(uri.getHost(), uri.getPort())) {
                dropped.setSoLinger(true, 0); // cut, not closed politely
                dropped.getOutputStream().write(("GET " + uri.getPath() + " HTTP/1.1\r\nHost: x\r\n\r\n").getBytes("US-ASCII"));
                HttpURLConnection other = connect("GET", "bytes=" + i * 50_000 + "-");
                assertEquals("round " + i, 206, other.getResponseCode());
                InputStream in = other.getInputStream();
                new DataInputStream(dropped.getInputStream()).readFully(new byte[1000]);
                dropped.close();
                assertEquals(other.getContentLength(), all(in).length);
            }
        }
        assertEquals(200, connect("HEAD", null).getResponseCode());
    }

    /** Stopping ends the connections the TV still holds open: nothing is answered on them afterwards */
    @Test
    public void stoppingClosesOpenConnections() throws Exception {
        mSession = open(() -> false);
        URI uri = URI.create(mSession.getUrl());
        try (Socket held = new Socket(uri.getHost(), uri.getPort())) {
            held.setSoTimeout(10_000);
            held.getOutputStream().write(("HEAD " + uri.getPath() + " HTTP/1.1\r\nHost: x\r\n\r\n").getBytes("US-ASCII"));
            assertEquals('H', held.getInputStream().read());
            mServer.stop();
            int left;
            try {
                left = all(held.getInputStream()).length; // the rest of that answer, then the end
            } catch (java.net.SocketException e) {
                left = 0; // cut: also the end
            }
            assertTrue("only the answer already sent: " + left, left < 2000);
        }
    }

    /** A Chromecast's start: neither track's index waits for the other's */
    @Test
    public void dashReadsBothIndexesAtTheSameTime() throws IOException {
        java.util.concurrent.CountDownLatch both = new java.util.concurrent.CountDownLatch(2);
        mSession = open(StreamSession.Mode.DASH, (url, start, end, headers) -> {
            both.countDown();
            try {
                if (!both.await(5, java.util.concurrent.TimeUnit.SECONDS)) {
                    throw new IOException("one waited for the other");
                }
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
            return mFetcher.open(url, start, end, headers);
        }, () -> false);
        String manifest = new String(all(connect("GET", null).getInputStream()), "UTF-8");
        assertTrue(manifest, manifest.contains("v.mp4") && manifest.contains("a.mp4"));
    }

    @Test
    public void dashWithoutItsSoundFails() {
        try {
            mSession = open(StreamSession.Mode.DASH, (url, start, end, headers) -> {
                if (url.equals("a")) {
                    throw new IOException("HTTP 403");
                }
                return mFetcher.open(url, start, end, headers);
            }, () -> false);
            fail();
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("403"));
        }
    }

    @Test
    public void cancelledWhileReadingTheHeaders() {
        try {
            mSession = open(() -> true);
            fail();
        } catch (IOException expected) {
            assertNull(mSession);
            String[] left = folder.getRoot().list();
            assertEquals("nothing left behind", 0, left != null ? left.length : 0);
        }
    }
}

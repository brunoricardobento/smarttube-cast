package app.castbridge.net;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;

import app.castbridge.dlna.DlnaLog;

public class LoggedFetcherTest {
    private static final String URL = "https://video.example/videoplayback?expire=1&ip=1.2.3.4&itag=298&sig=SECRET";

    private final DlnaLog mLog = new DlnaLog("Chromecast");
    private boolean mClosed;

    private Fetcher.Response answer(int size) {
        return new Fetcher.Response(new ByteArrayInputStream(new byte[size]), size, () -> mClosed = true);
    }

    @Test
    public void notesTimesAndSizeWithoutTheAddress() throws IOException {
        Fetcher.Response r = new LoggedFetcher((url, start, end, headers) -> answer(4096), mLog::begin).open(URL, 0, 4095, null);
        assertEquals(4096, r.totalLength);
        byte[] buf = new byte[1000];
        int total = 0;
        for (int n; (n = r.body.read(buf, 0, buf.length)) >= 0; ) {
            total += n;
        }
        r.close();
        assertEquals(4096, total);
        assertTrue("the real answer is closed too", mClosed);
        String text = mLog.text();
        assertTrue(text, text.startsWith("Chromecast: "));
        assertTrue(text, text.contains("itag 298, bytes 0-4095 -> answered in "));
        assertTrue(text, text.contains(", 4 KB in "));
        assertFalse(text, text.contains("example") || text.contains("SECRET") || text.contains("1.2.3.4"));
    }

    @Test
    public void notesAFailureAndPassesItOn() {
        try {
            new LoggedFetcher((url, start, end, headers) -> {
                throw new IOException("HTTP 403 for range 0-9");
            }, mLog::begin).open(URL, 0, 9, null);
            fail();
        } catch (IOException expected) {
            assertEquals("HTTP 403 for range 0-9", expected.getMessage());
        }
        assertTrue(mLog.text(), mLog.text().contains("failed after ") && mLog.text().contains("HTTP 403"));
    }

    @Test
    public void onlyTheFirstDownloads() throws IOException {
        Fetcher f = new LoggedFetcher((url, start, end, headers) -> answer(1), mLog::begin);
        for (int i = 0; i < 50; i++) {
            f.open(URL, i, i, null).close();
        }
        assertEquals(LoggedFetcher.MAX, mLog.text().split("itag 298", -1).length - 1);
    }

    @Test
    public void aChromecastsRequestsWithoutItsProgram() {
        mLog.request("GET v.mp4 range=bytes=0-739 user-agent=Mozilla/5.0 (X11) CrKey/1.56").result("206");
        assertTrue(mLog.text(), mLog.text().contains("TV > GET v.mp4 range=bytes=0-739 -> 206"));
    }

    @Test
    public void itags() {
        assertEquals("298", LoggedFetcher.itag(URL));
        assertEquals("140", LoggedFetcher.itag("https://x/videoplayback?itag=140"));
        assertEquals("?", LoggedFetcher.itag("https://x/videoplayback?xtags=1"));
    }
}

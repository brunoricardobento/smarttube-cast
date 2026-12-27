package app.castbridge.dlna;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class DlnaRendererTest {
    private FakeTv tv;
    private ManualLoop loop;
    private List<String> events;
    private DlnaRenderer renderer;
    private final List<String> mimes = new ArrayList<>();
    private boolean next;

    @Before
    public void setUp() {
        tv = new FakeTv();
        loop = new ManualLoop();
        events = new ArrayList<>();
        DlnaDevice device = new DlnaDevice("uuid:tv", "Samsung", "http://192.168.1.20:9197/dmr",
                "http://192.168.1.20:9197/upnp/control/AVTransport1", "http://192.168.1.20:9197/upnp/control/RenderingControl1",
                "http://192.168.1.20:9197/upnp/control/ConnectionManager1", "192.168.1.20");
        renderer = new DlnaRenderer(device, tv, loop.net, loop, new DlnaRenderer.Callback() {
            @Override
            public void onPlaying() {
                events.add("playing");
            }

            @Override
            public void onProgress(boolean playing, long positionMs, long durationMs) {
            }

            @Override
            public void onFinished() {
                events.add("finished");
            }

            @Override
            public boolean isNextExpected() {
                return next;
            }

            @Override
            public void onStoppedOnTv() {
                events.add("stoppedOnTv");
            }

            @Override
            public void onAwaitingPermission() {
                events.add("permission");
            }

            @Override
            public void onFailed(int reason, String detail) {
                events.add("failed" + reason);
            }
        });
    }

    private DlnaRenderer.Load load(String url, long startMs) {
        return new DlnaRenderer.Load(url, "Title", 600_000, 0, null, startMs, mimes::add);
    }

    @Test
    public void opensPlaysAndSeeksOnceItPlays() {
        renderer.load(load("http://phone/a/video.mp4", 60_000));
        loop.advance(1_500);
        assertEquals("http://phone/a/video.mp4", tv.lastUri);
        assertTrue(tv.lastMetadata.contains("video/mp4"));
        assertEquals("video/mp4", mimes.get(0)); // from GetProtocolInfo
        assertEquals(1, tv.count("Play"));
        assertEquals(1, events.size());
        assertEquals("playing", events.get(0));
        assertEquals(1, tv.count("Seek")); // only after PLAYING
        assertEquals(60_000, tv.positionMs);
    }

    @Test
    public void noNetworkOnTheMainThread() {
        renderer.load(load("http://phone/a/video.mp4", 0));
        renderer.seek(10_000);
        renderer.setVolume(30);
        renderer.pause();
        assertTrue("nothing sent before the network thread runs", tv.actions.isEmpty());
        assertTrue(loop.pendingNetwork() > 0);
    }

    @Test
    public void waitsForThePermissionOnTheTv() {
        tv.needsPermission = true;
        renderer.load(load("http://phone/a/video.mp4", 0));
        loop.advance(3_000);
        assertEquals(1, tv.count("Play"));
        loop.advance(2_000); // 4 s: Play again
        assertEquals(2, tv.count("Play"));
        assertFalse(events.contains("permission"));
        loop.advance(4_000); // 8 s: the hint
        assertTrue(events.contains("permission"));
        assertEquals(1, tv.count("SetAVTransportURI")); // only Play is repeated
        tv.allowed = true;
        loop.advance(5_000);
        assertTrue(events.contains("playing"));
        assertFalse(events.toString(), events.contains("failed" + DlnaRenderer.FAIL_NOT_STARTED));
    }

    @Test
    public void givesUpAfterTwoMinutesAndStopsAsking() {
        tv.needsPermission = true;
        renderer.load(load("http://phone/a/video.mp4", 0));
        loop.advance(119_000);
        assertFalse(events.contains("failed" + DlnaRenderer.FAIL_NOT_STARTED));
        loop.advance(2_000);
        assertTrue(events.contains("failed" + DlnaRenderer.FAIL_NOT_STARTED));
        int calls = tv.actions.size();
        loop.advance(10_000);
        assertEquals("no more calls after giving up", calls, tv.actions.size());
    }

    @Test
    public void aTvThatStopsAnsweringEndsTheSession() {
        renderer.load(load("http://phone/a/video.mp4", 0));
        loop.advance(2_000);
        assertTrue(events.contains("playing"));
        tv.dead = true;
        loop.advance(DlnaRenderer.NO_ANSWER_MS + 2_000);
        assertTrue(events.toString(), events.contains("failed" + DlnaRenderer.FAIL_NO_ANSWER));
    }

    @Test
    public void aTvThatNeverAnswersFailsWithoutHanging() {
        tv.dead = true;
        renderer.load(load("http://phone/a/video.mp4", 0));
        loop.advance(DlnaRenderer.NO_ANSWER_MS + 2_000);
        assertTrue(events.toString(), events.contains("failed" + DlnaRenderer.FAIL_NO_ANSWER));
        assertEquals(0, loop.pendingNetwork());
    }

    @Test
    public void stopWhileSendingLeavesStopLast() {
        tv.onSetUri = () -> renderer.stop(); // the user stops while the TV is being told about the video
        renderer.load(load("http://phone/a/video.mp4", 0));
        loop.advance(3_000);
        assertEquals(0, tv.count("Play"));
        assertEquals("Stop", tv.last());
        assertTrue(events.isEmpty());
    }

    @Test
    public void stopBeforeAnythingIsSent() {
        renderer.load(load("http://phone/a/video.mp4", 0));
        renderer.stop();
        loop.advance(3_000);
        assertEquals(0, tv.count("SetAVTransportURI"));
        assertEquals("Stop", tv.last());
    }

    @Test
    public void switchingVideosSendsOnlyTheLastOne() {
        renderer.load(load("http://phone/a/video.mp4", 0));
        renderer.load(load("http://phone/b/video.mp4", 0));
        renderer.load(load("http://phone/c/video.mp4", 0));
        loop.advance(2_000);
        assertEquals(1, tv.count("SetAVTransportURI"));
        assertEquals("http://phone/c/video.mp4", tv.lastUri);
        assertEquals(1, count(events, "playing"));
        // and again, once it plays
        renderer.load(load("http://phone/d/video.mp4", 30_000));
        renderer.load(load("http://phone/e/video.mp4", 0));
        loop.advance(2_000);
        assertEquals("http://phone/e/video.mp4", tv.lastUri);
        assertEquals(0, tv.count("Seek")); // d's start point was not applied to e
    }

    @Test
    public void stoppedOnTheTvIsNotTheEnd() {
        renderer.load(load("http://phone/a/video.mp4", 0));
        loop.advance(2_000);
        tv.positionMs = 100_000;
        loop.advance(1_500);
        tv.state = "STOPPED";
        loop.advance(1_500);
        assertTrue(events.contains("stoppedOnTv"));
        assertFalse(events.contains("finished"));
    }

    @Test
    public void stoppedAtTheEndIsTheEnd() {
        renderer.load(load("http://phone/a/video.mp4", 0));
        loop.advance(2_000);
        tv.positionMs = 598_000;
        loop.advance(1_500);
        tv.state = "STOPPED";
        tv.positionMs = 0; // TVs often go back to 0
        loop.advance(1_500);
        assertTrue(events.contains("finished"));
        assertFalse(events.contains("stoppedOnTv"));
    }

    @Test
    public void positionBackToZeroBeforeStoppingIsTheEnd() {
        renderer.load(load("http://phone/a/video.mp4", 0));
        loop.advance(2_000);
        tv.positionMs = 598_000;
        loop.advance(1_500);
        tv.positionMs = 0; // still PLAYING
        loop.advance(1_500);
        tv.state = "NO_MEDIA_PRESENT";
        loop.advance(1_500);
        assertEquals(1, count(events, "finished"));
        assertFalse(events.contains("stoppedOnTv"));
    }

    @Test
    public void aTvThatStaysOnTheLastFrameIsAtTheEnd() {
        for (String state : new String[]{"PLAYING", "TRANSITIONING"}) {
            events.clear();
            renderer.load(load("http://phone/a/video.mp4", 0));
            loop.advance(2_000);
            tv.positionMs = 599_000;
            loop.advance(1_500);
            tv.state = state;
            loop.advance(8_000);
            assertEquals(state, 1, count(events, "finished"));
        }
    }

    @Test
    public void pausedNearTheEndIsNotTheEnd() {
        renderer.load(load("http://phone/a/video.mp4", 0));
        loop.advance(2_000);
        tv.positionMs = 599_000;
        loop.advance(1_500);
        tv.state = "PAUSED_PLAYBACK";
        loop.advance(30_000);
        assertFalse(events.contains("finished"));
        assertFalse(events.contains("stoppedOnTv"));
    }

    @Test
    public void aTvThatWasSlowToAnswerAtTheEnd() {
        renderer.load(load("http://phone/a/video.mp4", 0));
        loop.advance(2_000);
        tv.positionMs = 590_000;
        loop.advance(1_500);
        tv.dead = true;
        loop.advance(9_000);
        tv.dead = false;
        tv.state = "STOPPED";
        loop.advance(1_500);
        assertTrue(events.contains("finished"));
        assertFalse(events.contains("stoppedOnTv"));
    }

    /** Stopped while the next video is prepared: the TV stopping is ours, not the user's; then the next one plays */
    @Test
    public void stoppedForTheNextVideo() {
        renderer.load(load("http://phone/a/video.mp4", 0));
        loop.advance(2_000);
        tv.positionMs = 100_000;
        loop.advance(1_500);
        renderer.stop();
        loop.advance(17_000); // preparing
        assertEquals("STOPPED", tv.state);
        assertFalse(events.contains("stoppedOnTv"));
        assertFalse(events.contains("finished"));
        renderer.load(load("http://phone/b/video.mp4", 0));
        loop.advance(2_000);
        assertEquals("http://phone/b/video.mp4", tv.lastUri);
        assertEquals("PLAYING", tv.state);
        assertEquals(2, count(events, "playing"));
    }

    private void playAThenHold() {
        renderer.load(load("http://phone/a/video.mp4", 0));
        loop.advance(2_000);
        tv.positionMs = 100_000;
        loop.advance(1_500);
        tv.actions.clear();
        assertTrue(renderer.hold());
        loop.advance(17_000); // preparing
        assertEquals("PAUSED_PLAYBACK", tv.state);
    }

    @Test
    public void theNextVideoOpensOverThePausedOne() {
        playAThenHold();
        assertTrue(renderer.hold()); // yet another one was chosen
        renderer.load(load("http://phone/b/video.mp4", 0));
        loop.advance(2_000);
        assertEquals("http://phone/b/video.mp4", tv.lastUri);
        assertEquals("PLAYING", tv.state);
        assertEquals("the TV never leaves its player", 0, tv.count("Stop"));
        assertEquals(1, tv.count("Pause"));
        assertEquals(2, count(events, "playing"));
        assertEquals(2, events.size());
    }

    @Test
    public void aTvThatWantsStopFirstGetsIt() {
        tv.onlyWhenStopped = true;
        playAThenHold();
        renderer.load(load("http://phone/b/video.mp4", 0));
        loop.advance(2_000);
        assertEquals("http://phone/b/video.mp4", tv.lastUri);
        assertEquals("PLAYING", tv.state);
        assertEquals(1, tv.count("Stop"));
    }

    @Test
    public void aTvStuckOnThePausedVideoIsStartedTheUsualWay() {
        tv.stuckWhenDirect = true;
        playAThenHold();
        renderer.load(load("http://phone/b/video.mp4", 0));
        loop.advance(8_000);
        assertEquals("PLAYING", tv.state);
        assertEquals(1, tv.count("Stop"));
        assertEquals(2, count(events, "playing"));
    }

    @Test
    public void stopWhilePreparingStopsThePausedVideo() {
        playAThenHold();
        renderer.release();
        loop.advance(30_000);
        assertEquals("STOPPED", tv.state);
        assertEquals("Stop", tv.last());
        assertEquals(1, count(events, "playing"));
    }

    /** A Stop could close the TV's question */
    @Test
    public void noStopWhileWaitingForThePermission() {
        tv.needsPermission = true;
        renderer.load(load("http://phone/a/video.mp4", 0));
        loop.advance(30_000);
        assertEquals(1, tv.count("Stop"));
        assertTrue(tv.count("Play") > 5);
    }

    @Test
    public void nothingToHoldBeforeItPlays() {
        tv.needsPermission = true;
        renderer.load(load("http://phone/a/video.mp4", 0));
        loop.advance(2_000);
        assertFalse(renderer.hold());
        loop.pump();
        assertEquals("Stop", tv.last());
    }

    @Test
    public void pausedJustBeforeTheEndWhenAnotherFollows() {
        next = true;
        renderer.load(load("http://phone/a/video.mp4", 0));
        loop.advance(2_000);
        tv.positionMs = 597_000;
        loop.advance(3_000);
        assertEquals(1, count(events, "finished"));
        assertEquals("PAUSED_PLAYBACK", tv.state);
        tv.actions.clear();
        assertTrue(renderer.hold());
        loop.advance(30_000); // a long preparation: it stays paused
        assertEquals("PAUSED_PLAYBACK", tv.state);
        renderer.load(load("http://phone/b/video.mp4", 0));
        loop.advance(2_000);
        assertEquals("PLAYING", tv.state);
        assertEquals(0, tv.count("Stop"));
        assertEquals(1, count(events, "finished"));
    }

    @Test
    public void playsToTheEndWhenNoVideoCame() {
        next = true;
        renderer.load(load("http://phone/a/video.mp4", 0));
        loop.advance(2_000);
        tv.positionMs = 597_000;
        loop.advance(3_000);
        assertEquals("PAUSED_PLAYBACK", tv.state);
        loop.advance(DlnaRenderer.END_WAIT_MS);
        assertEquals("PLAYING", tv.state);
        assertEquals(1, count(events, "finished"));
    }

    @Test
    public void aSeekBackCancelsThePauseAtTheEnd() {
        next = true;
        renderer.load(load("http://phone/a/video.mp4", 0));
        loop.advance(2_000);
        tv.positionMs = 597_000;
        while (tv.count("GetPositionInfo") < 1 || renderer.getPositionMs() != 597_000) {
            loop.advance(100);
        }
        renderer.seek(10_000);
        loop.advance(5_000);
        assertEquals("PLAYING", tv.state);
        assertFalse(events.contains("finished"));
    }

    @Test
    public void aSeekTheTvIgnoredIsSentAgain() {
        renderer.load(load("http://phone/a/video.mp4", 0));
        loop.advance(2_000);
        renderer.seek(300_000);
        loop.pump();
        tv.positionMs = 5_000; // the TV did not take it
        loop.advance(4_000);
        assertEquals(2, tv.count("Seek"));
    }

    @Test
    public void volumeLatestValueWins() {
        renderer.load(load("http://phone/a/video.mp4", 0));
        renderer.setVolume(10);
        renderer.setVolume(20);
        renderer.setVolume(30);
        loop.advance(1_000);
        assertEquals(30, (int) tv.volumes.get(tv.volumes.size() - 1));
        assertTrue(tv.volumes.size() <= 2);
    }

    @Test
    public void volumeOneAtATime() {
        renderer.connect();
        loop.pump(); // the TV is at 12
        renderer.adjustVolume(0.01);
        loop.pump();
        assertEquals(13, (int) tv.volumes.get(tv.volumes.size() - 1));
        renderer.adjustVolume(-0.01);
        loop.pump();
        renderer.adjustVolume(-0.01);
        loop.pump();
        assertEquals(11, (int) tv.volumes.get(tv.volumes.size() - 1));
    }

    @Test
    public void subtitlesGoInTheDescription() {
        renderer.load(new DlnaRenderer.Load("http://phone/a/video.mp4", "T", 600_000, 0, "http://phone/a/cc0.srt", 0, null));
        loop.advance(1_000);
        assertNotNull(tv.lastMetadata);
        assertTrue(tv.lastMetadata.contains("sec:CaptionInfoEx"));
        assertTrue(tv.lastMetadata.contains("http://phone/a/cc0.srt"));
    }

    private static int count(List<String> list, String value) {
        int n = 0;
        for (String s : list) {
            if (s.equals(value)) {
                n++;
            }
        }
        return n;
    }
}

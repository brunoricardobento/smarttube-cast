package app.castbridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class VttCleanerTest {
    @Test
    public void autoCaptionsLoseTimingTagsAndRepeatedLines() {
        String vtt = "WEBVTT\nKind: captions\nLanguage: pt\n\n"
                + "00:00:00.320 --> 00:00:02.630 align:start position:0%\n"
                + "hello<00:00:00.640><c> to</c><00:00:00.960><c> all</c>\n\n"
                + "00:00:02.630 --> 00:00:02.640 align:start position:0%\n"
                + "hello to all\n \n\n"
                + "00:00:02.640 --> 00:00:05.000 align:start position:0%\n"
                + "hello to all\n"
                + "hoje<00:00:03.000><c> vamos</c>\n";
        String out = VttCleaner.clean(vtt, true);
        assertTrue(out.startsWith("WEBVTT\n\n"));
        assertTrue(out.contains("00:00:00.320 --> 00:00:02.630\nhello to all\n"));
        assertTrue(out.contains("00:00:02.640 --> 00:00:05.000\nhoje vamos\n"));
        assertFalse(out.contains("<c>"));
        assertFalse(out.contains("align:"));
        assertFalse(out.contains("00:00:02.630 --> 00:00:02.640"));
    }

    @Test
    public void manualCaptionsKeepEveryLine() {
        String vtt = "WEBVTT\n\n00:01.000 --> 00:03.000\nLinha um\nLinha dois\n\n00:03.000 --> 00:04.000\nLinha dois\n";
        String out = VttCleaner.clean(vtt, false);
        assertEquals("WEBVTT\n\n00:01.000 --> 00:03.000\nLinha um\nLinha dois\n\n00:03.000 --> 00:04.000\nLinha dois\n\n", out);
    }
}

package app.castbridge;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class SrtWriterTest {
    @Test
    public void vttToSrt() {
        String vtt = "WEBVTT\n\n00:00:01.000 --> 00:00:02.500 align:start position:0%\n<c>hello</c> <i>there</i>\n\n"
                + "01:02.000 --> 01:03.000\nsecond &amp; last\n";
        assertEquals("1\n00:00:01,000 --> 00:00:02,500\nhello <i>there</i>\n\n"
                + "2\n00:01:02,000 --> 00:01:03,000\nsecond & last\n\n", SrtWriter.fromVtt(vtt));
    }

    @Test
    public void emptyCuesAreDropped() {
        assertEquals("", SrtWriter.fromVtt("WEBVTT\n\n00:00:01.000 --> 00:00:02.000\n<c></c>\n"));
        assertEquals("", SrtWriter.fromVtt(null));
    }
}

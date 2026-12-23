package app.castbridge.dlna;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;

import app.castbridge.server.HttpLog;

public class DlnaLogTest {
    private static int count(String text, String what) {
        return text.split(java.util.regex.Pattern.quote(what), -1).length - 1;
    }

    @Test
    public void statesOnceAndErrorsWithTheirCode() throws IOException {
        FakeTv tv = new FakeTv();
        tv.needsPermission = true;
        DlnaLog log = new DlnaLog();
        assertTrue(log.isEmpty());
        log.device("Samsung");
        log.start("360p MP4");
        LoggedHttp http = new LoggedHttp(tv, log);
        Soap.call(http, "http://192.168.1.20/cm", Soap.CM, "GetProtocolInfo");
        for (int i = 0; i < 5; i++) {
            Soap.call(http, "http://192.168.1.20/avt", Soap.AVT, "GetTransportInfo", "InstanceID", "0");
        }
        try {
            Soap.call(http, "http://192.168.1.20/avt", Soap.AVT, "Play", "InstanceID", "0", "Speed", "1");
        } catch (Soap.UpnpException expected) {
            assertEquals(705, expected.code);
        }
        tv.dead = true;
        for (int i = 0; i < 3; i++) {
            try {
                Soap.call(http, "http://192.168.1.20/avt", Soap.AVT, "GetTransportInfo", "InstanceID", "0");
            } catch (IOException expected) {
                // the TV is gone
            }
        }
        String text = log.text();
        assertTrue(text, text.contains("Takes: video/mp4, video/x-mkv"));
        assertEquals(text, 1, count(text, "State: NO_MEDIA_PRESENT"));
        assertTrue(text, text.contains("UPnP 705"));
        assertEquals(text, 1, count(text, "State: no answer"));
        assertFalse("no addresses", text.contains("192.168"));
    }

    @Test
    public void requestsShowTheirLatestResult() {
        DlnaLog log = new DlnaLog();
        log.start("video");
        HttpLog.Line line = log.request("GET video.mp4");
        line.result("200, 10 bytes");
        line.result("200, closed by the TV");
        String text = log.text();
        assertTrue(text, text.contains("TV > GET video.mp4 -> 200, closed by the TV"));
        assertFalse(text, text.contains("10 bytes"));
    }

    @Test
    public void staysSmall() {
        DlnaLog log = new DlnaLog();
        for (int v = 0; v < 10; v++) {
            log.start("video " + v);
            for (int i = 0; i < 500; i++) {
                log.add("line " + i);
            }
        }
        String text = log.text();
        assertFalse(text.contains("== video 5 =="));
        assertTrue(text.contains("== video 6 =="));
        assertTrue(text.contains("== video 9 =="));
        assertEquals(DlnaLog.MAX_SECTIONS, count(text, " line 0\n"));
        assertEquals(DlnaLog.MAX_SECTIONS, count(text, " line 499\n"));
        assertEquals(DlnaLog.MAX_SECTIONS, count(text, "... 380 lines ..."));
    }
}

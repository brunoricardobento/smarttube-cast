package app.castbridge.dlna;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.IOException;

public class SoapTest {
    @Test
    public void times() {
        assertEquals(62_000, Soap.parseTime("0:01:02"));
        assertEquals(3_723_500, Soap.parseTime("01:02:03.500"));
        assertEquals(62_000, Soap.parseTime("1:02"));
        assertEquals(-1, Soap.parseTime("NOT_IMPLEMENTED"));
        assertEquals(-1, Soap.parseTime(""));
        assertEquals(-1, Soap.parseTime(null));
        assertEquals("0:01:02", Soap.formatTime(62_400));
        assertEquals("1:02:03", Soap.formatTime(3_723_000));
        assertEquals("0:26:01.250", Soap.formatDuration(1_561_250));
    }

    @Test
    public void mimeTheTvTakes() {
        assertEquals("video/mp4", Soap.mp4MimeFor("http-get:*:video/mp4:*,http-get:*:video/x-mkv:*"));
        assertEquals("video/x-mp4", Soap.mp4MimeFor("http-get:*:video/x-mkv:*,http-get:*:video/x-mp4:DLNA.ORG_PN=AVC"));
        assertEquals("video/mp4", Soap.mp4MimeFor(""));
        assertEquals("video/mp4", Soap.mp4MimeFor(null));
    }

    @Test
    public void envelopeEscapesValues() {
        String e = Soap.envelope(Soap.AVT, "SetAVTransportURI", "InstanceID", "0", "CurrentURI", "http://a/b?c=1&d=2",
                "CurrentURIMetaData", "<DIDL-Lite/>");
        assertTrue(e.contains("<u:SetAVTransportURI xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">"));
        assertTrue(e.contains("<CurrentURI>http://a/b?c=1&amp;d=2</CurrentURI>"));
        assertTrue(e.contains("<CurrentURIMetaData>&lt;DIDL-Lite/&gt;</CurrentURIMetaData>"));
    }

    @Test
    public void faultBecomesUpnpError() throws IOException {
        FakeTv tv = new FakeTv();
        tv.needsPermission = true;
        try {
            Soap.call(tv, "http://192.168.1.20/avt", Soap.AVT, "Play", "InstanceID", "0", "Speed", "1");
            fail();
        } catch (Soap.UpnpException e) {
            assertEquals(705, e.code);
        }
    }

    @Test
    public void didl() {
        String d = Didl.build("A & B", "http://p/v.mp4", "video/mp4", 1_561_000, 0, null);
        assertTrue(d.contains("<dc:title>A &amp; B</dc:title>"));
        assertTrue(d.contains("protocolInfo=\"http-get:*:video/mp4:DLNA.ORG_OP=01;"));
        assertTrue(d.contains("duration=\"0:26:01.000\""));
        assertTrue(!d.contains("CaptionInfo"));
    }
}

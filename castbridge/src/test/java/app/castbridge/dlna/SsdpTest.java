package app.castbridge.dlna;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SsdpTest {
    private static String answer(String location) {
        return "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nEXT:\r\nLOCATION: " + location + "\r\n"
                + "SERVER: Samsung UPnP SDK/1.0\r\nST: urn:schemas-upnp-org:service:AVTransport:1\r\n"
                + "USN: uuid:abc::urn:schemas-upnp-org:service:AVTransport:1\r\n\r\n";
    }

    @Test
    public void searchMessage() {
        String m = Ssdp.mSearch(Ssdp.AV_TRANSPORT);
        assertTrue(m.startsWith("M-SEARCH * HTTP/1.1\r\n"));
        assertTrue(m.contains("HOST: 239.255.255.250:1900\r\n"));
        assertTrue(m.contains("MAN: \"ssdp:discover\"\r\n"));
        assertTrue(m.contains("ST: urn:schemas-upnp-org:service:AVTransport:1\r\n"));
        assertTrue(m.endsWith("\r\n\r\n"));
    }

    @Test
    public void locationFromTheTvThatAnswered() {
        assertEquals("http://192.168.1.20:9197/dmr", Ssdp.locationOf(answer("http://192.168.1.20:9197/dmr"), "192.168.1.20"));
    }

    @Test
    public void locationElsewhereIsIgnored() {
        assertNull(Ssdp.locationOf(answer("http://192.168.1.99:9197/dmr"), "192.168.1.20"));
        assertNull(Ssdp.locationOf(answer("http://8.8.8.8/dmr"), "8.8.8.8"));
        assertNull(Ssdp.locationOf(answer("https://192.168.1.20/dmr"), "192.168.1.20"));
        assertNull(Ssdp.locationOf(answer("file:///etc/hosts"), "192.168.1.20"));
        assertNull(Ssdp.locationOf("NOTIFY * HTTP/1.1\r\nLOCATION: http://192.168.1.20/x\r\n\r\n", "192.168.1.20"));
        assertNull(Ssdp.locationOf("HTTP/1.1 200 OK\r\nST: x\r\n\r\n", "192.168.1.20"));
        assertNull(Ssdp.locationOf(null, "192.168.1.20"));
    }
}

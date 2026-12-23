package app.castbridge.dlna;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DlnaAddressTest {
    @Test
    public void privateIpv4Only() {
        assertTrue(DlnaAddress.isPrivateIpv4("192.168.1.50"));
        assertTrue(DlnaAddress.isPrivateIpv4("10.0.0.1"));
        assertTrue(DlnaAddress.isPrivateIpv4("172.16.0.9"));
        assertTrue(DlnaAddress.isPrivateIpv4("172.31.255.254"));

        assertFalse(DlnaAddress.isPrivateIpv4("8.8.8.8"));
        assertFalse(DlnaAddress.isPrivateIpv4("172.32.0.1"));
        assertFalse(DlnaAddress.isPrivateIpv4("172.15.0.1"));
        assertFalse(DlnaAddress.isPrivateIpv4("127.0.0.1"));
        assertFalse(DlnaAddress.isPrivateIpv4("169.254.1.1"));
        assertFalse(DlnaAddress.isPrivateIpv4("192.168.1.256"));
        assertFalse(DlnaAddress.isPrivateIpv4("192.168.01.5"));
        assertFalse(DlnaAddress.isPrivateIpv4("192.168.1"));
        assertFalse(DlnaAddress.isPrivateIpv4("192.168.1.5.6"));
        assertFalse(DlnaAddress.isPrivateIpv4("192.168.1.x"));
        assertFalse(DlnaAddress.isPrivateIpv4(" 192.168.1.5"));
        assertFalse(DlnaAddress.isPrivateIpv4("tv.local"));
        assertFalse(DlnaAddress.isPrivateIpv4(""));
        assertFalse(DlnaAddress.isPrivateIpv4(null));
    }

    @Test
    public void samsungAddress() {
        assertEquals("http://192.168.1.20:9197/dmr", DlnaAddress.samsungDescription("192.168.1.20"));
    }

    @Test
    public void fullDescriptionAddress() {
        assertEquals("http://192.168.1.20:7676/smp_2_", DlnaAddress.checkDescriptionUrl(" http://192.168.1.20:7676/smp_2_ ", null));
        assertEquals("http://192.168.1.20:7676/x", DlnaAddress.checkDescriptionUrl("http://192.168.1.20:7676/x", "192.168.1.20"));

        assertNull("another IP than the one typed", DlnaAddress.checkDescriptionUrl("http://192.168.1.21:7676/x", "192.168.1.20"));
        assertNull("https", DlnaAddress.checkDescriptionUrl("https://192.168.1.20/x", null));
        assertNull("public", DlnaAddress.checkDescriptionUrl("http://8.8.8.8/x", null));
        assertNull("a name", DlnaAddress.checkDescriptionUrl("http://tv.local/x", null));
        assertNull("user", DlnaAddress.checkDescriptionUrl("http://a@192.168.1.20/x", null));
        assertNull("no path", DlnaAddress.checkDescriptionUrl("http://192.168.1.20:7676", null));
        assertNull("bad port", DlnaAddress.checkDescriptionUrl("http://192.168.1.20:99999/x", null));
        assertNull("not an address", DlnaAddress.checkDescriptionUrl("192.168.1.20", null));
        assertNull(DlnaAddress.checkDescriptionUrl(null, null));
    }
}

package app.castbridge.dlna;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DlnaDevicesTest {
    private static DlnaDevice tv(String udn, String location) {
        return new DlnaDevice(udn, "TV", location, location + "/avt", null, null, "192.168.1.20");
    }

    @Test
    public void oneEntryPerUdn() {
        DlnaDevices list = new DlnaDevices();
        assertTrue(list.put(tv("uuid:a", "http://192.168.1.20:9197/dmr"), 0));
        // the same TV found again, from its other description (and added by IP)
        assertFalse(list.put(tv("uuid:a", "http://192.168.1.20:7676/smp_2_"), 10));
        assertFalse(list.put(tv("uuid:a", "http://192.168.1.20:9197/dmr"), 20));
        assertEquals(1, list.size());
        assertEquals("http://192.168.1.20:9197/dmr", list.get("uuid:a").descriptionUrl);
        assertTrue(list.put(tv("uuid:b", "http://192.168.1.30:9197/dmr"), 30));
        assertEquals(2, list.size());
    }

    @Test
    public void forgetsOldOnesButNotTheOneInUse() {
        DlnaDevices list = new DlnaDevices();
        list.put(tv("uuid:a", "http://192.168.1.20:9197/dmr"), 0);
        list.put(tv("uuid:b", "http://192.168.1.30:9197/dmr"), 0);
        assertTrue(list.forget(1_000, 500, "uuid:a"));
        assertEquals(1, list.size());
        assertEquals("uuid:a", list.all().get(0).udn);
    }
}

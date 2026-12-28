package app.castbridge.dlna;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class DlnaXmlTest {
    /** Shaped like a Samsung TV's /dmr: relative control addresses, the renderer as the root device */
    static final String SAMSUNG = "<?xml version=\"1.0\"?>\n"
            + "<root xmlns=\"urn:schemas-upnp-org:device-1-0\" xmlns:sec=\"http://www.sec.co.kr/dlna\">"
            + "<specVersion><major>1</major><minor>0</minor></specVersion>"
            + "<device><deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>"
            + "<friendlyName>[TV] Samsung Q7 Series (55)</friendlyName><manufacturer>Samsung Electronics</manufacturer>"
            + "<UDN>uuid:2f9a1b2c-0000-1000-8000-1234567890ab</UDN>"
            + "<serviceList>"
            + "<service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>"
            + "<serviceId>urn:upnp-org:serviceId:RenderingControl</serviceId>"
            + "<controlURL>/upnp/control/RenderingControl1</controlURL><eventSubURL>/upnp/event/RenderingControl1</eventSubURL>"
            + "<SCPDURL>RenderingControl_1.xml</SCPDURL></service>"
            + "<service><serviceType>urn:schemas-upnp-org:service:ConnectionManager:1</serviceType>"
            + "<controlURL>/upnp/control/ConnectionManager1</controlURL></service>"
            + "<service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>"
            + "<controlURL>/upnp/control/AVTransport1</controlURL></service>"
            + "</serviceList></device></root>";

    @Test
    public void readsASamsungDescription() {
        DlnaDevice d = DlnaXml.parseDescription(SAMSUNG, "http://192.168.1.20:9197/dmr");
        assertNotNull(d);
        assertEquals("[TV] Samsung Q7 Series (55)", d.name);
        assertEquals("uuid:2f9a1b2c-0000-1000-8000-1234567890ab", d.udn);
        assertEquals("http://192.168.1.20:9197/upnp/control/AVTransport1", d.avTransportUrl);
        assertEquals("http://192.168.1.20:9197/upnp/control/RenderingControl1", d.renderingControlUrl);
        assertEquals("http://192.168.1.20:9197/upnp/control/ConnectionManager1", d.connectionManagerUrl);
        assertEquals("192.168.1.20", d.host);
    }

    @Test
    public void rendererInsideAnotherDevice() {
        String xml = "<root><URLBase>http://10.0.0.5:8080/</URLBase><device><friendlyName>Box</friendlyName>"
                + "<UDN>uuid:box</UDN><deviceList><device><friendlyName>Box renderer</friendlyName><UDN>uuid:renderer</UDN>"
                + "<serviceList><service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>"
                + "<controlURL>avt/control</controlURL></service></serviceList></device></deviceList></device></root>";
        DlnaDevice d = DlnaXml.parseDescription(xml, "http://10.0.0.5:8080/desc.xml");
        assertNotNull(d);
        assertEquals("Box renderer", d.name);
        assertEquals("uuid:renderer", d.udn);
        assertEquals("http://10.0.0.5:8080/avt/control", d.avTransportUrl);
        assertNull(d.renderingControlUrl);
    }

    @Test
    public void controlAddressOnAnotherHostIsRefused() {
        String xml = SAMSUNG.replace("/upnp/control/AVTransport1", "http://203.0.113.9/upnp/control/AVTransport1");
        assertNull(DlnaXml.parseDescription(xml, "http://192.168.1.20:9197/dmr"));
    }

    @Test
    public void anyAddressOnAnotherHostIsRefused() {
        String base = SAMSUNG.replace("<specVersion>", "<URLBase>http://203.0.113.9/</URLBase><specVersion>");
        assertNull(DlnaXml.parseDescription(base, "http://192.168.1.20:9197/dmr"));
        String volume = SAMSUNG.replace("/upnp/control/RenderingControl1", "http://192.168.1.30:9197/upnp/control/RenderingControl1");
        assertNull(DlnaXml.parseDescription(volume, "http://192.168.1.20:9197/dmr"));
    }

    @Test
    public void notARendererOrNotXml() {
        assertNull(DlnaXml.parseDescription(SAMSUNG.replace("AVTransport", "ContentDirectory"), "http://192.168.1.20:9197/dmr"));
        assertNull(DlnaXml.parseDescription("not xml <<", "http://192.168.1.20:9197/dmr"));
        assertNull(DlnaXml.parseDescription("", "http://192.168.1.20:9197/dmr"));
        assertNull(DlnaXml.parseDescription(null, "http://192.168.1.20:9197/dmr"));
    }

    @Test
    public void noDoctypeIsRead() {
        String xml = "<?xml version=\"1.0\"?><!DOCTYPE root [<!ENTITY x SYSTEM \"file:///etc/passwd\">]>"
                + SAMSUNG.substring(SAMSUNG.indexOf("<root")).replace("[TV] Samsung Q7 Series (55)", "&x;");
        DlnaDevice d = DlnaXml.parseDescription(xml, "http://192.168.1.20:9197/dmr");
        // Refused, or read without the file: never its content
        if (d != null) {
            assertEquals(-1, d.name.indexOf("root:"));
        }
    }

    @Test
    public void missingUdnFallsBackToTheAddress() {
        DlnaDevice d = DlnaXml.parseDescription(SAMSUNG.replaceAll("<UDN>.*?</UDN>", ""), "http://192.168.1.20:9197/dmr");
        assertNotNull(d);
        assertEquals("location:http://192.168.1.20:9197/dmr", d.udn);
    }

    @Test
    public void soapAnswersAndFaults() {
        String answer = "<s:Envelope xmlns:s=\"x\"><s:Body><u:GetTransportInfoResponse xmlns:u=\"y\">"
                + "<CurrentTransportState>PLAYING</CurrentTransportState></u:GetTransportInfoResponse></s:Body></s:Envelope>";
        assertEquals("PLAYING", DlnaXml.soapValue(answer, "CurrentTransportState"));
        String fault = "<s:Envelope xmlns:s=\"x\"><s:Body><s:Fault><detail><UPnPError><errorCode>705</errorCode>"
                + "</UPnPError></detail></s:Fault></s:Body></s:Envelope>";
        assertEquals(705, DlnaXml.faultCode(fault));
        assertEquals(-1, DlnaXml.faultCode("<html>500</html>"));
    }

    @Test
    public void escapes() {
        assertEquals("a &amp; b &lt;c&gt; &quot;d&quot; &apos;e&apos;", DlnaXml.escape("a & b <c> \"d\" 'e'"));
    }
}

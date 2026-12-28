package app.castbridge.dlna;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import java.io.StringReader;
import java.net.URL;
import java.util.Locale;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

/**
 * Reads what a DLNA TV sends: its device description and SOAP answers. Prefixes are ignored (s:Envelope = Envelope);
 * no DTD or external entity is ever read.
 */
public final class DlnaXml {
    /** The UDN given to a renderer that sent none: this and its address */
    static final String NO_UDN = "location:";

    private DlnaXml() {
    }

    /** @return the document, or null when it is not XML */
    static Document parse(String xml) {
        if (xml == null) {
            return null;
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            trySetFeature(factory, "http://apache.org/xml/features/disallow-doctype-decl", true);
            trySetFeature(factory, "http://xml.org/sax/features/external-general-entities", false);
            trySetFeature(factory, "http://xml.org/sax/features/external-parameter-entities", false);
            factory.setExpandEntityReferences(false);
            factory.setNamespaceAware(false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            return builder.parse(new InputSource(new StringReader(xml.trim())));
        } catch (Exception e) {
            return null;
        }
    }

    private static void trySetFeature(DocumentBuilderFactory factory, String feature, boolean value) {
        try {
            factory.setFeature(feature, value);
        } catch (Exception ignored) {
            // not every parser knows it (Android's does not read DTDs anyway)
        }
    }

    static String localName(Node node) {
        String name = node.getNodeName();
        int colon = name.indexOf(':');
        return colon >= 0 ? name.substring(colon + 1) : name;
    }

    /** Text of the first element named local (any prefix) under root, or null */
    static String first(Node root, String local) {
        if (root == null) {
            return null;
        }
        NodeList all = root instanceof Document ? ((Document) root).getElementsByTagName("*")
                : ((Element) root).getElementsByTagName("*");
        for (int i = 0; i < all.getLength(); i++) {
            Node n = all.item(i);
            if (local.equals(localName(n))) {
                return n.getTextContent() != null ? n.getTextContent().trim() : "";
            }
        }
        return null;
    }

    /** Text of a direct child named local, or null */
    static String child(Node parent, String local) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n.getNodeType() == Node.ELEMENT_NODE && local.equals(localName(n))) {
                return n.getTextContent() != null ? n.getTextContent().trim() : "";
            }
        }
        return null;
    }

    /**
     * The renderer in a device description, read from location: its name, UDN and the control addresses of
     * AVTransport, RenderingControl and ConnectionManager. Every address must be on the same host as location: with
     * one elsewhere the whole description is refused.
     *
     * @return null when there is no AVTransport (not a renderer), or the description is refused or not usable
     */
    public static DlnaDevice parseDescription(String xml, String location) {
        Document doc = parse(xml);
        if (doc == null || location == null) {
            return null;
        }
        String host;
        URL base;
        try {
            URL loc = new URL(location);
            host = loc.getHost();
            base = loc;
            String urlBase = first(doc, "URLBase");
            if (urlBase != null && !urlBase.isEmpty()) {
                URL b = new URL(urlBase);
                if (!host.equalsIgnoreCase(b.getHost()) || !"http".equalsIgnoreCase(b.getProtocol())) {
                    return null;
                }
                base = b;
            }
        } catch (Exception e) {
            return null;
        }

        String avt = null;
        String rc = null;
        String cm = null;
        Node device = null;
        NodeList all = doc.getElementsByTagName("*");
        for (int i = 0; i < all.getLength(); i++) {
            Node service = all.item(i);
            if (!"service".equals(localName(service))) {
                continue;
            }
            String type = child(service, "serviceType");
            String path = child(service, "controlURL");
            if (type == null || path == null || path.isEmpty()) {
                continue;
            }
            String control = resolve(base, path, host);
            if (control == null) {
                return null;
            }
            if (type.contains(":AVTransport:") && avt == null) {
                avt = control;
                // service -> serviceList -> device
                Node list = service.getParentNode();
                device = list != null ? list.getParentNode() : null;
            } else if (type.contains(":RenderingControl:") && rc == null) {
                rc = control;
            } else if (type.contains(":ConnectionManager:") && cm == null) {
                cm = control;
            }
        }
        if (avt == null) {
            return null;
        }
        String name = device != null ? child(device, "friendlyName") : null;
        String udn = device != null ? child(device, "UDN") : null;
        if (name == null || name.isEmpty()) {
            name = first(doc, "friendlyName");
        }
        if (name == null || name.isEmpty()) {
            name = host;
        }
        if (udn == null || udn.isEmpty()) {
            udn = first(doc, "UDN");
        }
        if (udn == null || udn.isEmpty()) {
            udn = NO_UDN + location;
        }
        return new DlnaDevice(udn.trim(), name.trim(), location, avt, rc, cm, host);
    }

    /** controlURL against the base, only when it stays on host over http */
    static String resolve(URL base, String path, String host) {
        if (path == null || path.isEmpty()) {
            return null;
        }
        try {
            URL u = new URL(base, path);
            if (!"http".equals(u.getProtocol().toLowerCase(Locale.ROOT)) || !host.equalsIgnoreCase(u.getHost())) {
                return null;
            }
            return u.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** A value in a SOAP answer, e.g. CurrentTransportState; null when missing */
    public static String soapValue(String xml, String name) {
        return first(parse(xml), name);
    }

    /** The UPnP error code in a SOAP fault, or -1 */
    public static int faultCode(String xml) {
        String code = first(parse(xml), "errorCode");
        try {
            return code != null ? Integer.parseInt(code.trim()) : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Escapes text for XML content and attributes */
    public static String escape(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&': sb.append("&amp;"); break;
                case '<': sb.append("&lt;"); break;
                case '>': sb.append("&gt;"); break;
                case '"': sb.append("&quot;"); break;
                case '\'': sb.append("&apos;"); break;
                default:
                    if (c >= 0x20 || c == '\t' || c == '\n' || c == '\r') {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }
}

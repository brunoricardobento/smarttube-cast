package app.castbridge.dlna;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.charset.Charset;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * UPnP discovery: an M-SEARCH sent to the multicast group from the phone's Wi-Fi address (a Samsung TV answers only
 * that, not one sent to its own address), repeated, then the answers' LOCATION addresses.
 */
public final class Ssdp {
    public static final String GROUP = "239.255.255.250";
    public static final int PORT = 1900;
    public static final String AV_TRANSPORT = "urn:schemas-upnp-org:service:AVTransport:1";
    public static final String MEDIA_RENDERER = "urn:schemas-upnp-org:device:MediaRenderer:1";
    private static final Charset ASCII = Charset.forName("US-ASCII");

    /** Ends a search early */
    public interface Cancel {
        boolean isCancelled();
    }

    private Ssdp() {
    }

    public static String mSearch(String searchTarget) {
        return "M-SEARCH * HTTP/1.1\r\n"
                + "HOST: " + GROUP + ":" + PORT + "\r\n"
                + "MAN: \"ssdp:discover\"\r\n"
                + "MX: 2\r\n"
                + "ST: " + searchTarget + "\r\n"
                + "USER-AGENT: Android UPnP/1.1 SmartTubeCast/1.0\r\n"
                + "\r\n";
    }

    /** Headers of an answer (names in upper case), or null when it is not "HTTP/1.1 200" */
    public static Map<String, String> parseAnswer(String text) {
        if (text == null) {
            return null;
        }
        String[] lines = text.split("\r?\n");
        if (lines.length == 0 || !lines[0].trim().toUpperCase(Locale.ROOT).startsWith("HTTP/1.1 200")) {
            return null;
        }
        Map<String, String> headers = new LinkedHashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon > 0) {
                headers.put(lines[i].substring(0, colon).trim().toUpperCase(Locale.ROOT), lines[i].substring(colon + 1).trim());
            }
        }
        return headers;
    }

    /**
     * The LOCATION of an answer, only when it is an http address on the IP that sent the answer, in a private range
     * (an answer cannot send the phone elsewhere).
     */
    public static String locationOf(String answer, String senderIp) {
        Map<String, String> headers = parseAnswer(answer);
        if (headers == null) {
            return null;
        }
        String location = headers.get("LOCATION");
        if (location == null || !location.regionMatches(true, 0, "http://", 0, 7)) {
            return null;
        }
        String host = DlnaAddress.hostOf(location);
        if (host == null || !host.equals(senderIp) || !DlnaAddress.isPrivateIpv4(host)) {
            return null;
        }
        return location;
    }

    /**
     * Sends the search rounds times, about 600 ms apart, and listens until windowMs after the last one.
     * Blocking: call it on a background thread, with a Wi-Fi multicast lock held.
     *
     * @return the LOCATION addresses heard, without repeats
     */
    public static Set<String> search(String localIp, int rounds, long windowMs, Cancel cancel) throws IOException {
        Set<String> locations = new LinkedHashSet<>();
        InetAddress local = InetAddress.getByName(localIp);
        try (MulticastSocket socket = new MulticastSocket(new InetSocketAddress(local, 0))) {
            try {
                NetworkInterface nif = NetworkInterface.getByInetAddress(local);
                if (nif != null) {
                    socket.setNetworkInterface(nif);
                }
            } catch (IOException ignored) {
            }
            socket.setTimeToLive(4);
            InetSocketAddress group = new InetSocketAddress(InetAddress.getByName(GROUP), PORT);
            byte[] buf = new byte[4096];
            long nextSend = System.currentTimeMillis();
            int sent = 0;
            long end = Long.MAX_VALUE;
            while (!cancel.isCancelled()) {
                long now = System.currentTimeMillis();
                if (sent < rounds && now >= nextSend) {
                    for (String st : new String[] {AV_TRANSPORT, MEDIA_RENDERER}) {
                        byte[] data = mSearch(st).getBytes(ASCII);
                        socket.send(new DatagramPacket(data, data.length, group));
                    }
                    sent++;
                    nextSend = now + 600;
                    if (sent == rounds) {
                        end = now + windowMs;
                    }
                }
                if (now >= end) {
                    break;
                }
                long wait = Math.max(50, Math.min(sent < rounds ? nextSend - now : end - now, 500));
                socket.setSoTimeout((int) wait);
                try {
                    DatagramPacket packet = new DatagramPacket(buf, buf.length);
                    socket.receive(packet);
                    String sender = packet.getAddress() != null ? packet.getAddress().getHostAddress() : null;
                    String location = locationOf(new String(packet.getData(), 0, packet.getLength(), ASCII), sender);
                    if (location != null) {
                        locations.add(location);
                    }
                } catch (SocketTimeoutException ignored) {
                }
            }
        }
        return locations;
    }
}

package app.castbridge.dlna;

import java.net.MalformedURLException;
import java.net.URL;
import java.util.Locale;

/**
 * Addresses a user may type for a DLNA TV: only an IPv4 of a private network (10/8, 172.16/12, 192.168/16), never a
 * name or a public address. Plain, without Android, so it is tested on the JVM.
 */
public final class DlnaAddress {
    /** Samsung's renderer description */
    public static final String SAMSUNG_PATH = ":9197/dmr";

    private DlnaAddress() {
    }

    /** "192.168.1.50": four parts 0..255, no leading zeros, in a private range */
    public static boolean isPrivateIpv4(String s) {
        int[] p = parseIpv4(s);
        if (p == null) {
            return false;
        }
        return p[0] == 10 || (p[0] == 172 && p[1] >= 16 && p[1] <= 31) || (p[0] == 192 && p[1] == 168);
    }

    static int[] parseIpv4(String s) {
        if (s == null) {
            return null;
        }
        String[] parts = s.split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        int[] out = new int[4];
        for (int i = 0; i < 4; i++) {
            String part = parts[i];
            if (part.isEmpty() || part.length() > 3 || (part.length() > 1 && part.charAt(0) == '0')) {
                return null;
            }
            for (int j = 0; j < part.length(); j++) {
                if (part.charAt(j) < '0' || part.charAt(j) > '9') {
                    return null;
                }
            }
            out[i] = Integer.parseInt(part);
            if (out[i] > 255) {
                return null;
            }
        }
        return out;
    }

    /** The description address tried first for an IP: Samsung's */
    public static String samsungDescription(String ip) {
        return "http://" + ip + SAMSUNG_PATH;
    }

    /**
     * A full description address typed by the user: http, a private IPv4 host (the same as requiredIp when given), a
     * valid port, a path, no user name.
     *
     * @return the address, or null when it is not accepted
     */
    public static String checkDescriptionUrl(String input, String requiredIp) {
        if (input == null) {
            return null;
        }
        String s = input.trim();
        URL url;
        try {
            url = new URL(s);
        } catch (MalformedURLException e) {
            return null;
        }
        if (!"http".equals(url.getProtocol().toLowerCase(Locale.ROOT)) || url.getUserInfo() != null) {
            return null;
        }
        String host = url.getHost();
        if (!isPrivateIpv4(host) || (requiredIp != null && !requiredIp.equals(host))) {
            return null;
        }
        int port = url.getPort();
        if (port == 0 || port > 65535) {
            return null;
        }
        String path = url.getFile();
        if (path == null || path.length() < 2) {
            return null;
        }
        return s;
    }

    /** The host of an http address, or null */
    public static String hostOf(String address) {
        try {
            return new URL(address).getHost();
        } catch (MalformedURLException e) {
            return null;
        }
    }
}

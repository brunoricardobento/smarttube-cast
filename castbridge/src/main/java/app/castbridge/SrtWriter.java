package app.castbridge;

/**
 * WebVTT (already cleaned by {@link VttCleaner}) to SubRip, the format DLNA TVs (Samsung) read: numbered cues,
 * "00:00:01,000 --> 00:00:02,500", only i/b/u tags kept.
 */
public final class SrtWriter {
    private SrtWriter() {
    }

    public static String fromVtt(String vtt) {
        StringBuilder out = new StringBuilder();
        if (vtt == null) {
            return "";
        }
        String[] blocks = vtt.replace("\r\n", "\n").replace('\r', '\n').split("\n\n+");
        int n = 0;
        for (String block : blocks) {
            String[] lines = block.split("\n");
            int timing = -1;
            for (int i = 0; i < lines.length; i++) {
                if (lines[i].contains("-->")) {
                    timing = i;
                    break;
                }
            }
            if (timing < 0) {
                continue;
            }
            String[] parts = lines[timing].trim().split("\\s+");
            if (parts.length < 3) {
                continue;
            }
            String start = time(parts[0]);
            String end = time(parts[2]);
            if (start == null || end == null) {
                continue;
            }
            StringBuilder text = new StringBuilder();
            for (int i = timing + 1; i < lines.length; i++) {
                String line = tags(lines[i]).trim();
                if (!line.isEmpty()) {
                    if (text.length() > 0) {
                        text.append('\n');
                    }
                    text.append(line);
                }
            }
            if (text.length() == 0) {
                continue;
            }
            out.append(++n).append('\n').append(start).append(" --> ").append(end).append('\n')
                    .append(text).append("\n\n");
        }
        return out.toString();
    }

    /** "01:02.500" or "00:01:02.500" -> "00:01:02,500"; null when not a time */
    static String time(String t) {
        String[] p = t.split(":");
        if (p.length < 2 || p.length > 3) {
            return null;
        }
        String secPart = p[p.length - 1];
        int dot = secPart.indexOf('.');
        String sec = dot >= 0 ? secPart.substring(0, dot) : secPart;
        String ms = dot >= 0 ? secPart.substring(dot + 1) : "000";
        try {
            int h = p.length == 3 ? Integer.parseInt(p[0]) : 0;
            int m = Integer.parseInt(p[p.length - 2]);
            int s = Integer.parseInt(sec);
            int millis = Integer.parseInt((ms + "000").substring(0, 3));
            return String.format(java.util.Locale.ROOT, "%02d:%02d:%02d,%03d", h, m, s, millis);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Keeps <i> <b> <u>, drops other tags (<c>, <v Name>, timestamps), decodes the usual entities */
    static String tags(String line) {
        String s = line.replaceAll("<(/?)([ibu])(\\.[^>]*)?>", "\u0001$1$2\u0002")
                .replaceAll("<[^>]*>", "")
                .replace('\u0001', '<').replace('\u0002', '>');
        return s.replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ").replace("&amp;", "&");
    }
}

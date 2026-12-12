package app.castbridge;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Makes YouTube's WebVTT easy on the Chromecast: no word-by-word timing tags, no left-aligned positions, and for
 * automatic captions no line repeated from the cue before (YouTube rolls each line up into the next cue).
 */
public final class VttCleaner {
    private VttCleaner() {
    }

    public static String clean(String vtt, boolean auto) {
        if (vtt == null) {
            return "WEBVTT\n";
        }
        String[] blocks = vtt.replace("\r\n", "\n").replace('\r', '\n').split("\n\n+");
        StringBuilder out = new StringBuilder("WEBVTT\n\n");
        Set<String> previous = new HashSet<>();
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
                continue; // header, STYLE, NOTE...
            }
            String[] times = lines[timing].trim().split("\\s+");
            if (times.length < 3) {
                continue;
            }
            List<String> text = new ArrayList<>();
            for (int i = timing + 1; i < lines.length; i++) {
                String line = stripTags(lines[i]).trim();
                if (!line.isEmpty()) {
                    text.add(line);
                }
            }
            List<String> shown = new ArrayList<>();
            for (String line : text) {
                if (!auto || !previous.contains(line)) {
                    shown.add(line);
                }
            }
            if (auto) {
                previous = new HashSet<>(text);
                if (duration(times[0], times[2]) < 50) {
                    continue; // YouTube's 10 ms bridge cues
                }
            }
            if (shown.isEmpty()) {
                continue;
            }
            out.append(times[0]).append(" --> ").append(times[2]).append('\n');
            for (String line : shown) {
                out.append(line).append('\n');
            }
            out.append('\n');
        }
        return out.toString();
    }

    static String stripTags(String line) {
        return line.replaceAll("<\\d{1,2}:\\d{2}(:\\d{2})?[.,]\\d{3}>", "").replaceAll("</?c(\\.[\\w.]+)?>", "");
    }

    /** ms between two "hh:mm:ss.mmm" / "mm:ss.mmm" stamps, -1 if unreadable */
    static long duration(String from, String to) {
        long a = millis(from);
        long b = millis(to);
        return a < 0 || b < 0 ? -1 : b - a;
    }

    static long millis(String stamp) {
        try {
            String[] parts = stamp.replace(',', '.').split(":");
            double seconds = Double.parseDouble(parts[parts.length - 1]);
            long minutes = Long.parseLong(parts[parts.length - 2]);
            long hours = parts.length > 2 ? Long.parseLong(parts[0]) : 0;
            return Math.round(((hours * 60 + minutes) * 60 + seconds) * 1000);
        } catch (RuntimeException e) {
            return -1;
        }
    }

    static List<String> lines(String s) {
        return Arrays.asList(s.split("\n"));
    }
}

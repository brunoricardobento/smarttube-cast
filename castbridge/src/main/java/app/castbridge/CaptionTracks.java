package app.castbridge;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Which of a video's subtitles a Chromecast is told about when it opens the video. SmartTube lists every language
 * YouTube can translate to (about 150), and a Chromecast v2 sets all of them up before it starts: measured on one,
 * 18 s with 157 tracks and 8 s with none. The rest stay in the phone's list; choosing one opens the video again.
 */
final class CaptionTracks {
    /** Some videos have dozens of subtitles made by people */
    static final int MAX = 10;

    private CaptionTracks() {
    }

    /** Indexes in captions, in order: the video's own subtitles (up to {@link #MAX}) and the active one (-1: none) */
    static Set<Integer> toDeclare(List<Caption> captions, int active) {
        Set<Integer> result = new TreeSet<>();
        Set<String> urls = new HashSet<>(); // a "translation" into its own language is the same track again
        for (int i = 0; i < captions.size() && result.size() < MAX; i++) {
            if (!captions.get(i).isTranslation() && urls.add(captions.get(i).url)) {
                result.add(i);
            }
        }
        if (active >= 0 && active < captions.size()) {
            result.add(active);
        }
        return result;
    }
}

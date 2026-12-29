package app.castbridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;

public class CaptionTracksTest {
    private static final String URL = "https://www.youtube.com/api/timedtext?v=x&fmt=vtt&lang=en";

    private static Caption own(String language) {
        return new Caption(language, language, URL + "&name=" + language, false);
    }

    private static Caption translated(String language) {
        return new Caption(language, language, URL + "&tlang=" + language, true);
    }

    private static List<Integer> declared(List<Caption> captions, int active) {
        return new ArrayList<>(CaptionTracks.toDeclare(captions, active));
    }

    /** One automatic track and a translation of it into every language, as SmartTube gives them */
    private static List<Caption> automaticOnly() {
        List<Caption> captions = new ArrayList<>();
        captions.add(new Caption("en", "English*", URL + "&kind=asr", true));
        for (int i = 0; i < 156; i++) {
            captions.add(translated("l" + i));
        }
        return captions;
    }

    @Test
    public void translationsAreNotDeclared() {
        assertEquals(Arrays.asList(0), declared(automaticOnly(), -1));
    }

    @Test
    public void theActiveTranslationIs() {
        assertEquals(Arrays.asList(0, 80), declared(automaticOnly(), 80));
    }

    @Test
    public void theVideosOwnAre() {
        List<Caption> captions = Arrays.asList(own("en"), own("pt"), translated("fr"), own("es"));
        assertEquals(Arrays.asList(0, 1, 3), declared(captions, -1));
        assertEquals("not twice", Arrays.asList(0, 1, 3), declared(captions, 1));
    }

    /** SmartTube also lists the original language among the translations, with the original's address */
    @Test
    public void theSameTrackOnce() {
        List<Caption> captions = automaticOnly();
        captions.set(71, new Caption("en", "English*", captions.get(0).url, true));
        assertEquals(Arrays.asList(0), declared(captions, -1));
    }

    @Test
    public void notTooManyOfThem() {
        List<Caption> captions = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            captions.add(own("l" + i));
        }
        assertEquals(CaptionTracks.MAX, declared(captions, -1).size());
        assertEquals(CaptionTracks.MAX + 1, declared(captions, 39).size());
        assertTrue(CaptionTracks.toDeclare(captions, 39).contains(39));
    }

    @Test
    public void none() {
        assertEquals(new TreeSet<Integer>(), CaptionTracks.toDeclare(new ArrayList<>(), -1));
        assertEquals("an index that does not exist", new TreeSet<Integer>(), CaptionTracks.toDeclare(new ArrayList<>(), 3));
    }
}

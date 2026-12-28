package app.castbridge;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class VideoHandOffTest {
    private final VideoHandOff handOff = new VideoHandOff();

    @Test
    public void theSentVideoOpensTheListOnce() {
        handOff.arrived("aaaaaaaaaaa", 1_000);
        assertTrue(handOff.take("aaaaaaaaaaa", 4_000));
        assertFalse("loaded again, e.g. another quality", handOff.take("aaaaaaaaaaa", 5_000));
    }

    @Test
    public void videosOpenedInTheAppDoNot() {
        assertFalse(handOff.take("aaaaaaaaaaa", 1_000));
        assertFalse(handOff.take(null, 1_000));
    }

    @Test
    public void theVideoThatWasPlayingIsNotTheOneSent() {
        handOff.arrived("bbbbbbbbbbb", 1_000);
        assertFalse(handOff.take("aaaaaaaaaaa", 1_500));
        assertFalse(handOff.take(null, 1_500));
        assertTrue(handOff.take("bbbbbbbbbbb", 3_000));
    }

    @Test
    public void onlyTheLastOneSent() {
        handOff.arrived("aaaaaaaaaaa", 1_000);
        handOff.arrived("bbbbbbbbbbb", 2_000);
        assertFalse(handOff.take("aaaaaaaaaaa", 3_000));
        assertTrue(handOff.take("bbbbbbbbbbb", 3_000));
    }

    @Test
    public void openingTheAppNormallyForgetsIt() {
        handOff.arrived("aaaaaaaaaaa", 1_000);
        handOff.arrived(null, 2_000);
        assertFalse(handOff.take("aaaaaaaaaaa", 3_000));
    }

    @Test
    public void tooLate() {
        handOff.arrived("aaaaaaaaaaa", 1_000);
        assertFalse(handOff.take("aaaaaaaaaaa", 1_001 + VideoHandOff.VALID_MS));
        assertFalse(handOff.take("aaaaaaaaaaa", 2_000));
    }
}

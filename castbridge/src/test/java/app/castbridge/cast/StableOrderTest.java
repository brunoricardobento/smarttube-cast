package app.castbridge.cast;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class StableOrderTest {
    private final StableOrder order = new StableOrder();

    /** Rows sorted by name; "!" marks one that is not answering */
    private String show(String... rows) {
        List<String> keys = new ArrayList<>();
        List<Boolean> last = new ArrayList<>();
        for (String row : rows) {
            keys.add(row.replace("!", ""));
            last.add(row.endsWith("!"));
        }
        StringBuilder sb = new StringBuilder();
        for (int i : order.order(keys, last)) {
            sb.append(rows[i]).append(' ');
        }
        return sb.toString().trim();
    }

    @Test
    public void silentOnesGoLast() {
        assertEquals("+ bedroom kitchen attic!", show("+", "attic!", "bedroom", "kitchen"));
    }

    @Test
    public void nothingMovesWhileOpen() {
        assertEquals("+ kitchen", show("+", "kitchen"));
        assertEquals("a new one goes to the end", "+ kitchen bedroom", show("+", "bedroom", "kitchen"));
        assertEquals("+ kitchen bedroom attic!", show("+", "attic!", "bedroom", "kitchen"));
        assertEquals("answering again, in the same place", "+ kitchen bedroom attic", show("+", "attic", "bedroom", "kitchen"));
        assertEquals("silent now, in the same place", "+ kitchen! bedroom attic", show("+", "attic", "bedroom", "kitchen!"));
    }

    @Test
    public void oneThatWentAndCameBackKeepsItsPlace() {
        show("a", "b", "c");
        assertEquals("a c", show("a", "c"));
        assertEquals("a b c", show("a", "b", "c"));
        assertEquals(Arrays.asList(), order.order(new ArrayList<>(), new ArrayList<>()));
    }
}

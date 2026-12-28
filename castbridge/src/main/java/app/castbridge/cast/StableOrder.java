package app.castbridge.cast;

import java.util.ArrayList;
import java.util.List;

/**
 * The order of a list that is open: a row keeps its place, a new one goes to the end, so that nothing moves under the
 * finger. Plain Java (tested).
 */
final class StableOrder {
    private final List<String> mKeys = new ArrayList<>();

    /**
     * @param keys the rows, as sorted when they are all new
     * @param last which of them go after the others when they are new
     * @return the positions in keys, in the order to show
     */
    List<Integer> order(List<String> keys, List<Boolean> last) {
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < keys.size(); i++) {
                if (last.get(i) == (pass == 1) && !mKeys.contains(keys.get(i))) {
                    mKeys.add(keys.get(i));
                }
            }
        }
        List<Integer> out = new ArrayList<>();
        for (String key : mKeys) {
            for (int i = 0; i < keys.size(); i++) {
                if (keys.get(i).equals(key)) {
                    out.add(i);
                }
            }
        }
        return out;
    }
}

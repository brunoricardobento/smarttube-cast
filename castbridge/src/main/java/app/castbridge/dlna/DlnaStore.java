package app.castbridge.dlna;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/** The remembered TVs, one per line: description address, name, UDN (lines of older versions have no UDN) */
final class DlnaStore implements DlnaFinder.Store {
    private static final String PREFS = "castbridge_dlna";
    private static final String KEY = "saved";

    private final SharedPreferences mPrefs;

    DlnaStore(Context context) {
        mPrefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    @Override
    public List<DlnaFinder.Saved> list() {
        return parse(mPrefs.getString(KEY, ""));
    }

    @Override
    public void put(DlnaFinder.Saved tv) {
        List<DlnaFinder.Saved> all = without(tv.url);
        all.add(tv);
        save(all);
    }

    @Override
    public void remove(String url) {
        save(without(url));
    }

    private List<DlnaFinder.Saved> without(String url) {
        List<DlnaFinder.Saved> out = new ArrayList<>();
        for (DlnaFinder.Saved s : list()) {
            if (!s.url.equals(url)) {
                out.add(s);
            }
        }
        return out;
    }

    private void save(List<DlnaFinder.Saved> all) {
        mPrefs.edit().putString(KEY, format(all)).apply();
    }

    static List<DlnaFinder.Saved> parse(String raw) {
        List<DlnaFinder.Saved> out = new ArrayList<>();
        for (String line : raw.split("\n")) {
            String[] parts = line.split("\t");
            if (parts.length >= 2 && !parts[0].isEmpty()) {
                out.add(new DlnaFinder.Saved(parts.length > 2 && !parts[2].isEmpty() ? parts[2] : null, parts[1], parts[0]));
            }
        }
        return out;
    }

    static String format(List<DlnaFinder.Saved> all) {
        StringBuilder sb = new StringBuilder();
        for (DlnaFinder.Saved s : all) {
            sb.append(clean(s.url)).append('\t').append(clean(s.name)).append('\t').append(s.udn != null ? clean(s.udn) : "")
                    .append('\n');
        }
        return sb.toString();
    }

    private static String clean(String s) {
        return s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }
}

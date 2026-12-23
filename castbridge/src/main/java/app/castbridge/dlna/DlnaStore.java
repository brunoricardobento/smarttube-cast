package app.castbridge.dlna;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.LinkedHashMap;
import java.util.Map;

/** TVs added by their address: description address -> name. Checked again on every search. */
final class DlnaStore {
    private static final String PREFS = "castbridge_dlna";
    private static final String KEY = "saved";

    private final SharedPreferences mPrefs;

    DlnaStore(Context context) {
        mPrefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    synchronized Map<String, String> list() {
        Map<String, String> out = new LinkedHashMap<>();
        String raw = mPrefs.getString(KEY, "");
        for (String line : raw.split("\n")) {
            int tab = line.indexOf('\t');
            if (tab > 0) {
                out.put(line.substring(0, tab), line.substring(tab + 1));
            }
        }
        return out;
    }

    synchronized void put(String descriptionUrl, String name) {
        Map<String, String> all = list();
        all.put(descriptionUrl, name.replace('\t', ' ').replace('\n', ' '));
        save(all);
    }

    synchronized void remove(String descriptionUrl) {
        Map<String, String> all = list();
        all.remove(descriptionUrl);
        save(all);
    }

    private void save(Map<String, String> all) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : all.entrySet()) {
            sb.append(e.getKey()).append('\t').append(e.getValue()).append('\n');
        }
        mPrefs.edit().putString(KEY, sb.toString()).apply();
    }
}

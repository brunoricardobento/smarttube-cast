package app.castbridge;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * The quality favourites and which one each Cast device uses (remembered by the device's name). Unknown devices get
 * the built-in Chromecast v2 one.
 */
public final class QualityPrefs {
    private static final String PREFS = "castbridge_quality";
    private static final String KEY_PRESETS = "presets";
    private static final String KEY_DEVICES = "devices";
    private static final String KEY_DASH = "dash";
    private static final String KEY_CAPTIONS = "captions";

    private final SharedPreferences mPrefs;

    public QualityPrefs(Context context) {
        mPrefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /**
     * DASH (tracks apart + manifest) for Chromecast / Android TV: on by default, it plays without stalls where the
     * single MP4 stalls. Off only for DLNA renderers, which need the single file.
     */
    public boolean isDash() {
        return mPrefs.getBoolean(KEY_DASH, true);
    }

    public void setDash(boolean dash) {
        mPrefs.edit().putBoolean(KEY_DASH, dash).apply();
    }

    /** Subtitle language on the TV ("" = off), for every video */
    public String getCaptionLanguage() {
        return mPrefs.getString(KEY_CAPTIONS, "");
    }

    public void setCaptionLanguage(String language) {
        mPrefs.edit().putString(KEY_CAPTIONS, language != null ? language : "").apply();
    }

    /** The built-in one first, then the user's in the order they were made */
    public synchronized List<QualityPreset> list() {
        List<QualityPreset> list = new ArrayList<>();
        list.add(QualityPreset.builtIn());
        try {
            JSONArray array = new JSONArray(mPrefs.getString(KEY_PRESETS, "[]"));
            for (int i = 0; i < array.length(); i++) {
                QualityPreset p = QualityPreset.fromJson(array.getJSONObject(i));
                if (!p.id.isEmpty() && !p.isBuiltIn()) {
                    list.add(p);
                }
            }
        } catch (JSONException e) {
            // broken: start over with the built-in one
        }
        return Collections.unmodifiableList(list);
    }

    public synchronized QualityPreset get(String id) {
        for (QualityPreset p : list()) {
            if (p.id.equals(id)) {
                return p;
            }
        }
        return QualityPreset.builtIn();
    }

    public synchronized QualityPreset add(String name, QualityPreset.Codec codec, int maxHeight, int maxFps) {
        QualityPreset p = new QualityPreset(UUID.randomUUID().toString(), name, codec, maxHeight, maxFps);
        List<QualityPreset> list = new ArrayList<>(list());
        list.add(p);
        save(list);
        return p;
    }

    public synchronized void rename(String id, String name) {
        List<QualityPreset> list = new ArrayList<>(list());
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id.equals(id) && !list.get(i).isBuiltIn()) {
                list.set(i, list.get(i).renamed(name));
            }
        }
        save(list);
    }

    public synchronized void delete(String id) {
        if (QualityPreset.BUILT_IN_ID.equals(id)) {
            return;
        }
        List<QualityPreset> list = new ArrayList<>(list());
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).id.equals(id)) {
                list.remove(i);
            }
        }
        save(list);
        // Devices that used it go back to the built-in one
        JSONObject devices = devices();
        List<String> names = new ArrayList<>();
        for (java.util.Iterator<String> it = devices.keys(); it.hasNext(); ) {
            names.add(it.next());
        }
        for (String device : names) {
            if (id.equals(devices.optString(device))) {
                devices.remove(device);
            }
        }
        mPrefs.edit().putString(KEY_DEVICES, devices.toString()).apply();
    }

    /**
     * The favourite this device uses. Device name "" = the choice made before connecting, which is also what devices
     * without a choice of their own use (the built-in one when there is none).
     */
    public synchronized QualityPreset forDevice(String deviceName) {
        JSONObject devices = devices();
        String id = devices.optString(key(deviceName), devices.optString("", QualityPreset.BUILT_IN_ID));
        return get(id);
    }

    public synchronized void setForDevice(String deviceName, String presetId) {
        JSONObject devices = devices();
        try {
            devices.put(key(deviceName), presetId);
        } catch (JSONException e) {
            return;
        }
        mPrefs.edit().putString(KEY_DEVICES, devices.toString()).apply();
    }

    private JSONObject devices() {
        try {
            return new JSONObject(mPrefs.getString(KEY_DEVICES, "{}"));
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    private void save(List<QualityPreset> list) {
        JSONArray array = new JSONArray();
        for (QualityPreset p : list) {
            if (p.isBuiltIn()) {
                continue;
            }
            try {
                array.put(p.toJson());
            } catch (JSONException e) {
                // skip
            }
        }
        mPrefs.edit().putString(KEY_PRESETS, array.toString()).apply();
    }

    private static String key(String deviceName) {
        return deviceName != null ? deviceName : "";
    }
}

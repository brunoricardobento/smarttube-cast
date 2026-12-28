package app.castbridge;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;

/**
 * The quality each Cast device uses (one of QualityPreset.choices(), remembered by the device's name). Unknown devices
 * get the Chromecast v2 one.
 */
public final class QualityPrefs {
    private static final String PREFS = "castbridge_quality";
    private static final String KEY_PRESETS = "presets";
    private static final String KEY_DEVICES = "devices";
    private static final String KEY_DASH = "dash";
    private static final String KEY_CAPTIONS = "captions";
    private static final String KEY_TV_FOR_SENT = "tv_for_sent";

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

    /** The list of TVs opens by itself for a video another app sent (phones and tablets only) */
    public boolean isTvAskedForSentVideo() {
        return mPrefs.getBoolean(KEY_TV_FOR_SENT, true);
    }

    public void setTvAskedForSentVideo(boolean ask) {
        mPrefs.edit().putBoolean(KEY_TV_FOR_SENT, ask).apply();
    }

    /** The fixed choices (QualityPreset.choices()), lowest first */
    public List<QualityPreset> list() {
        return QualityPreset.choices();
    }

    /**
     * The choice with this id. An id from an older version (a user favourite) becomes the choice with the same codec,
     * height and frame rate, or the Chromecast v2 one.
     */
    public synchronized QualityPreset get(String id) {
        for (QualityPreset p : list()) {
            if (p.id.equals(id)) {
                return p;
            }
        }
        try {
            JSONArray old = new JSONArray(mPrefs.getString(KEY_PRESETS, "[]"));
            for (int i = 0; i < old.length(); i++) {
                QualityPreset o = QualityPreset.fromJson(old.getJSONObject(i));
                if (!o.id.equals(id)) {
                    continue;
                }
                for (QualityPreset p : list()) {
                    if (p.codec == o.codec && p.maxHeight == o.maxHeight && p.maxFps == o.maxFps) {
                        return p;
                    }
                }
            }
        } catch (JSONException e) {
            // ignore
        }
        return QualityPreset.builtIn();
    }

    /** Whether this device already has a choice of its own (else it is asked once, the first time) */
    public synchronized boolean hasChoice(String deviceName) {
        return deviceName != null && !deviceName.isEmpty() && devices().has(deviceName);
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

    private static String key(String deviceName) {
        return deviceName != null ? deviceName : "";
    }
}

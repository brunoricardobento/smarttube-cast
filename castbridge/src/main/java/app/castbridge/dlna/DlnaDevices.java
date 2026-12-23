package app.castbridge.dlna;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The TVs found, one per UDN: a TV that answers both searches, or is found and also added by its address, shows once.
 * A TV not heard from for a while is dropped, unless it is the one in use. Main thread; plain Java (tested).
 */
public final class DlnaDevices {
    private static final class Entry {
        final DlnaDevice device;
        long seenAt;

        Entry(DlnaDevice device, long seenAt) {
            this.device = device;
            this.seenAt = seenAt;
        }
    }

    private final Map<String, Entry> mByUdn = new LinkedHashMap<>();

    /** @return true when the list changed (a new TV) */
    public boolean put(DlnaDevice device, long now) {
        Entry e = mByUdn.get(device.udn);
        if (e == null) {
            mByUdn.put(device.udn, new Entry(device, now));
            return true;
        }
        e.seenAt = now; // the first address found is kept
        return false;
    }

    public DlnaDevice get(String udn) {
        Entry e = mByUdn.get(udn);
        return e != null ? e.device : null;
    }

    /** Drops TVs not seen for maxAgeMs, except keepUdn. @return true when the list changed */
    public boolean forget(long now, long maxAgeMs, String keepUdn) {
        boolean changed = false;
        for (Map.Entry<String, Entry> e : new ArrayList<>(mByUdn.entrySet())) {
            if (now - e.getValue().seenAt > maxAgeMs && !e.getKey().equals(keepUdn)) {
                mByUdn.remove(e.getKey());
                changed = true;
            }
        }
        return changed;
    }

    /** Drops the TVs at this description address, except keepUdn */
    public boolean removeByDescription(String descriptionUrl, String keepUdn) {
        boolean changed = false;
        for (Map.Entry<String, Entry> e : new ArrayList<>(mByUdn.entrySet())) {
            if (e.getValue().device.descriptionUrl.equals(descriptionUrl) && !e.getKey().equals(keepUdn)) {
                mByUdn.remove(e.getKey());
                changed = true;
            }
        }
        return changed;
    }

    public List<DlnaDevice> all() {
        List<DlnaDevice> out = new ArrayList<>();
        for (Entry e : mByUdn.values()) {
            out.add(e.device);
        }
        return out;
    }

    public int size() {
        return mByUdn.size();
    }
}

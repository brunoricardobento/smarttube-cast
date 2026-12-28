package app.castbridge.dlna;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;

/**
 * Which DLNA TVs to list. While the list is open, every few seconds: a search on the network, and at the same time each
 * remembered TV is asked directly (a Samsung can stop answering the search and still answer at its address).
 *
 * A TV is its UDN. It is remembered once it played a video, or when it was added by its IP. A remembered TV that does
 * not answer stays in the list, as "not answering"; its address changes only when the old one no longer answers.
 *
 * All on the main thread, the network apart. Plain Java, with the clock, the network and the storage given (tested).
 */
public final class DlnaFinder {
    static final long SEARCH_EVERY_MS = 6_000;
    /** The whole time a TV has to answer, whatever it does with the connection */
    static final long ANSWER_LIMIT_MS = 5_000;
    /** A TV that was answering is shown as not answering after this many failures in a row */
    static final int FAILURES = 2;
    /** Answered longer ago than this: asked again before it is listed; one that is not remembered is dropped */
    static final long FORGET_MS = 5 * 60_000;

    /** A remembered TV; udn is null when an older version saved it */
    public static final class Saved {
        public final String udn;
        public final String name;
        public final String url;

        public Saved(String udn, String name, String url) {
            this.udn = udn;
            this.name = name;
            this.url = url;
        }
    }

    public interface Store {
        List<Saved> list();

        /** One per address */
        void put(Saved tv);

        void remove(String url);
    }

    public interface Search {
        /** Network thread, blocking. @return description addresses, each on the IP that answered */
        Collection<String> search(Ssdp.Cancel cancel) throws IOException;
    }

    public interface Host {
        /** False while the list is open but not on screen (the app is in the background) */
        boolean isListVisible();

        void onChanged();
    }

    /** Gets the TV, or null: no answer in time, or another device at that address */
    public interface Answer {
        void on(DlnaDevice device);
    }

    /** One row of the list */
    public static final class Tv {
        /** Does not change while the app runs */
        public final String id;
        public final String name;
        public final String url;
        /** Null when it is not answering */
        public final DlnaDevice device;

        Tv(String id, String name, String url, DlnaDevice device) {
            this.id = id;
            this.name = name;
            this.url = url;
            this.device = device;
        }
    }

    private static final class Entry {
        final String id;
        String udn;
        String name;
        String url;
        DlnaDevice device;
        boolean saved;
        /** Neither answering nor silent: not known yet, so not listed */
        boolean answering;
        boolean silent;
        int failures;
        long seenAt;

        Entry(String id, String udn, String name, String url) {
            this.id = id;
            this.udn = udn;
            this.name = name;
            this.url = url;
        }
    }

    private final DlnaHttp mHttp;
    private final Executor mNet;
    private final DlnaRenderer.Clock mMain;
    private final Store mStore;
    private final Search mSearch;
    private final Host mHost;
    private final List<Entry> mEntries = new ArrayList<>();
    private final Set<String> mAsking = new HashSet<>(); // addresses being asked
    private final Set<String> mMoving = new HashSet<>(); // UDNs heard at another address, the old one being asked
    private final Runnable mTick = this::tick;
    private volatile int mOpening;
    private boolean mOpen;
    private boolean mSearching;
    private String mConnectedUdn;

    /** @param net must run its tasks in parallel: a TV that is off must not delay the others */
    public DlnaFinder(DlnaHttp http, Executor net, DlnaRenderer.Clock main, Store store, Search search, Host host) {
        mHttp = http;
        mNet = net;
        mMain = main;
        mStore = store;
        mSearch = search;
        mHost = host;
        for (Saved s : store.list()) {
            if (s.udn != null && byUdn(s.udn) != null) {
                store.remove(s.url); // the same TV, saved twice
                continue;
            }
            Entry e = new Entry(s.udn != null ? s.udn : "url:" + s.url, s.udn, s.name, s.url);
            e.saved = true;
            mEntries.add(e);
        }
    }

    // --- the list ---

    /** The list opened: searches now, then every few seconds until {@link #close} */
    public void open() {
        close();
        mOpen = true;
        long now = mMain.now();
        for (Entry e : mEntries) {
            if (!inUse(e) && (!e.answering || now - e.seenAt > FORGET_MS)) {
                e.answering = false;
                e.silent = false;
                e.failures = 0;
            }
        }
        dropOld();
        mHost.onChanged();
        round();
    }

    public void close() {
        mOpen = false;
        mOpening++; // ends the search under way
        mMain.cancel(mTick);
    }

    /** The TVs to show: those answering, and the remembered ones known not to answer */
    public List<Tv> list() {
        List<Tv> out = new ArrayList<>();
        for (Entry e : mEntries) {
            if (e.answering || e.silent) {
                out.add(new Tv(e.id, e.name, e.url, e.answering ? e.device : null));
            }
        }
        return out;
    }

    /** The TV of a row, or null when it is not answering */
    public DlnaDevice device(String id) {
        Entry e = byId(id);
        return e != null && e.answering ? e.device : null;
    }

    private void tick() {
        if (!mOpen) {
            return;
        }
        if (mHost.isListVisible()) {
            round();
        } else {
            mMain.postDelayed(mTick, SEARCH_EVERY_MS);
        }
    }

    private void round() {
        mMain.postDelayed(mTick, SEARCH_EVERY_MS);
        if (dropOld()) {
            mHost.onChanged();
        }
        for (Entry e : new ArrayList<>(mEntries)) {
            if (e.saved && !inUse(e)) {
                askSaved(e);
            }
        }
        search();
    }

    private boolean dropOld() {
        long now = mMain.now();
        boolean changed = false;
        for (Entry e : new ArrayList<>(mEntries)) {
            if (!e.saved && !inUse(e) && (!e.answering || now - e.seenAt > FORGET_MS)) {
                mEntries.remove(e);
                changed = true;
            }
        }
        return changed;
    }

    // --- remembered TVs ---

    /** This TV played a video: remembered from now on */
    public void remember(DlnaDevice device) {
        if (!hasUdn(device)) {
            return; // it could not be recognised later
        }
        Entry e = byUdn(device.udn);
        if (e == null) {
            e = add(device);
        }
        if (!e.saved) {
            e.saved = true;
            mStore.put(new Saved(e.udn, e.name, e.url));
        }
    }

    /** Added by its IP: listed and remembered */
    public void addByAddress(DlnaDevice device) {
        found(device);
        remember(device);
    }

    public List<Tv> remembered() {
        List<Tv> out = new ArrayList<>();
        for (Entry e : mEntries) {
            if (e.saved) {
                out.add(new Tv(e.id, e.name, e.url, e.answering ? e.device : null));
            }
        }
        return out;
    }

    /** Deletes what was saved. The TV leaves the list too, unless it is answering. */
    public void forget(String id) {
        Entry e = byId(id);
        if (e == null || !e.saved) {
            return;
        }
        e.saved = false;
        mStore.remove(e.url);
        if (!e.answering && !inUse(e)) {
            mEntries.remove(e);
        }
        mHost.onChanged();
    }

    /** The TV in use (null: none): kept in the list, and not asked */
    public void setInUse(String udn) {
        mConnectedUdn = udn;
        Entry e = udn != null ? byUdn(udn) : null;
        if (e != null) {
            e.seenAt = mMain.now();
        }
        mHost.onChanged();
    }

    /** Before casting: reads the TV's description again. It must still be the same TV. */
    public void confirm(final DlnaDevice device, final Answer answer) {
        describe(device.descriptionUrl, fresh -> {
            boolean same = fresh != null && fresh.udn.equals(device.udn);
            Entry e = byUdn(device.udn);
            if (e != null) {
                if (same) {
                    answered(e, fresh);
                } else {
                    e.failures = FAILURES; // no need to wait for another failure
                    failed(e, device.descriptionUrl);
                }
            }
            answer.on(same ? fresh : null);
        });
    }

    // --- answers ---

    private void askSaved(final Entry e) {
        final String url = e.url;
        if (!mAsking.add(url)) {
            return;
        }
        describe(url, device -> {
            mAsking.remove(url);
            if (device != null && (e.udn == null || e.udn.equals(device.udn))) {
                answered(e, device);
            } else {
                failed(e, url); // no answer, or another device has its IP now
            }
        });
    }

    private void search() {
        if (mSearching) {
            return;
        }
        mSearching = true;
        final int opening = mOpening;
        mNet.execute(() -> {
            final List<String> locations = new ArrayList<>();
            try {
                locations.addAll(mSearch.search(() -> opening != mOpening));
            } catch (IOException | RuntimeException ignored) {
                // no network: the next round tells
            }
            mMain.post(() -> {
                mSearching = false;
                if (opening == mOpening) {
                    for (String location : locations) {
                        heard(location);
                    }
                } else if (mOpen) {
                    search(); // closed and opened again meanwhile
                }
            });
        });
    }

    private void heard(final String location) {
        if (!mAsking.add(location)) {
            return;
        }
        describe(location, device -> {
            mAsking.remove(location);
            if (device != null) {
                found(device);
            }
        });
    }

    /** A TV answered at this address */
    private void found(final DlnaDevice device) {
        final Entry e = byUdn(device.udn);
        if (e == null) {
            Entry old = byUrl(device.descriptionUrl);
            if (old != null && old.udn == null) {
                answered(old, device);
            } else {
                add(device);
                mHost.onChanged();
            }
            return;
        }
        if (e.url.equals(device.descriptionUrl)) {
            answered(e, device);
            return;
        }
        if (e.answering && device.host.equals(DlnaAddress.hostOf(e.url))) {
            e.seenAt = mMain.now(); // the same TV through its other description
            return;
        }
        // Another address for a known TV: it moves there only when nobody answers as that TV at the old one
        if (!mMoving.add(device.udn)) {
            return;
        }
        final String oldUrl = e.url;
        describe(oldUrl, old -> {
            mMoving.remove(device.udn);
            if (old != null && device.udn.equals(old.udn)) {
                answered(e, old);
            } else if (e.url.equals(oldUrl)) {
                answered(e, device);
            }
        });
    }

    private Entry add(DlnaDevice device) {
        Entry e = new Entry(device.udn, device.udn, device.name, device.descriptionUrl);
        e.device = device;
        e.answering = true;
        e.seenAt = mMain.now();
        mEntries.add(e);
        return e;
    }

    private void answered(Entry e, DlnaDevice device) {
        if (!mEntries.contains(e)) {
            return; // forgotten meanwhile
        }
        if (e.udn == null) { // saved by an older version, without its UDN
            Entry same = byUdn(device.udn);
            if (same != null || !hasUdn(device)) {
                mStore.remove(e.url);
                mEntries.remove(e);
                if (same == null) {
                    add(device);
                } else if (!same.saved) {
                    same.saved = true;
                    mStore.put(new Saved(same.udn, same.name, same.url));
                }
                mHost.onChanged();
                return;
            }
        }
        boolean moved = !device.descriptionUrl.equals(e.url);
        boolean saveAgain = e.saved && (moved || e.udn == null || !device.name.equals(e.name));
        boolean changed = !e.answering || moved || !device.name.equals(e.name);
        if (e.saved && moved) {
            mStore.remove(e.url);
        }
        e.udn = device.udn;
        e.name = device.name;
        e.url = device.descriptionUrl;
        e.device = device;
        e.answering = true;
        e.silent = false;
        e.failures = 0;
        e.seenAt = mMain.now();
        if (saveAgain) {
            mStore.put(new Saved(e.udn, e.name, e.url));
        }
        if (changed) {
            mHost.onChanged();
        }
    }

    private void failed(Entry e, String url) {
        if (!mEntries.contains(e) || !e.url.equals(url) || inUse(e)) {
            return;
        }
        e.failures++;
        if (e.silent || (e.answering && e.failures < FAILURES)) {
            return;
        }
        e.answering = false;
        if (e.saved) {
            e.silent = true;
        } else {
            mEntries.remove(e);
        }
        mHost.onChanged();
    }

    /** Asks for a description; answers once, on the main thread, within the time limit */
    private void describe(final String url, final Answer answer) {
        final boolean[] done = {false};
        final Runnable late = () -> {
            if (!done[0]) {
                done[0] = true;
                answer.on(null);
            }
        };
        mMain.postDelayed(late, ANSWER_LIMIT_MS);
        mNet.execute(() -> {
            final DlnaDevice device = read(mHttp, url);
            mMain.post(() -> {
                mMain.cancel(late);
                if (!done[0]) {
                    done[0] = true;
                    answer.on(device);
                }
            });
        });
    }

    /** Network: the TV at a description address, or null */
    static DlnaDevice read(DlnaHttp http, String url) {
        try {
            DlnaHttp.Response r = http.get(url);
            return r.code >= 200 && r.code < 300 ? DlnaXml.parseDescription(r.body, url) : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static boolean hasUdn(DlnaDevice device) {
        return !device.udn.startsWith(DlnaXml.NO_UDN);
    }

    private boolean inUse(Entry e) {
        return e.udn != null && e.udn.equals(mConnectedUdn);
    }

    private Entry byUdn(String udn) {
        for (Entry e : mEntries) {
            if (udn.equals(e.udn)) {
                return e;
            }
        }
        return null;
    }

    private Entry byUrl(String url) {
        for (Entry e : mEntries) {
            if (url.equals(e.url)) {
                return e;
            }
        }
        return null;
    }

    private Entry byId(String id) {
        for (Entry e : mEntries) {
            if (e.id.equals(id)) {
                return e;
            }
        }
        return null;
    }
}

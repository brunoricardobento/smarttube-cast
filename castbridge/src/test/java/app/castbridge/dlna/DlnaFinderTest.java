package app.castbridge.dlna;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class DlnaFinderTest {
    private static final String OLD = "http://192.168.1.20:9197/dmr";
    private static final String NEW = "http://192.168.1.44:9197/dmr";
    private static final String OTHER = "http://192.168.1.30:9197/dmr";
    private static final String UDN = "uuid:2f9a1b2c-0000-1000-8000-1234567890ab";

    /** The home network: descriptions by address; which ones answer the search; how many times each was asked */
    private final Map<String, String> network = new HashMap<>();
    private final Set<String> answerSearch = new LinkedHashSet<>();
    private final List<String> asked = new ArrayList<>();
    private final List<DlnaFinder.Saved> stored = new ArrayList<>();
    private final ManualLoop loop = new ManualLoop();
    private int searches;
    private int changes;
    private boolean visible = true;
    private DlnaFinder finder;

    private final DlnaHttp http = new DlnaHttp() {
        @Override
        public Response get(String url) throws IOException {
            asked.add(url);
            String xml = network.get(url);
            if (xml == null) {
                throw new SocketTimeoutException("timeout");
            }
            return new Response(200, xml);
        }

        @Override
        public Response post(String url, String soapAction, String body) {
            throw new AssertionError("nothing is sent to a TV by searching");
        }
    };

    private final DlnaFinder.Store store = new DlnaFinder.Store() {
        @Override
        public List<DlnaFinder.Saved> list() {
            return new ArrayList<>(stored);
        }

        @Override
        public void put(DlnaFinder.Saved tv) {
            remove(tv.url);
            stored.add(tv);
        }

        @Override
        public void remove(String url) {
            for (Iterator<DlnaFinder.Saved> it = stored.iterator(); it.hasNext(); ) {
                if (it.next().url.equals(url)) {
                    it.remove();
                }
            }
        }
    };

    private static String tv(String udn, String name) {
        return DlnaXmlTest.SAMSUNG.replace(UDN, udn).replace("[TV] Samsung Q7 Series (55)", name);
    }

    private static DlnaDevice device(String url, String xml) {
        return DlnaXml.parseDescription(xml, url);
    }

    @Before
    public void setUp() {
        start(loop.net);
    }

    /** The app starts */
    private void start(java.util.concurrent.Executor net) {
        finder = new DlnaFinder(http, net, loop, store, cancel -> {
            searches++;
            return new ArrayList<>(answerSearch);
        }, new DlnaFinder.Host() {
            @Override
            public boolean isListVisible() {
                return visible;
            }

            @Override
            public void onChanged() {
                changes++;
            }
        });
    }

    private void save(String udn, String name, String url) {
        stored.add(new DlnaFinder.Saved(udn, name, url));
        start(loop.net);
    }

    /** "name", or "name!" when it is not answering */
    private String shown() {
        StringBuilder sb = new StringBuilder();
        for (DlnaFinder.Tv tv : finder.list()) {
            sb.append(tv.name).append(tv.device == null ? "! " : " ");
        }
        return sb.toString().trim();
    }

    // --- remembering ---

    @Test
    public void aRememberedTvThatDoesNotAnswerTheSearch() {
        save(UDN, "Samsung", OLD);
        network.put(OLD, tv(UDN, "Samsung"));
        finder.open();
        assertEquals("not known yet", "", shown());
        loop.pump();
        assertEquals("Samsung", shown());
        assertNotNull(finder.device(UDN));
    }

    @Test
    public void rememberedOnlyOnceItPlayed() {
        network.put(OLD, tv(UDN, "Samsung"));
        answerSearch.add(OLD);
        finder.open();
        loop.pump();
        assertEquals("Samsung", shown());
        assertTrue(stored.isEmpty());
        finder.confirm(finder.device(UDN), device -> assertNotNull(device));
        loop.pump();
        assertTrue("chosen is not enough", stored.isEmpty());
        finder.remember(finder.device(UDN));
        finder.remember(finder.device(UDN));
        assertEquals(1, stored.size());
        assertEquals(UDN, stored.get(0).udn);
        assertEquals(OLD, stored.get(0).url);
    }

    @Test
    public void addedByItsIpIsRemembered() {
        finder.addByAddress(device(OLD, tv(UDN, "Samsung")));
        assertEquals("Samsung", shown());
        assertEquals(1, stored.size());
    }

    @Test
    public void withoutUdnItIsListedButNotRemembered() {
        DlnaDevice device = device(OLD, DlnaXmlTest.SAMSUNG.replaceAll("<UDN>.*?</UDN>", ""));
        finder.addByAddress(device);
        assertEquals(1, finder.list().size());
        assertTrue(stored.isEmpty());
    }

    @Test
    public void savedByAnOlderVersionGetsItsUdn() {
        save(null, "Samsung", OLD);
        network.put(OLD, tv(UDN, "Samsung"));
        finder.open();
        loop.pump();
        assertEquals("Samsung", shown());
        assertEquals(1, stored.size());
        assertEquals(UDN, stored.get(0).udn);
    }

    @Test
    public void savedTwiceByAnOlderVersionIsOneTv() {
        stored.add(new DlnaFinder.Saved(null, "Samsung", OLD));
        stored.add(new DlnaFinder.Saved(null, "Samsung", "http://192.168.1.20:7676/smp_2_"));
        start(loop.net);
        network.put(OLD, tv(UDN, "Samsung"));
        network.put("http://192.168.1.20:7676/smp_2_", tv(UDN, "Samsung"));
        finder.open();
        loop.pump();
        assertEquals("Samsung", shown());
        assertEquals(1, stored.size());
    }

    // --- not answering ---

    /** Each TV is asked in its own task: the one that hangs is never run here */
    @Test
    public void aTvThatIsOffDoesNotDelayTheOthers() {
        stored.add(new DlnaFinder.Saved("uuid:off", "Off", OTHER));
        stored.add(new DlnaFinder.Saved(UDN, "Samsung", OLD));
        network.put(OLD, tv(UDN, "Samsung"));
        List<Runnable> tasks = new ArrayList<>();
        start(tasks::add);
        finder.open();
        assertEquals("two TVs and the search", 3, tasks.size());
        tasks.get(1).run();
        tasks.get(2).run();
        loop.pump();
        assertEquals("Samsung", shown());
        assertEquals("the search does not wait either", 1, searches);
        loop.advance(DlnaFinder.ANSWER_LIMIT_MS);
        assertEquals("Off! Samsung", shown());
        assertNull(finder.device("uuid:off"));
    }

    @Test
    public void answeringAgainWithTheListOpen() {
        save(UDN, "Samsung", OLD);
        finder.open();
        loop.pump();
        assertEquals("Samsung!", shown());
        network.put(OLD, tv(UDN, "Samsung"));
        loop.advance(DlnaFinder.SEARCH_EVERY_MS);
        assertEquals("Samsung", shown());
    }

    @Test
    public void oneMissedAnswerChangesNothing() {
        save(UDN, "Samsung", OLD);
        network.put(OLD, tv(UDN, "Samsung"));
        finder.open();
        loop.pump();
        int before = changes;
        network.clear();
        loop.advance(DlnaFinder.SEARCH_EVERY_MS);
        assertEquals("Samsung", shown());
        assertEquals("the list is not even redrawn", before, changes);
        loop.advance(DlnaFinder.SEARCH_EVERY_MS);
        assertEquals("Samsung!", shown());
    }

    @Test
    public void sameAnswersDoNotRedrawTheList() {
        save(UDN, "Samsung", OLD);
        network.put(OLD, tv(UDN, "Samsung"));
        network.put(OTHER, tv("uuid:b", "Bedroom"));
        answerSearch.add(OTHER);
        finder.open();
        loop.pump();
        assertEquals("Samsung Bedroom", shown());
        int before = changes;
        loop.advance(5 * DlnaFinder.SEARCH_EVERY_MS);
        assertEquals(before, changes);
    }

    // --- searching ---

    @Test
    public void searchesOnlyWhileTheListIsOpen() {
        finder.open();
        loop.advance(2 * DlnaFinder.SEARCH_EVERY_MS);
        assertEquals(3, searches);
        visible = false; // the app is in the background
        loop.advance(5 * DlnaFinder.SEARCH_EVERY_MS);
        assertEquals(3, searches);
        visible = true;
        loop.advance(DlnaFinder.SEARCH_EVERY_MS);
        assertEquals(4, searches);
        finder.close();
        loop.advance(10 * DlnaFinder.SEARCH_EVERY_MS);
        assertEquals(4, searches);
    }

    @Test
    public void closingEndsTheSearchUnderWay() {
        final Ssdp.Cancel[] seen = new Ssdp.Cancel[1];
        network.put(OLD, tv(UDN, "Samsung"));
        finder = new DlnaFinder(http, loop.net, loop, store, cancel -> {
            seen[0] = cancel;
            assertFalse(cancel.isCancelled());
            finder.close();
            assertTrue(cancel.isCancelled());
            return java.util.Collections.singletonList(OLD);
        }, new DlnaFinder.Host() {
            @Override
            public boolean isListVisible() {
                return true;
            }

            @Override
            public void onChanged() {
            }
        });
        finder.open();
        loop.pump();
        assertNotNull(seen[0]);
        assertTrue("what it heard is not asked", asked.isEmpty());
    }

    // --- the same TV ---

    @Test
    public void foundTwiceIsOneTv() {
        save(UDN, "Samsung", OLD);
        String second = "http://192.168.1.20:7676/smp_2_";
        network.put(OLD, tv(UDN, "Samsung"));
        network.put(second, tv(UDN, "Samsung"));
        answerSearch.add(OLD);
        answerSearch.add(second);
        finder.open();
        loop.advance(3 * DlnaFinder.SEARCH_EVERY_MS);
        assertEquals("Samsung", shown());
        assertEquals(1, stored.size());
        assertEquals("its address stays", OLD, stored.get(0).url);
    }

    @Test
    public void aTvThatMovedToAnotherIp() {
        save(UDN, "Samsung", OLD);
        network.put(NEW, tv(UDN, "Samsung"));
        answerSearch.add(NEW);
        finder.open();
        loop.pump();
        assertEquals("Samsung", shown());
        assertEquals("192.168.1.44", finder.device(UDN).host);
        assertEquals(1, stored.size());
        assertEquals(NEW, stored.get(0).url);
    }

    @Test
    public void movedAndTheOldIpBelongsToAnotherTv() {
        save(UDN, "Samsung", OLD);
        network.put(OLD, tv("uuid:b", "Bedroom"));
        finder.open();
        loop.pump();
        assertEquals("another TV at its address is not it", "Samsung!", shown());
        network.put(NEW, tv(UDN, "Samsung"));
        answerSearch.add(NEW);
        loop.advance(DlnaFinder.SEARCH_EVERY_MS);
        assertEquals("Samsung", shown());
        assertEquals(NEW, stored.get(0).url);
    }

    @Test
    public void anotherDeviceWithTheSameUdnWhileTheRightOneAnswers() {
        save(UDN, "Samsung", OLD);
        network.put(OLD, tv(UDN, "Samsung"));
        network.put(NEW, tv(UDN, "Impostor"));
        answerSearch.add(NEW);
        finder.open();
        loop.advance(3 * DlnaFinder.SEARCH_EVERY_MS);
        assertEquals("Samsung", shown());
        assertEquals("192.168.1.20", finder.device(UDN).host);
        assertEquals(OLD, stored.get(0).url);
    }

    @Test
    public void confirmedBeforeCasting() {
        network.put(OLD, tv(UDN, "Samsung"));
        answerSearch.add(OLD);
        finder.open();
        loop.pump();
        final List<DlnaDevice> answers = new ArrayList<>();
        DlnaDevice chosen = finder.device(UDN);
        finder.confirm(chosen, answers::add);
        loop.pump();
        assertEquals(UDN, answers.get(0).udn);
        network.put(OLD, tv("uuid:b", "Bedroom"));
        finder.confirm(chosen, answers::add);
        loop.pump();
        assertNull("another TV has that address now", answers.get(1));
        network.clear();
        finder.confirm(chosen, answers::add);
        loop.advance(DlnaFinder.ANSWER_LIMIT_MS);
        assertNull(answers.get(2));
        assertEquals(3, answers.size());
    }

    // --- forgetting ---

    @Test
    public void forgottenUntilItIsUsedAgain() {
        save(UDN, "Samsung", OLD);
        finder.open();
        loop.pump();
        assertEquals("Samsung!", shown());
        finder.forget(UDN);
        assertEquals("", shown());
        assertTrue(stored.isEmpty());
        assertTrue(finder.remembered().isEmpty());

        network.put(OLD, tv(UDN, "Samsung"));
        loop.advance(DlnaFinder.SEARCH_EVERY_MS);
        assertEquals("no longer asked directly", "", shown());
        answerSearch.add(OLD);
        loop.advance(DlnaFinder.SEARCH_EVERY_MS);
        assertEquals("found, but not remembered", "Samsung", shown());
        assertTrue(stored.isEmpty());
        finder.remember(finder.device(UDN));
        assertEquals(1, stored.size());
    }

    @Test
    public void forgottenWhileItIsBeingAsked() {
        save(UDN, "Samsung", OLD);
        network.put(OLD, tv(UDN, "Samsung"));
        finder.open();
        finder.forget(UDN);
        loop.pump();
        assertEquals("", shown());
        assertTrue(stored.isEmpty());
    }

    @Test
    public void theTvInUseStaysInTheList() {
        network.put(OLD, tv(UDN, "Samsung"));
        answerSearch.add(OLD);
        finder.open();
        loop.pump();
        finder.setInUse(UDN);
        finder.close();
        network.clear();
        loop.advance(DlnaFinder.FORGET_MS + 1_000);
        finder.open();
        loop.advance(3 * DlnaFinder.SEARCH_EVERY_MS);
        assertEquals("Samsung", shown());
        finder.setInUse(null);
        finder.open();
        loop.pump();
        assertEquals("", shown());
    }

    @Test
    public void storedText() {
        List<DlnaFinder.Saved> all = DlnaStore.parse(OTHER + "\tOld TV\n");
        assertEquals(1, all.size());
        assertNull("a line of an older version", all.get(0).udn);
        all.add(new DlnaFinder.Saved(UDN, "Tab\tand\nline", OLD));
        List<DlnaFinder.Saved> again = DlnaStore.parse(DlnaStore.format(all));
        assertEquals(2, again.size());
        assertNull(again.get(0).udn);
        assertEquals(UDN, again.get(1).udn);
        assertEquals("Tab and line", again.get(1).name);
        assertTrue(DlnaStore.parse("").isEmpty());
    }
}

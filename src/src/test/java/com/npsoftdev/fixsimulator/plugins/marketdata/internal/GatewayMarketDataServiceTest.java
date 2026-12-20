package com.npsoftdev.fixsimulator.plugins.marketdata.internal;

import com.npsoftdev.fixsimulator.plugins.connection.api.SessionPurpose;
import com.npsoftdev.fixsimulator.plugins.marketdata.api.FeedState;
import com.npsoftdev.fixsimulator.plugins.marketdata.api.MarketDataService.WatchlistException;
import com.npsoftdev.fixsimulator.plugins.marketdata.api.SymbolSnapshot;
import com.npsoftdev.fixsimulator.plugins.persistence.api.YamlPersistenceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import quickfix.FieldNotFound;
import quickfix.Message;
import quickfix.SessionID;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The market data service against a fake session: what it sends, and what it
 * makes of SME's answers.
 */
class GatewayMarketDataServiceTest {

    private static final SessionID MD = new SessionID("FIXT.1.1", "MD_CLIENT1", "SME");
    private static final SessionID MD2 = new SessionID("FIXT.1.1", "MD_CLIENT2", "SME");

    @TempDir
    Path dataDir;

    private final Map<String, SessionID> sessionIDs = new HashMap<>();
    private final List<Message> sent = new ArrayList<>();
    private GatewayMarketDataService svc;

    @BeforeEach
    void setUp() {
        sessionIDs.put(MD.toString(), MD);
        sessionIDs.put(MD2.toString(), MD2);
        svc = newService(10);
    }

    private GatewayMarketDataService newService(int limit) {
        return new GatewayMarketDataService(sessionIDs, (m, sid) -> sent.add(m), Runnable::run,
                new WatchlistStore(new YamlPersistenceService(dataDir)), limit);
    }

    @Test
    void handlesMarketDataSessionsOnly() {
        assertTrue(svc.accepts(SessionPurpose.MARKET_DATA));
        assertFalse(svc.accepts(SessionPurpose.ORDER_ENTRY));
    }

    @Nested
    class Watchlist {

        @Test
        void addingASymbol_needsASelectedSession() {
            WatchlistException e = assertThrows(WatchlistException.class, () -> svc.addSymbol("tester", "PTT"));
            assertTrue(e.getMessage().contains("session"), e.getMessage());
        }

        @Test
        void symbols_areNormalisedAndKeptInOrder() {
            svc.selectSession("tester", MD.toString());
            svc.addSymbol("tester", " ptt ");
            svc.addSymbol("tester", "AOT");
            svc.addSymbol("tester", "PTT");   // already watched: ignored

            assertEquals(List.of("PTT", "AOT"), svc.getWatchlist("tester"));
        }

        @Test
        void malformedSymbol_isRefused() {
            svc.selectSession("tester", MD.toString());
            assertThrows(WatchlistException.class, () -> svc.addSymbol("tester", "PTT|55=EVIL"));
            assertThrows(WatchlistException.class, () -> svc.addSymbol("tester", "  "));
        }

        @Test
        void limit_refusesTheSymbolAfterTheLast() {
            svc = newService(2);
            svc.selectSession("tester", MD.toString());
            svc.addSymbol("tester", "PTT");
            svc.addSymbol("tester", "AOT");

            WatchlistException e = assertThrows(WatchlistException.class, () -> svc.addSymbol("tester", "KBANK"));
            assertTrue(e.getMessage().contains("2"), e.getMessage());
            assertEquals(2, svc.getSymbolLimit());
        }

        @Test
        void limit_isPerUser() {
            svc = newService(1);
            svc.selectSession("alice", MD.toString());
            svc.selectSession("bob", MD.toString());
            svc.addSymbol("alice", "PTT");

            assertDoesNotThrow(() -> svc.addSymbol("bob", "AOT"));
        }

        @Test
        void loweredLimit_keepsExistingSymbols() {
            svc.selectSession("tester", MD.toString());
            svc.addSymbol("tester", "PTT");
            svc.addSymbol("tester", "AOT");

            GatewayMarketDataService restarted = newService(1);

            assertEquals(List.of("PTT", "AOT"), restarted.getWatchlist("tester"), "a soft limit removes nothing");
            assertThrows(WatchlistException.class, () -> restarted.addSymbol("tester", "KBANK"));
        }

        @Test
        void unlistedSymbol_isRefusedOnceReferenceDataIsKnown() {
            svc.selectSession("tester", MD.toString());
            logon(MD);
            answerSecurityList(MD, SmeFixtures.Y_ADVANC);

            assertThrows(WatchlistException.class, () -> svc.addSymbol("tester", "NOPE"));
            assertDoesNotThrow(() -> svc.addSymbol("tester", "ADVANC"));
        }

        @Test
        void watchlistAndSelection_surviveARestart() {
            svc.selectSession("tester", MD.toString());
            svc.addSymbol("tester", "PTT");

            GatewayMarketDataService restarted = newService(10);

            assertEquals(MD.toString(), restarted.getSelectedSession("tester").orElseThrow());
            assertEquals(List.of("PTT"), restarted.getWatchlist("tester"));
            assertEquals(FeedState.WAITING, restarted.getSnapshot(MD.toString(), "PTT", 5).orElseThrow().state());
        }
    }

    @Nested
    class Subscriptions {

        @Test
        void beforeLogon_nothingIsSentAndTheSymbolWaits() {
            svc.selectSession("tester", MD.toString());
            svc.addSymbol("tester", "AOT");

            assertTrue(sent.isEmpty());
            assertEquals(FeedState.WAITING, snapshot("AOT").state());
        }

        @Test
        void logon_requestsReferenceDataThenSubscribesEveryWatchedSymbol() throws Exception {
            svc.selectSession("tester", MD.toString());
            svc.addSymbol("tester", "AOT");
            svc.addSymbol("tester", "PTT");

            logon(MD);

            assertEquals(List.of("x", "V", "V"), types(sent));
            assertEquals("AOT", sent.get(1).getGroups(146).get(0).getString(55));
            assertEquals("PTT", sent.get(2).getGroups(146).get(0).getString(55));
            assertEquals(FeedState.SUBSCRIBING, snapshot("AOT").state());
        }

        @Test
        void addingWhileLoggedOn_subscribesAtOnce() {
            svc.selectSession("tester", MD.toString());
            logon(MD);
            sent.clear();

            svc.addSymbol("tester", "AOT");

            assertEquals(List.of("V"), types(sent));
        }

        @Test
        void aSymbolWatchedByTwoUsers_isSubscribedOnceAndKeptUntilTheLastLeaves() {
            svc.selectSession("alice", MD.toString());
            svc.selectSession("bob", MD.toString());
            logon(MD);
            sent.clear();

            svc.addSymbol("alice", "AOT");
            svc.addSymbol("bob", "AOT");
            assertEquals(List.of("V"), types(sent), "one subscription for both");

            svc.removeSymbol("alice", "AOT");
            assertEquals(1, sent.size(), "bob still watches it");

            svc.removeSymbol("bob", "AOT");
            assertEquals(List.of("V", "V"), types(sent));
            assertEquals('2', subscriptionType(sent.get(1)), "the last watcher leaving unsubscribes");
            assertTrue(svc.getSnapshot(MD.toString(), "AOT", 5).isEmpty());
        }

        @Test
        void switchingSessions_movesTheSubscription() {
            svc.selectSession("tester", MD.toString());
            logon(MD);
            logon(MD2);
            svc.addSymbol("tester", "AOT");
            sent.clear();

            svc.selectSession("tester", MD2.toString());

            assertEquals(List.of("V", "V"), types(sent));
            assertEquals('2', subscriptionType(sent.get(0)), "unsubscribed on the old session");
            assertEquals('1', subscriptionType(sent.get(1)), "subscribed on the new one");
            assertTrue(svc.getSnapshot(MD.toString(), "AOT", 5).isEmpty());
            assertTrue(svc.getSnapshot(MD2.toString(), "AOT", 5).isPresent());
        }
    }

    @Nested
    class Feed {

        private String reqId;

        @BeforeEach
        void subscribeAot() throws FieldNotFound {
            svc.selectSession("tester", MD.toString());
            svc.addSymbol("tester", "AOT");
            logon(MD);
            reqId = sent.get(1).getString(262);
            sent.clear();
        }

        @Test
        void snapshotThenUpdates_makeTheSymbolLive() {
            feed(SmeFixtures.W_EMPTY);
            feed(SmeFixtures.X_OFFER);
            feed(SmeFixtures.X_BID);

            SymbolSnapshot s = snapshot("AOT");
            assertEquals(FeedState.LIVE, s.state());
            assertEquals("60.25", s.bids().get(0).price());
            assertEquals(1000, s.offers().get(0).size());
            assertEquals("60.50", s.referencePrice());
            assertEquals(2, s.rptSeq());
            assertEquals(reqId, s.mdReqId());
            assertEquals(0, s.gaps());
        }

        @Test
        void updatesBeforeTheSnapshot_areIgnored() {
            feed(SmeFixtures.X_OFFER);

            assertEquals(FeedState.SUBSCRIBING, snapshot("AOT").state());
            assertTrue(snapshot("AOT").offers().isEmpty());
        }

        @Test
        void gap_resubscribesUnderANewMdReqIdAndIgnoresTheOldOne() throws FieldNotFound {
            feed(SmeFixtures.W_EMPTY);
            feed(SmeFixtures.X_OFFER);
            // RptSeq 1 → 3: update 2 was lost.
            feed(SmeFixtures.X_BID.replace("|83=2|", "|83=3|"));

            assertEquals(List.of("V", "V"), types(sent));
            assertEquals('2', subscriptionType(sent.get(0)));
            assertEquals(reqId, sent.get(0).getString(262));
            String newReqId = sent.get(1).getString(262);
            assertNotEquals(reqId, newReqId);

            SymbolSnapshot s = snapshot("AOT");
            assertEquals(FeedState.RESYNCING, s.state());
            assertEquals(1, s.gaps());
            assertTrue(s.stateDetail().contains("gap"), s.stateDetail());

            // Late traffic for the old subscription changes nothing.
            feed(SmeFixtures.X_BID);
            assertTrue(snapshot("AOT").bids().isEmpty());

            // The new snapshot brings it back.
            feedAsIs(SmeFixtures.withReqId(SmeFixtures.W_AFTER_RESTART, newReqId));
            s = snapshot("AOT");
            assertEquals(FeedState.LIVE, s.state());
            assertEquals(1, s.resyncs());
            assertEquals(10, s.rptSeq());
        }

        @Test
        void reject_marksTheSymbolWithTheVenuesReason() {
            feed(SmeFixtures.Y_UNKNOWN.replace("Unknown symbol NOPE", "Unknown symbol AOT"));

            SymbolSnapshot s = snapshot("AOT");
            assertEquals(FeedState.REJECTED, s.state());
            assertEquals("Unknown symbol AOT", s.stateDetail());
            assertNull(s.mdReqId());
        }

        @Test
        void logout_keepsTheLastStateButMarksItDisconnected_andLogonResubscribes() {
            feed(SmeFixtures.W_EMPTY);
            feed(SmeFixtures.X_OFFER);

            svc.onLogout(MD);
            SymbolSnapshot s = snapshot("AOT");
            assertEquals(FeedState.DISCONNECTED, s.state());
            assertEquals(1, s.offers().size(), "last known book still shown");

            logon(MD);
            assertEquals(List.of("x", "V"), types(sent));
            assertEquals(FeedState.SUBSCRIBING, snapshot("AOT").state());
        }

        @Test
        void unsolicitedSnapshot_isAResync() {
            feed(SmeFixtures.W_EMPTY);
            feed(SmeFixtures.X_OFFER);
            // SME resynchronising a slow subscriber: a W with no new request.
            feedAsIs(SmeFixtures.withReqId(SmeFixtures.W_AFTER_RESTART, reqId));

            SymbolSnapshot s = snapshot("AOT");
            assertEquals(FeedState.LIVE, s.state());
            assertEquals(1, s.resyncs());
            assertTrue(sent.isEmpty(), "nothing to request: the snapshot is the resync");
        }

        @Test
        void referenceData_isAttachedToTheSymbol() {
            answerSecurityList(MD, SmeFixtures.Y_ADVANC.replace("55=ADVANC|48=1005", "55=AOT|48=1002"));

            assertEquals("1002", snapshot("AOT").instrument().securityId());
            assertEquals(1, svc.getInstruments(MD.toString()).size());
            assertNull(svc.getInstrumentsStatus(MD.toString()));
        }

        @Test
        void refusedReferenceData_isExplained() {
            answerSecurityList(MD, SmeFixtures.Y_REFUSED);

            assertTrue(svc.getInstruments(MD.toString()).isEmpty());
            assertTrue(svc.getInstrumentsStatus(MD.toString()).contains("refused"));
        }

        /** Delivers a spec message as if it answered this test's subscription. */
        private void feed(String raw) {
            feedAsIs(SmeFixtures.withReqId(raw, reqId));
        }

        private void feedAsIs(String raw) {
            svc.onInbound(MD, SmeFixtures.parse(raw));
        }
    }

    @Nested
    class Waiting {

        @Test
        void awaitChange_returnsAsSoonAsSomethingChanges() throws Exception {
            svc.selectSession("tester", MD.toString());
            long before = svc.currentVersion();
            CountDownLatch started = new CountDownLatch(1);
            AtomicLong seen = new AtomicLong();
            Thread waiter = new Thread(() -> {
                started.countDown();
                try { seen.set(svc.awaitChange(before, Duration.ofSeconds(10))); }
                catch (InterruptedException ignored) { }
            });
            waiter.start();
            started.await();
            Thread.sleep(50);

            long t0 = System.nanoTime();
            svc.addSymbol("tester", "AOT");
            waiter.join(5000);

            assertFalse(waiter.isAlive());
            assertTrue(seen.get() > before);
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0) < 2000);
        }

        @Test
        void awaitChange_givesUpAfterTheWait() throws Exception {
            long v = svc.currentVersion();
            assertEquals(v, svc.awaitChange(v, Duration.ofMillis(50)));
        }
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    /** SecurityReqID of the last SecurityListRequest sent. */
    private String lastSecurityReqId;

    private void logon(SessionID sid) {
        svc.onLogon(sid);
        lastSecurityReqId = sent.stream().filter(m -> "x".equals(MarketDataMessages.msgType(m)))
                .reduce((a, b) -> b).map(m -> MarketDataMessages.str(m, 320)).orElseThrow();
    }

    /** Answers the SecurityListRequest the service sent at the last logon. */
    private void answerSecurityList(SessionID sid, String raw) {
        svc.onInbound(sid, SmeFixtures.parse(SmeFixtures.withSecurityReqId(raw, lastSecurityReqId)));
    }

    private SymbolSnapshot snapshot(String symbol) {
        return svc.getSnapshot(MD.toString(), symbol, 10).orElseThrow();
    }

    private static List<String> types(List<Message> messages) {
        return messages.stream().map(MarketDataMessages::msgType).toList();
    }

    private static char subscriptionType(Message v) {
        return MarketDataMessages.str(v, 263).charAt(0);
    }
}

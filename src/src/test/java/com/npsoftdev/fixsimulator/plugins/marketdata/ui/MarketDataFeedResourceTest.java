package com.npsoftdev.fixsimulator.plugins.marketdata.ui;

import com.npsoftdev.fixsimulator.plugins.connection.api.ConnectionService;
import com.npsoftdev.fixsimulator.plugins.connection.api.SessionFacade;
import com.npsoftdev.fixsimulator.plugins.connection.internal.GatewayConnectionService;
import com.npsoftdev.fixsimulator.plugins.marketdata.api.FeedState;
import com.npsoftdev.fixsimulator.plugins.marketdata.api.SymbolSnapshot;
import com.npsoftdev.fixsimulator.plugins.marketdata.api.TradingStatus;
import com.npsoftdev.fixsimulator.plugins.marketdata.internal.GatewayMarketDataService;
import com.npsoftdev.fixsimulator.plugins.marketdata.internal.WatchlistStore;
import com.npsoftdev.fixsimulator.plugins.user.api.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import quickfix.SessionID;
import quickfix.SessionSettings;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * What the Market info page's feed sends: everything on the first request, then
 * only what changed since the version the browser holds.
 */
class MarketDataFeedResourceTest {

    private static final SessionID MD = new SessionID("FIXT.1.1", "MD_CLIENT1", "SME");
    private static final User TESTER = User.builder().username("tester").roles(List.of("Tester"))
            .timezone("Asia/Bangkok").build();

    private ConnectionService cs;
    private GatewayMarketDataService md;

    @BeforeEach
    void setUp() throws Exception {
        Map<String, SessionID> ids = new ConcurrentHashMap<>();
        ids.put(MD.toString(), MD);
        SessionSettings settings = new SessionSettings(new ByteArrayInputStream((
                "[DEFAULT]\nConnectionType=initiator\n\n[SESSION]\nBeginString=FIXT.1.1\n"
              + "SenderCompID=MD_CLIENT1\nTargetCompID=SME\nSessionPurpose=MARKET_DATA\n")
                .getBytes(StandardCharsets.UTF_8)));
        GatewayConnectionService gcs = new GatewayConnectionService(ids, Mockito.mock(SessionFacade.class), settings);
        gcs.onSessionCreated(MD);
        cs = gcs;
        md = new GatewayMarketDataService(ids, (m, s) -> { }, Runnable::run, new WatchlistStore(null), 10);
        md.selectSession("tester", MD.toString());
        md.addSymbol("tester", "AOT");
        md.addSymbol("tester", "PTT");
    }

    @Test
    void firstRequest_sendsEverything() {
        Map<String, Object> out = build(0, null, "", "");

        assertEquals(true, out.get("full"));
        assertEquals(true, out.get("changed"));
        assertEquals(MD.toString(), out.get("sel"));
        assertEquals(List.of("AOT", "PTT"), out.get("watch"));
        assertEquals(10, out.get("limit"));
        assertEquals(List.of("AOT", "PTT"), List.copyOf(symbols(out).keySet()));
        @SuppressWarnings("unchecked")
        Map<String, Object> session = (Map<String, Object>) out.get("session");
        assertEquals(true, session.get("known"));
        assertEquals("CREATED", session.get("status"));
    }

    @Test
    void nothingChanged_sendsNoSymbolsAndSaysSo() {
        Map<String, Object> first = build(0, null, "", "");
        long v = (Long) first.get("v");

        Map<String, Object> next = build(v, MD.toString(), "AOT,PTT", (String) first.get("st"));

        assertEquals(false, next.get("full"));
        assertEquals(false, next.get("changed"), "a waiting request keeps waiting");
        assertTrue(symbols(next).isEmpty());
        assertNull(next.get("instruments"));
    }

    @Test
    void oneSymbolChanged_sendsOnlyThatSymbol() {
        Map<String, Object> first = build(0, null, "", "");
        long v = (Long) first.get("v");

        md.onLogon(MD);   // every symbol goes to SUBSCRIBING…
        md.removeSymbol("tester", "PTT");

        Map<String, Object> next = build(v, MD.toString(), "AOT,PTT", (String) first.get("st"));

        assertEquals(true, next.get("changed"));
        assertEquals(List.of("AOT"), List.copyOf(symbols(next).keySet()));
        assertEquals(List.of("AOT"), next.get("watch"), "PTT's card is removed by the new watchlist");
    }

    @Test
    void newSelection_sendsEverythingAgain() {
        Map<String, Object> first = build(0, null, "", "");

        Map<String, Object> next = build((Long) first.get("v"), "some other session", "AOT,PTT", "");

        assertEquals(true, next.get("full"));
        assertEquals(2, symbols(next).size());
    }

    @Test
    void symbol_carriesTheChangeAgainstTheReferenceAndTimesInTheUsersZone() {
        SymbolSnapshot s = new SymbolSnapshot("AOT", FeedState.LIVE, null,
                List.of(new SymbolSnapshot.Level("60.25", 200, 1)), List.of(), 1, 0,
                new SymbolSnapshot.LastTrade("60.75", 400, "3", '1', Instant.parse("2026-12-19T05:47:59.713Z")),
                "60.50", "60.75", "60.50", "60.625000", 800L, "60.50", 12, "FXL-MD-1", 0, 0,
                Instant.parse("2026-12-19T05:48:00Z"), 42, null,
                new TradingStatus("PRE_CLOSE", "Pre-Close", "4", "21", "20261219",
                        Instant.parse("2026-12-19T05:40:00Z")),
                "20261219",
                new SymbolSnapshot.Auction("60.75", 1200L, 300L, 'Q'));

        Map<String, Object> json = MarketDataFeedResource.symbolJson(s, ZoneId.of("Asia/Bangkok"));

        assertEquals("+0.25", json.get("chg"));
        assertEquals("+0.41", json.get("chgPct"));
        assertEquals("LIVE", json.get("state"));
        assertEquals("Live", json.get("stateLabel"));
        @SuppressWarnings("unchecked")
        Map<String, Object> last = (Map<String, Object>) json.get("last");
        assertEquals("12:47:59.713", last.get("t"), "UTC+7");
        assertEquals("1", last.get("side"));
        assertEquals("12:48:00.000", json.get("updated"));

        @SuppressWarnings("unchecked")
        Map<String, Object> phase = (Map<String, Object>) json.get("phase");
        assertEquals("Pre-Close", phase.get("name"));
        assertEquals("PRE_CLOSE", phase.get("id"));
        assertEquals("21", phase.get("code"));
        assertEquals("Closing auction", phase.get("session"));
        assertEquals("12:40:00.000", phase.get("since"));
        assertEquals("2026-12-19", json.get("tradeDate"));
        @SuppressWarnings("unchecked")
        Map<String, Object> auction = (Map<String, Object>) json.get("auction");
        assertEquals("60.75", auction.get("px"));
        assertEquals(1200L, auction.get("vol"));
        assertEquals(300L, auction.get("imb"));
        assertEquals("Sell", auction.get("imbSide"));
    }

    private Map<String, Object> build(long since, String sel, String watch, String status) {
        MarketDataFeedResource.Request req = new MarketDataFeedResource.Request(since, sel, 10, watch, status, false);
        return MarketDataFeedResource.build(cs, md, TESTER, req, md.currentVersion());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> symbols(Map<String, Object> out) {
        return (Map<String, Object>) out.get("symbols");
    }
}

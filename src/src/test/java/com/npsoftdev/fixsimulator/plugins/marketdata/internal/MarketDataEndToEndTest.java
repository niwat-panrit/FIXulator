package com.npsoftdev.fixsimulator.plugins.marketdata.internal;

import com.npsoftdev.fixsimulator.core.plugin.NavSection;
import com.npsoftdev.fixsimulator.plugins.connection.DefaultFixGatewayPlugin;
import com.npsoftdev.fixsimulator.plugins.connection.internal.LiveSessionFacade;
import com.npsoftdev.fixsimulator.plugins.marketdata.api.FeedState;
import com.npsoftdev.fixsimulator.plugins.marketdata.api.SymbolSnapshot;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import quickfix.ApplicationAdapter;
import quickfix.DefaultMessageFactory;
import quickfix.FieldNotFound;
import quickfix.MemoryStoreFactory;
import quickfix.Message;
import quickfix.ScreenLogFactory;
import quickfix.Session;
import quickfix.SessionID;
import quickfix.SessionNotFound;
import quickfix.SessionSettings;
import quickfix.SocketAcceptor;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A FIXulator market data session against a stand-in for SME over a real TCP
 * connection: logon, reference data, subscribe, snapshot, incremental updates.
 *
 * <p>This is what the unit tests cannot show: that the session settings
 * FIXulator gives a market data session — the patched dictionary, lenient group
 * ordering — let QuickFIX/J deliver SME's repeating groups intact.</p>
 */
class MarketDataEndToEndTest {

    @TempDir
    Path tempDir;

    private SocketAcceptor sme;
    private DefaultFixGatewayPlugin gateway;

    @AfterEach
    void tearDown() {
        if (gateway != null) gateway.stopAllConnectors();
        if (sme != null) sme.stop(true);
    }

    @Test
    void subscribedSymbol_goesLiveWithTheBookTradeAndStatisticsSmeSent() throws Exception {
        int port = freePort();
        sme = startSme(port);

        SessionSettings settings = new SessionSettings(new ByteArrayInputStream((
                "[DEFAULT]\nConnectionType=initiator\nReconnectInterval=1\nStartTime=00:00:00\n"
              + "EndTime=00:00:00\nHeartBtInt=30\nUseDataDictionary=N\nResetOnLogon=Y\n"
              + "FileStorePath=" + tempDir.resolve("fix-store") + "\n\n"
              + "[SESSION]\nBeginString=FIXT.1.1\nSenderCompID=MD_CLIENT1\nTargetCompID=SME\n"
              + "SocketConnectHost=127.0.0.1\nSocketConnectPort=" + port + "\nDefaultApplVerID=9\n"
              + "SessionPurpose=MARKET_DATA\n").getBytes(StandardCharsets.UTF_8)));
        gateway = new DefaultFixGatewayPlugin("connections", "FIX Connections", "bi-hdd-network",
                NavSection.ADMIN, null, settings, null);

        LiveSessionFacade facade = new LiveSessionFacade();
        GatewayMarketDataService md = new GatewayMarketDataService(gateway.getSessionIDs(),
                facade::sendToTarget, GatewayMarketDataService.defaultSendExecutor(),
                new WatchlistStore(null), 10);
        gateway.addMessageListener(md);

        String sid = "FIXT.1.1:MD_CLIENT1->SME";
        md.selectSession("tester", sid);
        md.addSymbol("tester", "AOT");

        gateway.getConnectionService().connect(sid);

        SymbolSnapshot s = await(() -> md.getSnapshot(sid, "AOT", 10)
                .filter(x -> x.state() == FeedState.LIVE && x.rptSeq() == 9));

        assertTrue(s.bids().isEmpty(), "this script never sends a bid");
        assertEquals(List.of(new SymbolSnapshot.Level("60.50", 600, 1)), s.offers());
        assertEquals("60.50", s.lastTrade().price());
        assertEquals(400, s.lastTrade().quantity());
        assertEquals("3", s.lastTrade().tradeId());
        assertEquals('1', s.lastTrade().aggressorSide());
        assertEquals("60.50", s.open());
        assertEquals("60.50", s.high());
        assertEquals("60.50", s.low());
        assertEquals("60.500000", s.vwap());
        assertEquals(400L, s.volume());
        assertEquals("60.50", s.referencePrice());
        assertEquals(0, s.gaps(), "a full subscription sees every RptSeq");
        assertEquals("OPEN1", s.tradingStatus().phaseId(), "status came with the market data subscription");
        assertEquals("Open1", s.tradingStatus().displayName(), "a '|' inside Text survives the wire");

        await(() -> Optional.ofNullable(md.getSnapshot(sid, "AOT", 10).orElseThrow().instrument()));
        assertEquals("1002", md.getSnapshot(sid, "AOT", 10).orElseThrow().instrument().securityId());
        assertNull(md.getInstrumentsStatus(sid));
    }

    // ── A stand-in for SME ───────────────────────────────────────────────────

    /** Answers a SecurityListRequest with AOT, and a subscription with a snapshot, its status and updates. */
    private static final class SmeStub extends ApplicationAdapter {
        @Override
        public void fromApp(Message m, SessionID sid) {
            try {
                String type = m.getHeader().getString(35);
                if ("x".equals(type)) {
                    send(SmeFixtures.withSecurityReqId(
                            SmeFixtures.Y_ADVANC.replace("55=ADVANC|48=1005", "55=AOT|48=1002"),
                            m.getString(320)), sid);
                } else if ("V".equals(type) && "1".equals(m.getString(263))) {
                    String req = m.getString(262);
                    send(SmeFixtures.withReqId(SmeFixtures.W_EMPTY, req), sid);
                    // The symbol's trading status follows its snapshot, under the MDReqID.
                    send(SmeFixtures.withStatusReqId(SmeFixtures.F_OPEN1.replace("|55=PTT|", "|55=AOT|"), req), sid);
                    send(SmeFixtures.withReqId(SmeFixtures.X_OFFER, req), sid);
                    // A market buy of 400 against the offer, as a full subscriber sees it:
                    // trade, open, high, low, VWAP, volume, then the reduced offer.
                    send("8=FIXT.1.1|9=0|35=X|34=9|49=SME|52=20261219-05:47:59.713|56=MD_CLIENT1|1128=9|262=" + req
                            + "|268=7|279=0|269=2|55=AOT|270=60.50|271=400|1003=3|2446=1|83=2"
                            + "|279=0|269=4|55=AOT|270=60.50|83=3|279=0|269=7|55=AOT|270=60.50|83=4"
                            + "|279=0|269=8|55=AOT|270=60.50|83=5|279=0|269=9|55=AOT|270=60.500000|83=6"
                            + "|279=0|269=B|55=AOT|271=400|83=7"
                            + "|279=1|269=1|55=AOT|270=60.50|271=600|346=1|83=8|10=000|", sid);
                    // An update to nothing in particular, to finish on RptSeq 9.
                    send("8=FIXT.1.1|9=0|35=X|34=9|49=SME|52=20261219-05:47:59.714|56=MD_CLIENT1|1128=9|262=" + req
                            + "|268=1|279=0|269=7|55=AOT|270=60.50|83=9|10=000|", sid);
                }
            } catch (FieldNotFound | SessionNotFound e) {
                throw new IllegalStateException(e);
            }
        }

        private static void send(String pipeDelimited, SessionID sid) throws SessionNotFound {
            Session.sendToTarget(SmeFixtures.parse(pipeDelimited), sid);
        }
    }

    private static SocketAcceptor startSme(int port) throws Exception {
        SessionSettings s = new SessionSettings(new ByteArrayInputStream((
                "[DEFAULT]\nConnectionType=acceptor\nStartTime=00:00:00\nEndTime=00:00:00\n"
              + "UseDataDictionary=N\nResetOnLogon=Y\nSocketAcceptPort=" + port + "\n\n"
              + "[SESSION]\nBeginString=FIXT.1.1\nSenderCompID=SME\nTargetCompID=MD_CLIENT1\n"
              + "DefaultApplVerID=9\n").getBytes(StandardCharsets.UTF_8)));
        SocketAcceptor acceptor = new SocketAcceptor(new SmeStub(), new MemoryStoreFactory(), s,
                new ScreenLogFactory(false, false, false), new DefaultMessageFactory());
        acceptor.start();
        return acceptor;
    }

    private static <T> T await(Supplier<Optional<T>> condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (System.nanoTime() < deadline) {
            Optional<T> v = condition.get();
            if (v.isPresent()) return v.get();
            Thread.sleep(50);
        }
        fail("timed out waiting for the market data session");
        return null;
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}

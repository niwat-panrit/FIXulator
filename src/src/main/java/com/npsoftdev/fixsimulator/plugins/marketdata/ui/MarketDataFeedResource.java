package com.npsoftdev.fixsimulator.plugins.marketdata.ui;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.npsoftdev.fixsimulator.core.FixSimulatorApplication;
import com.npsoftdev.fixsimulator.core.FixSimulatorSession;
import com.npsoftdev.fixsimulator.plugins.connection.api.ConnectionService;
import com.npsoftdev.fixsimulator.plugins.connection.api.ConnectionService.SessionActivity;
import com.npsoftdev.fixsimulator.plugins.connection.api.SessionPurpose;
import com.npsoftdev.fixsimulator.plugins.marketdata.api.Instrument;
import com.npsoftdev.fixsimulator.plugins.marketdata.api.MarketDataService;
import com.npsoftdev.fixsimulator.plugins.marketdata.api.SymbolSnapshot;
import com.npsoftdev.fixsimulator.plugins.marketdata.api.TradingStatus;
import com.npsoftdev.fixsimulator.plugins.user.api.AuthService;
import com.npsoftdev.fixsimulator.plugins.user.api.Permission;
import com.npsoftdev.fixsimulator.plugins.user.api.User;
import org.apache.wicket.Application;
import org.apache.wicket.request.IRequestParameters;
import org.apache.wicket.request.resource.AbstractResource;
import org.apache.wicket.request.resource.IResource;
import org.apache.wicket.request.resource.ResourceReference;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * JSON feed behind the Market info page, mounted at {@value #PATH}.
 *
 * <h2>Why a resource and long polling</h2>
 * <p>The page's other widgets refresh through Wicket Ajax timers, but each Ajax
 * request locks the page and serialises it to the page store afterwards — fine
 * every few seconds, far too heavy many times a second. This resource touches no
 * page, so the browser can ask often and cheaply.</p>
 *
 * <p>It long-polls: the browser sends the version it last saw, and the request
 * waits, up to {@link #MAX_WAIT}, until something it shows changes. An update
 * therefore reaches the screen as soon as it arrives, with no request traffic in
 * between. Each answer carries only the symbols that changed, with each one's
 * latest state, so a burst of updates collapses into one response rather than
 * queueing; the browser caps how often it asks, which bounds the redraw rate
 * however busy the feed is.</p>
 */
public class MarketDataFeedResource extends AbstractResource {

    private static final long serialVersionUID = 1L;

    /** Where the feed is mounted. */
    public static final String PATH = "/market-info-feed";

    /** Longest a request waits for a change before answering anyway. */
    static final Duration MAX_WAIT = Duration.ofSeconds(20);

    /** How often a waiting request rechecks state the service does not version, such as session status. */
    private static final Duration RECHECK = Duration.ofSeconds(1);

    /** Waiting requests one user may hold; beyond this they answer at once. Bounds server threads per user. */
    private static final int MAX_WAITING_PER_USER = 4;

    static final int DEFAULT_DEPTH = 10;
    static final int MAX_DEPTH = 50;

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<String, AtomicInteger> WAITING = new ConcurrentHashMap<>();

    /** The reference the application mounts at {@link #PATH} and the page links to. */
    public static final ResourceReference REFERENCE = new FeedReference();

    private static final class FeedReference extends ResourceReference {
        private static final long serialVersionUID = 1L;

        FeedReference() {
            super(MarketDataFeedResource.class, "market-data-feed");
        }

        @Override
        public IResource getResource() {
            return new MarketDataFeedResource();
        }
    }

    @Override
    protected ResourceResponse newResourceResponse(Attributes attributes) {
        ResourceResponse response = new ResourceResponse();
        response.setContentType("application/json");
        response.setTextEncoding("UTF-8");
        response.disableCaching();

        FixSimulatorApplication app = (FixSimulatorApplication) Application.get();
        FixSimulatorSession session = FixSimulatorSession.get();
        User user = session.getAuthenticatedUser();
        AuthService auth = app.getAuthService();
        MarketDataService md = app.getMarketDataService();
        if (user == null || auth == null || md == null
                || !auth.hasPermission(user, Permission.VIEW_MARKET_DATA)) {
            response.setError(403, "Not allowed");
            return response;
        }

        IRequestParameters p = attributes.getRequest().getQueryParameters();
        Request req = new Request(
                p.getParameterValue("since").toLong(0),
                p.getParameterValue("sel").toOptionalString(),
                Math.max(1, Math.min(MAX_DEPTH, p.getParameterValue("depth").toInt(DEFAULT_DEPTH))),
                p.getParameterValue("w").toString(""),
                p.getParameterValue("st").toString(""),
                p.getParameterValue("wait").toBoolean(false));

        byte[] body;
        try {
            body = JSON.writeValueAsBytes(answer(app, md, user, req));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            response.setError(503, "Interrupted");
            return response;
        } catch (Exception e) {
            response.setError(500, "Could not build the market data feed");
            return response;
        }
        response.setContentLength(body.length);
        response.setWriteCallback(new WriteCallback() {
            @Override
            public void writeData(Attributes a) {
                a.getResponse().write(body);
            }
        });
        return response;
    }

    /** What the browser sent: what it already has, and how long it is willing to wait. */
    record Request(long since, String selection, int depth, String watch, String status, boolean waitForChange) {}

    private Map<String, Object> answer(FixSimulatorApplication app, MarketDataService md, User user,
                                       Request req) throws InterruptedException {
        long deadline = System.nanoTime() + MAX_WAIT.toNanos();
        AtomicInteger waiting = WAITING.computeIfAbsent(user.username(), k -> new AtomicInteger());
        boolean mayWait = req.waitForChange() && waiting.incrementAndGet() <= MAX_WAITING_PER_USER;
        try {
            while (true) {
                long version = md.currentVersion();
                Map<String, Object> payload = build(app.getConnectionService(), md, user, req, version);
                long remaining = deadline - System.nanoTime();
                if (!mayWait || Boolean.TRUE.equals(payload.get("changed")) || remaining <= 0) return payload;
                md.awaitChange(version, Duration.ofNanos(Math.min(remaining, RECHECK.toNanos())));
            }
        } finally {
            if (req.waitForChange()) waiting.decrementAndGet();
        }
    }

    /**
     * Everything the browser needs that changed after {@code req.since()}. The
     * version is read before anything else, so a change made while this runs is
     * numbered above it and is sent again next time rather than lost.
     */
    static Map<String, Object> build(ConnectionService cs, MarketDataService md, User user,
                                     Request req, long version) {
        String username = user.username();
        String selected = md.getSelectedSession(username).orElse(null);
        boolean full = req.since() <= 0 || !Objects.equals(req.selection(), selected);
        ZoneId zone = zoneOf(user);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("v", version);
        out.put("sel", selected);
        out.put("full", full);
        out.put("limit", md.getSymbolLimit());

        List<String> watch = md.getWatchlist(username);
        out.put("watch", watch);

        Map<String, Object> sessionJson = sessionJson(cs, md, selected);
        out.put("session", sessionJson);
        String status = sessionJson != null ? sessionJson.get("status") + "/" + sessionJson.get("activity") : "";

        boolean instrumentsChanged = selected != null && (full || md.getInstrumentsVersion(selected) > req.since());
        if (instrumentsChanged) {
            List<Map<String, Object>> list = new ArrayList<>();
            for (Instrument i : md.getInstruments(selected)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("s", i.symbol());
                m.put("id", i.securityId());
                list.add(m);
            }
            out.put("instruments", list);
        }

        Map<String, Object> symbols = new LinkedHashMap<>();
        if (selected != null) {
            for (String symbol : watch) {
                Optional<SymbolSnapshot> snap = md.getSnapshot(selected, symbol, req.depth());
                if (snap.isEmpty()) continue;
                if (!full && snap.get().version() <= req.since()) continue;
                symbols.put(symbol, symbolJson(snap.get(), zone));
            }
        }
        out.put("symbols", symbols);

        boolean changed = full || instrumentsChanged || !symbols.isEmpty()
                || !String.join(",", watch).equals(req.watch())
                || !status.equals(req.status());
        out.put("changed", changed);
        out.put("st", status);
        return out;
    }

    private static Map<String, Object> sessionJson(ConnectionService cs, MarketDataService md, String sessionId) {
        if (sessionId == null || cs == null) return null;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", sessionId);
        boolean known = cs.listSessionIds().contains(sessionId);
        m.put("known", known && cs.getSessionPurpose(sessionId) == SessionPurpose.MARKET_DATA);
        m.put("name", cs.getSessionName(sessionId));
        m.put("status", cs.getStatus(sessionId));
        SessionActivity activity = cs.getSessionActivity(sessionId);
        m.put("activity", activity.name());
        m.put("acceptor", "Acceptor".equalsIgnoreCase(cs.getConnectionType(sessionId)));
        m.put("reference", md.getInstrumentsStatus(sessionId));
        m.put("instrumentCount", md.getInstrumentCount(sessionId));
        return m;
    }

    static Map<String, Object> symbolJson(SymbolSnapshot s, ZoneId zone) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("symbol", s.symbol());
        m.put("v", s.version());
        m.put("state", s.state().name());
        m.put("stateLabel", s.state().label());
        m.put("detail", s.stateDetail());
        m.put("bids", levels(s.bids()));
        m.put("offers", levels(s.offers()));
        m.put("bidLevels", s.bidLevels());
        m.put("offerLevels", s.offerLevels());

        SymbolSnapshot.LastTrade t = s.lastTrade();
        if (t != null) {
            Map<String, Object> last = new LinkedHashMap<>();
            last.put("p", t.price());
            last.put("q", t.quantity());
            last.put("id", t.tradeId());
            last.put("side", t.aggressorSide() != null ? String.valueOf(t.aggressorSide()) : null);
            last.put("t", time(t.time(), zone));
            m.put("last", last);
        } else {
            m.put("last", null);
        }
        m.put("open", s.open());
        m.put("high", s.high());
        m.put("low", s.low());
        m.put("vwap", s.vwap());
        m.put("volume", s.volume());

        Instrument inst = s.instrument();
        String ref = s.referencePrice() != null ? s.referencePrice()
                : inst != null ? inst.referencePrice() : null;
        m.put("ref", ref);
        putChange(m, t != null ? t.price() : null, ref);

        TradingStatus ts = s.tradingStatus();
        if (ts != null) {
            Map<String, Object> phase = new LinkedHashMap<>();
            phase.put("id", ts.phaseId());
            phase.put("name", ts.displayName());
            phase.put("code", ts.statusCode());
            phase.put("codeLabel", ts.statusLabel());
            phase.put("session", ts.sessionLabel());
            phase.put("since", time(ts.time(), zone));
            m.put("phase", phase);
        } else {
            m.put("phase", null);
        }
        m.put("tradeDate", date(s.tradeDate()));

        SymbolSnapshot.Auction auction = s.auction();
        if (auction != null) {
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("px", auction.price());
            a.put("vol", auction.volume());
            a.put("imb", auction.imbalance());
            a.put("imbSide", auction.imbalanceSideLabel());
            m.put("auction", a);
        } else {
            m.put("auction", null);
        }

        m.put("rptSeq", s.rptSeq());
        m.put("mdReqId", s.mdReqId());
        m.put("gaps", s.gaps());
        m.put("resyncs", s.resyncs());
        m.put("updated", time(s.lastUpdate(), zone));

        if (inst != null) {
            Map<String, Object> i = new LinkedHashMap<>();
            i.put("id", inst.securityId());
            i.put("status", inst.securityStatus());
            i.put("statusLabel", inst.securityStatusLabel());
            i.put("currency", inst.currency());
            i.put("lot", inst.roundLot());
            i.put("low", inst.lowLimitPrice());
            i.put("high", inst.highLimitPrice());
            m.put("inst", i);
        } else {
            m.put("inst", null);
        }
        return m;
    }

    /**
     * Change of the last trade against the reference price. SME does not publish
     * it yet, so it is worked out here, to the price's own decimals.
     */
    private static void putChange(Map<String, Object> m, String last, String ref) {
        BigDecimal l = decimal(last);
        BigDecimal r = decimal(ref);
        if (l == null || r == null || r.signum() == 0) {
            m.put("chg", null);
            m.put("chgPct", null);
            return;
        }
        BigDecimal chg = l.subtract(r);
        m.put("chg", (chg.signum() > 0 ? "+" : "") + chg.toPlainString());
        BigDecimal pct = chg.multiply(BigDecimal.valueOf(100)).divide(r, 2, RoundingMode.HALF_UP);
        m.put("chgPct", (pct.signum() > 0 ? "+" : "") + pct.toPlainString());
    }

    private static List<Object[]> levels(List<SymbolSnapshot.Level> levels) {
        List<Object[]> out = new ArrayList<>(levels.size());
        for (SymbolSnapshot.Level l : levels) out.add(new Object[] {l.price(), l.size(), l.orders()});
        return out;
    }

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    private static String time(Instant t, ZoneId zone) {
        return t != null ? TIME.format(t.atZone(zone)) : null;
    }

    /** YYYYMMDD as YYYY-MM-DD; anything else unchanged. */
    private static String date(String yyyymmdd) {
        if (yyyymmdd == null || yyyymmdd.length() != 8 || !yyyymmdd.chars().allMatch(Character::isDigit)) {
            return yyyymmdd;
        }
        return yyyymmdd.substring(0, 4) + "-" + yyyymmdd.substring(4, 6) + "-" + yyyymmdd.substring(6);
    }

    private static ZoneId zoneOf(User u) {
        if (u != null && u.timezone() != null && !u.timezone().isBlank()) {
            try { return ZoneId.of(u.timezone()); } catch (Exception ignored) { }
        }
        return ZoneId.of("UTC");
    }

    private static BigDecimal decimal(String v) {
        if (v == null || v.isBlank()) return null;
        try { return new BigDecimal(v.trim()); } catch (NumberFormatException e) { return null; }
    }
}

package com.npsoftdev.fixsimulator.plugins.marketdata.internal;

import com.npsoftdev.fixsimulator.plugins.connection.api.FixMessageListener;
import com.npsoftdev.fixsimulator.plugins.connection.api.SessionPurpose;
import com.npsoftdev.fixsimulator.plugins.marketdata.api.FeedState;
import com.npsoftdev.fixsimulator.plugins.marketdata.api.Instrument;
import com.npsoftdev.fixsimulator.plugins.marketdata.api.MarketDataService;
import com.npsoftdev.fixsimulator.plugins.marketdata.api.SymbolSnapshot;
import com.npsoftdev.fixsimulator.plugins.marketdata.api.TradingStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import quickfix.Message;
import quickfix.SessionID;
import quickfix.SessionNotFound;
import quickfix.field.MsgType;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * {@link MarketDataService} that subscribes over the gateway's market data
 * sessions and keeps every watched symbol's book current.
 *
 * <p>It is a {@link FixMessageListener} for {@link SessionPurpose#MARKET_DATA}
 * sessions only, so order entry traffic never reaches it and it never reaches
 * the order handlers.</p>
 *
 * <h2>Subscriptions</h2>
 * <p>The symbols subscribed on a session are the union of the watchlists of
 * every user who selected that session; each is subscribed once, with its own
 * {@code MDReqID}, however many users watch it. SME ends every subscription at
 * logout, so all of a session's symbols are subscribed again at each logon,
 * after a {@code SecurityListRequest} for its reference data, which also asks
 * for the list again whenever reference data changes.</p>
 *
 * <p>The {@code MarketDataRequest} is the only subscription a symbol needs: SME
 * follows each snapshot with the symbol's {@code SecurityStatus (f)} and sends
 * another whenever its trading phase changes, so no
 * {@code SecurityStatusRequest (e)} is sent.</p>
 *
 * <h2>Threading</h2>
 * <p>Feed messages arrive on QuickFIX/J threads; watchlist changes and page
 * reads on web threads. Each session's state is guarded by its own monitor, and
 * watchlists by {@link #watchLock}. Outbound messages go through one sending
 * thread, so they leave in the order they were queued and a QuickFIX/J callback
 * never blocks on a send.</p>
 */
public class GatewayMarketDataService implements MarketDataService, FixMessageListener {

    private static final Logger log = LoggerFactory.getLogger(GatewayMarketDataService.class);

    /** Symbol characters SME uses; also keeps stray input out of FIX messages. */
    private static final Pattern SYMBOL = Pattern.compile("[A-Z0-9][A-Z0-9._\\-]{0,30}");

    /** Sends one message on one session. */
    @FunctionalInterface
    public interface Sender {
        void send(Message message, SessionID sessionID) throws SessionNotFound;
    }

    // ── Per-session state ────────────────────────────────────────────────────

    private static final class Feed {
        final String symbol;
        final SymbolBook book = new SymbolBook();
        String mdReqId;
        FeedState state = FeedState.WAITING;
        String detail;
        boolean hasSnapshot;
        int gaps;
        int resyncs;
        Instant lastUpdate;
        long version;
        TradingStatus tradingStatus;
        String tradeDate;

        Feed(String symbol) {
            this.symbol = symbol;
        }
    }

    private static final class SessionFeeds {
        final String sessionId;
        boolean loggedOn;
        final Map<String, Instrument> instruments = new TreeMap<>();
        long instrumentsVersion;
        String instrumentsStatus = "Reference data is requested when the session logs on.";
        /** SecurityReqID whose answers are accepted; null when none is outstanding. */
        String securityReqId;
        /** Whether that request asked for the list again whenever reference data changes. */
        boolean securityListUpdates;
        /** SecurityResponseID of the response being collected, fragment by fragment. */
        String pendingResponseId;
        final List<Instrument> pendingInstruments = new ArrayList<>();
        final Map<String, Feed> feeds = new LinkedHashMap<>();
        final Map<String, Feed> byReqId = new HashMap<>();

        SessionFeeds(String sessionId) {
            this.sessionId = sessionId;
        }
    }

    // ── Fields ───────────────────────────────────────────────────────────────

    private final Map<String, SessionID> sessionIDs;
    private final Sender sender;
    private final Executor sendExecutor;
    private final WatchlistStore store;
    private final int symbolLimit;

    private final Object watchLock = new Object();
    private final Map<String, WatchlistStore.Watch> watches;
    private final Map<String, SessionFeeds> sessions = new ConcurrentHashMap<>();

    private final AtomicLong version = new AtomicLong();
    private final AtomicLong idSeq = new AtomicLong();
    private final Object changeMonitor = new Object();
    private int waiters;   // guarded by changeMonitor

    /**
     * @param sessionIDs   the gateway's live session registry, keyed by session ID string
     * @param sender       sends a message on a session
     * @param sendExecutor runs sends; must preserve submission order
     * @param store        where watchlists are saved
     * @param symbolLimit  most symbols one user may watch
     */
    public GatewayMarketDataService(Map<String, SessionID> sessionIDs, Sender sender, Executor sendExecutor,
                                    WatchlistStore store, int symbolLimit) {
        this.sessionIDs = sessionIDs;
        this.sender = sender;
        this.sendExecutor = sendExecutor;
        this.store = store;
        this.symbolLimit = Math.max(1, symbolLimit);
        this.watches = store.load();
        Set<String> watchedSessions = new LinkedHashSet<>();
        for (WatchlistStore.Watch w : watches.values()) {
            if (w.sessionId != null) watchedSessions.add(w.sessionId);
        }
        watchedSessions.forEach(this::reconcile);
    }

    /** One ordered daemon thread for outbound market data requests. */
    public static Executor defaultSendExecutor() {
        return Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "market-data-sender");
            t.setDaemon(true);
            return t;
        });
    }

    // ── FixMessageListener ───────────────────────────────────────────────────

    @Override
    public boolean accepts(SessionPurpose purpose) {
        return purpose == SessionPurpose.MARKET_DATA;
    }

    @Override
    public void onLogon(SessionID sid) {
        SessionFeeds sf = feedsFor(sid.toString());
        synchronized (sf) {
            sf.loggedOn = true;
            sf.byReqId.clear();
            requestSecurityListLocked(sf, true);
            for (Feed f : sf.feeds.values()) subscribeLocked(sf, f, FeedState.SUBSCRIBING, null);
            log.info("Market data session {} logged on: requested reference data and {} symbol(s)",
                    sid, sf.feeds.size());
        }
        signal();
    }

    @Override
    public void onLogout(SessionID sid) {
        SessionFeeds sf = sessions.get(sid.toString());
        if (sf == null) return;
        synchronized (sf) {
            sf.loggedOn = false;
            sf.byReqId.clear();
            sf.securityReqId = null;
            sf.pendingResponseId = null;
            sf.pendingInstruments.clear();
            if (sf.instruments.isEmpty()) {
                sf.instrumentsStatus = "Reference data is requested when the session logs on.";
            }
            long v = signal();
            for (Feed f : sf.feeds.values()) {
                // SME ends every subscription at logout. Keep the last state on
                // screen, marked stale, rather than blanking it.
                f.mdReqId = null;
                f.state = f.hasSnapshot ? FeedState.DISCONNECTED : FeedState.WAITING;
                f.detail = null;
                f.hasSnapshot = false;
                f.version = v;
            }
        }
    }

    @Override
    public void onInbound(SessionID sid, Message message) {
        String type = MarketDataMessages.msgType(message);
        if (type == null) return;
        SessionFeeds sf = feedsFor(sid.toString());
        try {
            switch (type) {
                case MsgType.MARKET_DATA_SNAPSHOT_FULL_REFRESH -> onSnapshot(sf, message);
                case MsgType.MARKET_DATA_INCREMENTAL_REFRESH -> onIncremental(sf, message);
                case MsgType.MARKET_DATA_REQUEST_REJECT -> onRequestReject(sf, message);
                case MarketDataMessages.SECURITY_LIST -> onSecurityList(sf, message);
                case MarketDataMessages.SECURITY_STATUS_MSG -> onSecurityStatus(sf, message);
                case MsgType.BUSINESS_MESSAGE_REJECT -> onBusinessReject(sf, message);
                default -> { /* not a market data message */ }
            }
        } catch (RuntimeException e) {
            // A malformed message must not take the session's thread down with it.
            log.warn("Could not process market data message {} on {}: {}", type, sid, e.toString(), e);
        }
    }

    private void onSnapshot(SessionFeeds sf, Message m) {
        String reqId = MarketDataMessages.str(m, MarketDataMessages.MD_REQ_ID);
        String symbol = MarketDataMessages.str(m, MarketDataMessages.SYMBOL);
        Instant time = firstNonNull(
                MarketDataMessages.timestamp(MarketDataMessages.str(m, MarketDataMessages.LAST_UPDATE_TIME)),
                sendingTime(m));
        synchronized (sf) {
            Feed f = sf.byReqId.get(reqId);
            if (f == null || (symbol != null && !symbol.equals(f.symbol))) return;
            String tradeDate = MarketDataMessages.str(m, MarketDataMessages.TRADE_DATE);
            // At a new business day SME sends every subscription a fresh W with the
            // next TradeDate. Any other W for a live book is SME resynchronising a
            // subscriber that fell behind, or the answer to the request sent after a gap.
            boolean newDay = f.hasSnapshot && tradeDate != null && f.tradeDate != null
                    && !tradeDate.equals(f.tradeDate);
            if (f.hasSnapshot && !newDay) f.resyncs++;
            if (tradeDate != null) f.tradeDate = tradeDate;
            // The W carries only the status code; the f that follows it brings the
            // phase. Keep the known phase if the code still matches it.
            String code = MarketDataMessages.str(m, MarketDataMessages.MD_SECURITY_TRADING_STATUS);
            if (code != null && (newDay || f.tradingStatus == null
                    || !code.equals(f.tradingStatus.statusCode()))) {
                f.tradingStatus = new TradingStatus(null, null, null, code, f.tradeDate, time);
            }
            f.book.applySnapshot(MarketDataMessages.entries(m), time);
            f.hasSnapshot = true;
            f.state = FeedState.LIVE;
            f.detail = null;
            f.lastUpdate = time;
            f.version = signal();
        }
    }

    private void onIncremental(SessionFeeds sf, Message m) {
        String reqId = MarketDataMessages.str(m, MarketDataMessages.MD_REQ_ID);
        Instant time = sendingTime(m);
        List<MdEntry> entries = MarketDataMessages.entries(m);
        synchronized (sf) {
            Feed f = sf.byReqId.get(reqId);
            // SME sends no X before a subscription's W; anything else is stale.
            if (f == null || !f.hasSnapshot) return;
            boolean changed = false;
            for (MdEntry e : entries) {
                if (e.symbol() != null && !e.symbol().equals(f.symbol)) continue;
                SymbolBook.Outcome outcome = f.book.applyIncremental(e, time);
                if (outcome == SymbolBook.Outcome.GAP) {
                    f.gaps++;
                    String why = "RptSeq gap: expected " + (f.book.rptSeq() + 1) + ", got " + e.rptSeq();
                    log.warn("Market data gap on {} {}: {}; resubscribing", sf.sessionId, f.symbol, why);
                    resubscribeLocked(sf, f, why);
                    changed = true;
                    break;
                }
                changed |= outcome == SymbolBook.Outcome.APPLIED;
            }
            if (changed) {
                f.lastUpdate = time;
                f.version = signal();
            }
        }
    }

    private void onRequestReject(SessionFeeds sf, Message m) {
        String reqId = MarketDataMessages.str(m, MarketDataMessages.MD_REQ_ID);
        String text = MarketDataMessages.str(m, MarketDataMessages.TEXT);
        String reason = MarketDataMessages.str(m, MarketDataMessages.MD_REQ_REJ_REASON);
        synchronized (sf) {
            Feed f = sf.byReqId.remove(reqId);
            if (f == null) {
                log.info("Market data request {} on {} rejected: {}", reqId, sf.sessionId, text);
                return;
            }
            f.mdReqId = null;
            f.state = FeedState.REJECTED;
            f.detail = text != null ? text : "MDReqRejReason " + reason;
            f.version = signal();
            log.info("Market data request for {} on {} rejected: {}", f.symbol, sf.sessionId, f.detail);
        }
    }

    /**
     * Asks for the instrument list. With {@code updates} the venue sends it again
     * whenever reference data changes, which it does at every new business day.
     */
    private void requestSecurityListLocked(SessionFeeds sf, boolean updates) {
        sf.securityReqId = nextId("SL");
        sf.securityListUpdates = updates;
        sf.pendingResponseId = null;
        sf.pendingInstruments.clear();
        sf.instrumentsStatus = "Requesting reference data…";
        send(sf, MarketDataMessages.securityListRequest(sf.securityReqId, updates));
    }

    private void onSecurityList(SessionFeeds sf, Message m) {
        String reqId = MarketDataMessages.str(m, MarketDataMessages.SECURITY_REQ_ID);
        String result = MarketDataMessages.str(m, MarketDataMessages.SECURITY_REQUEST_RESULT);
        synchronized (sf) {
            if (sf.securityReqId == null || !sf.securityReqId.equals(reqId)) return;
            if (result != null && !"0".equals(result)) {
                String reason = MarketDataMessages.str(m, MarketDataMessages.SECURITY_REJECT_REASON);
                if (sf.securityListUpdates && "1".equals(result) && "3".equals(reason)) {
                    // A venue that does not offer reference data updates refuses the
                    // request type. A one-off list is still far better than none.
                    log.info("Market data session {} does not send reference data updates; "
                            + "requesting the list once", sf.sessionId);
                    requestSecurityListLocked(sf, false);
                    return;
                }
                sf.securityReqId = null;
                sf.pendingInstruments.clear();
                sf.instrumentsStatus = "Reference data refused: SecurityRequestResult " + result
                        + ", SecurityRejectReason " + reason;
                sf.instrumentsVersion = signal();
                return;
            }
            // Fragments of one response share a SecurityResponseID; a new ID is a new
            // response, such as the list the venue resends at a new business day.
            String responseId = MarketDataMessages.str(m, MarketDataMessages.SECURITY_RESPONSE_ID);
            if (!java.util.Objects.equals(responseId, sf.pendingResponseId)) {
                sf.pendingInstruments.clear();
                sf.pendingResponseId = responseId;
            }
            sf.pendingInstruments.addAll(MarketDataMessages.instruments(m));
            // Keep fragments until the one marked last; absent means a single message.
            if ("N".equals(MarketDataMessages.str(m, MarketDataMessages.LAST_FRAGMENT))) return;

            sf.instruments.clear();
            for (Instrument i : sf.pendingInstruments) sf.instruments.put(i.symbol(), i);
            sf.pendingInstruments.clear();
            sf.pendingResponseId = null;
            // A subscribed request keeps receiving lists; a one-off is finished.
            if (!sf.securityListUpdates) sf.securityReqId = null;
            sf.instrumentsStatus = null;
            long v = signal();
            sf.instrumentsVersion = v;
            // Every card shows its instrument's reference data, so all changed.
            for (Feed f : sf.feeds.values()) f.version = v;
            log.info("Market data session {}: {} instrument(s) in reference data", sf.sessionId,
                    sf.instruments.size());
        }
    }

    private void onBusinessReject(SessionFeeds sf, Message m) {
        String refType = MarketDataMessages.str(m, MarketDataMessages.REF_MSG_TYPE);
        String text = MarketDataMessages.str(m, MarketDataMessages.TEXT);
        log.info("Business message reject on {} for MsgType {}: {}", sf.sessionId, refType, text);
        if (MarketDataMessages.SECURITY_LIST_REQUEST.equals(refType)) {
            synchronized (sf) {
                sf.securityReqId = null;
                sf.instrumentsStatus = "The venue does not support SecurityListRequest"
                        + (text != null ? ": " + text : "");
                sf.instrumentsVersion = signal();
            }
        }
    }

    /**
     * A symbol's trading phase. Every market data subscription gets one after each
     * W and one whenever the phase changes, carrying the subscription's MDReqID in
     * SecurityStatusReqID — so the status needs no request of its own, and one
     * for a replaced subscription is recognised and ignored.
     */
    private void onSecurityStatus(SessionFeeds sf, Message m) {
        String reqId = MarketDataMessages.str(m, MarketDataMessages.SECURITY_STATUS_REQ_ID);
        String symbol = MarketDataMessages.str(m, MarketDataMessages.SYMBOL);
        TradingStatus status = MarketDataMessages.tradingStatus(m, sendingTime(m));
        synchronized (sf) {
            Feed f = sf.byReqId.get(reqId);
            if (f == null || (symbol != null && !symbol.equals(f.symbol))) return;
            f.tradingStatus = status;
            if (status.tradeDate() != null) f.tradeDate = status.tradeDate();
            f.version = signal();
        }
    }

    // ── Subscription management (caller holds the session's monitor) ─────────

    private void subscribeLocked(SessionFeeds sf, Feed f, FeedState state, String detail) {
        f.mdReqId = nextId("MD");
        f.state = state;
        f.detail = detail;
        sf.byReqId.put(f.mdReqId, f);
        f.version = signal();
        send(sf, MarketDataMessages.subscribe(f.mdReqId, f.symbol));
    }

    /**
     * Replaces a subscription whose updates can no longer be trusted. A new
     * MDReqID, rather than reusing the old one, means any update still in flight
     * for the old subscription is recognised and ignored.
     */
    private void resubscribeLocked(SessionFeeds sf, Feed f, String why) {
        if (f.mdReqId != null) {
            sf.byReqId.remove(f.mdReqId);
            send(sf, MarketDataMessages.unsubscribe(f.mdReqId, f.symbol));
        }
        subscribeLocked(sf, f, FeedState.RESYNCING, why);
    }

    /** Makes the session's subscriptions match the union of its watchers' symbols. */
    private void reconcile(String sessionId) {
        if (sessionId == null) return;
        Set<String> wanted = new LinkedHashSet<>();
        synchronized (watchLock) {
            for (WatchlistStore.Watch w : watches.values()) {
                if (sessionId.equals(w.sessionId)) wanted.addAll(w.symbols);
            }
        }
        SessionFeeds sf = feedsFor(sessionId);
        synchronized (sf) {
            for (String symbol : wanted) {
                if (sf.feeds.containsKey(symbol)) continue;
                Feed f = new Feed(symbol);
                sf.feeds.put(symbol, f);
                if (sf.loggedOn) {
                    subscribeLocked(sf, f, FeedState.SUBSCRIBING, null);
                } else {
                    f.version = signal();
                }
            }
            for (var it = sf.feeds.values().iterator(); it.hasNext(); ) {
                Feed f = it.next();
                if (wanted.contains(f.symbol)) continue;
                if (sf.loggedOn && f.mdReqId != null) {
                    sf.byReqId.remove(f.mdReqId);
                    send(sf, MarketDataMessages.unsubscribe(f.mdReqId, f.symbol));
                }
                it.remove();
            }
        }
        signal();
    }

    private void send(SessionFeeds sf, Message m) {
        SessionID sid = sessionIDs.get(sf.sessionId);
        if (sid == null) return;
        sendExecutor.execute(() -> {
            try {
                sender.send(m, sid);
            } catch (SessionNotFound | RuntimeException e) {
                log.warn("Could not send {} on {}: {}", MarketDataMessages.msgType(m), sid, e.toString());
            }
        });
    }

    // ── MarketDataService ────────────────────────────────────────────────────

    @Override
    public Optional<String> getSelectedSession(String username) {
        synchronized (watchLock) {
            WatchlistStore.Watch w = watches.get(username);
            return Optional.ofNullable(w != null ? w.sessionId : null);
        }
    }

    @Override
    public void selectSession(String username, String sessionId) {
        if (username == null) return;
        String previous;
        synchronized (watchLock) {
            WatchlistStore.Watch w = watches.computeIfAbsent(username, k -> new WatchlistStore.Watch());
            previous = w.sessionId;
            if (sessionId != null && sessionId.equals(previous)) return;
            w.sessionId = sessionId;
            store.save(watches);
        }
        reconcile(previous);
        reconcile(sessionId);
    }

    @Override
    public List<String> getWatchlist(String username) {
        synchronized (watchLock) {
            WatchlistStore.Watch w = watches.get(username);
            return w != null ? List.copyOf(w.symbols) : List.of();
        }
    }

    @Override
    public void addSymbol(String username, String symbol) {
        String s = normalise(symbol);
        if (s.isEmpty()) throw new WatchlistException("Enter a symbol.");
        if (!SYMBOL.matcher(s).matches()) throw new WatchlistException("'" + symbol + "' is not a valid symbol.");
        String sessionId;
        synchronized (watchLock) {
            WatchlistStore.Watch w = watches.get(username);
            if (w == null || w.sessionId == null) {
                throw new WatchlistException("Select a market data session first.");
            }
            if (w.symbols.contains(s)) return;
            if (w.symbols.size() >= symbolLimit) {
                throw new WatchlistException("You are watching " + w.symbols.size() + " symbols, the most allowed ("
                        + symbolLimit + "). Remove one to add " + s + ".");
            }
            SessionFeeds sf = sessions.get(w.sessionId);
            if (sf != null) {
                synchronized (sf) {
                    if (!sf.instruments.isEmpty() && !sf.instruments.containsKey(s)) {
                        throw new WatchlistException(s + " is not in the venue's instrument list.");
                    }
                }
            }
            w.symbols.add(s);
            sessionId = w.sessionId;
            store.save(watches);
        }
        reconcile(sessionId);
    }

    @Override
    public void removeSymbol(String username, String symbol) {
        String s = normalise(symbol);
        String sessionId;
        synchronized (watchLock) {
            WatchlistStore.Watch w = watches.get(username);
            if (w == null || !w.symbols.remove(s)) return;
            sessionId = w.sessionId;
            store.save(watches);
        }
        reconcile(sessionId);
    }

    @Override
    public int getSymbolLimit() {
        return symbolLimit;
    }

    @Override
    public List<Instrument> getInstruments(String sessionId) {
        SessionFeeds sf = sessionId != null ? sessions.get(sessionId) : null;
        if (sf == null) return List.of();
        synchronized (sf) {
            return List.copyOf(sf.instruments.values());
        }
    }

    @Override
    public int getInstrumentCount(String sessionId) {
        SessionFeeds sf = sessionId != null ? sessions.get(sessionId) : null;
        if (sf == null) return 0;
        synchronized (sf) {
            return sf.instruments.size();
        }
    }

    @Override
    public String getInstrumentsStatus(String sessionId) {
        SessionFeeds sf = sessionId != null ? sessions.get(sessionId) : null;
        if (sf == null) return "Reference data is requested when the session logs on.";
        synchronized (sf) {
            return sf.instrumentsStatus;
        }
    }

    @Override
    public long getInstrumentsVersion(String sessionId) {
        SessionFeeds sf = sessionId != null ? sessions.get(sessionId) : null;
        if (sf == null) return 0;
        synchronized (sf) {
            return sf.instrumentsVersion;
        }
    }

    @Override
    public Optional<SymbolSnapshot> getSnapshot(String sessionId, String symbol, int depth) {
        SessionFeeds sf = sessionId != null ? sessions.get(sessionId) : null;
        if (sf == null) return Optional.empty();
        synchronized (sf) {
            Feed f = sf.feeds.get(normalise(symbol));
            if (f == null) return Optional.empty();
            SymbolBook.Builder b = new SymbolBook.Builder();
            f.book.copyInto(b, Math.max(0, depth));
            return Optional.of(new SymbolSnapshot(f.symbol, f.state, f.detail,
                    b.bids, b.offers, b.bidLevels, b.offerLevels, b.lastTrade,
                    b.open, b.high, b.low, b.vwap, b.volume, b.reference, b.rptSeq,
                    f.mdReqId, f.gaps, f.resyncs, f.lastUpdate, f.version,
                    sf.instruments.get(f.symbol), f.tradingStatus, f.tradeDate, b.auction));
        }
    }

    @Override
    public long currentVersion() {
        return version.get();
    }

    @Override
    public long awaitChange(long since, Duration maxWait) throws InterruptedException {
        long deadline = System.nanoTime() + maxWait.toNanos();
        synchronized (changeMonitor) {
            waiters++;
            try {
                while (version.get() <= since) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) break;
                    TimeUnit.NANOSECONDS.timedWait(changeMonitor, remaining);
                }
            } finally {
                waiters--;
            }
        }
        return version.get();
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private SessionFeeds feedsFor(String sessionId) {
        return sessions.computeIfAbsent(sessionId, SessionFeeds::new);
    }

    /** Bumps the change version and wakes anyone waiting for it. */
    private long signal() {
        long v = version.incrementAndGet();
        synchronized (changeMonitor) {
            if (waiters > 0) changeMonitor.notifyAll();
        }
        return v;
    }

    private String nextId(String prefix) {
        return "FXL-" + prefix + "-" + idSeq.incrementAndGet();
    }

    private static String normalise(String symbol) {
        return symbol == null ? "" : symbol.trim().toUpperCase(java.util.Locale.ROOT);
    }

    private static Instant sendingTime(Message m) {
        Instant t = MarketDataMessages.timestamp(MarketDataMessages.str(m.getHeader(), MarketDataMessages.SENDING_TIME));
        return t != null ? t : Instant.now();
    }

    private static Instant firstNonNull(Instant a, Instant b) {
        return a != null ? a : b;
    }
}

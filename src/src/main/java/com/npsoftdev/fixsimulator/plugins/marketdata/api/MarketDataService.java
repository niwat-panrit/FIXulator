package com.npsoftdev.fixsimulator.plugins.marketdata.api;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * Market data for the Market info page: each user's choice of market data
 * session and watchlist, and the live state of every watched symbol.
 *
 * <p>Watchlists are per user and saved, so they survive sign-out and restarts.
 * The service subscribes each symbol once per session, however many users watch
 * it, and unsubscribes when the last of them stops. Selecting a market data
 * session is separate from the order entry session chosen in the topbar: one
 * never changes the other.</p>
 */
public interface MarketDataService {

    /** Thrown when a watchlist change is refused; the message is shown to the user. */
    class WatchlistException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        public WatchlistException(String message) { super(message); }
    }

    /** The market data session the user selected, if any. */
    Optional<String> getSelectedSession(String username);

    /** Selects the market data session the user's watchlist is subscribed on. */
    void selectSession(String username, String sessionId);

    /** The user's watched symbols, in the order they were added. */
    List<String> getWatchlist(String username);

    /**
     * Adds a symbol to the user's watchlist and subscribes it on their selected
     * session. Adding a symbol already watched does nothing.
     *
     * @throws WatchlistException when no session is selected, the symbol is
     *         malformed or not listed by the venue, or the watchlist is at
     *         {@link #getSymbolLimit()}
     */
    void addSymbol(String username, String symbol);

    /** Removes a symbol from the user's watchlist; unknown symbols are ignored. */
    void removeSymbol(String username, String symbol);

    /**
     * The most symbols one user may watch. A soft limit: it refuses additions,
     * but never removes symbols a user already has if it is lowered.
     */
    int getSymbolLimit();

    /** The instruments the session's venue lists, by symbol; empty until its SecurityList arrives. */
    List<Instrument> getInstruments(String sessionId);

    /** How many instruments the session's venue lists; cheaper than {@link #getInstruments}. */
    int getInstrumentCount(String sessionId);

    /** A note about the session's reference data — why it is missing, say — or null. */
    String getInstrumentsStatus(String sessionId);

    /** Rises whenever the session's instrument list changes. */
    long getInstrumentsVersion(String sessionId);

    /**
     * The current state of {@code symbol} on {@code sessionId}, with at most
     * {@code depth} price levels per side; empty when nobody watches it there.
     */
    Optional<SymbolSnapshot> getSnapshot(String sessionId, String symbol, int depth);

    /** A number that rises on every change the service makes. */
    long currentVersion();

    /**
     * Blocks until {@link #currentVersion()} exceeds {@code since} or
     * {@code maxWait} passes, and returns the version then. Lets the page wait
     * for the next update instead of polling for it.
     */
    long awaitChange(long since, Duration maxWait) throws InterruptedException;
}

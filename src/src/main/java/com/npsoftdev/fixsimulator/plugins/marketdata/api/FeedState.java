package com.npsoftdev.fixsimulator.plugins.marketdata.api;

/** Where one symbol's market data subscription stands. */
public enum FeedState {

    /** The market data session is not logged on; the request goes out at logon. */
    WAITING("Waiting for session"),

    /** A {@code MarketDataRequest (V)} was sent and its snapshot has not arrived. */
    SUBSCRIBING("Subscribing"),

    /** Snapshot loaded; incremental updates are being applied. */
    LIVE("Live"),

    /**
     * A gap in {@code RptSeq} showed data was missed; the subscription was
     * replaced and the book is rebuilding from a new snapshot.
     */
    RESYNCING("Resyncing"),

    /** The venue refused the request with a {@code MarketDataRequestReject (Y)}. */
    REJECTED("Rejected"),

    /** The session logged out. The last known state is still shown, but is stale. */
    DISCONNECTED("Disconnected");

    private final String label;

    FeedState(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}

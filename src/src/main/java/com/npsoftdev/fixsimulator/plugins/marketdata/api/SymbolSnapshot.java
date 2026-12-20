package com.npsoftdev.fixsimulator.plugins.marketdata.api;

import java.io.Serializable;
import java.time.Instant;
import java.util.List;

/**
 * A consistent, immutable copy of one symbol's market data at one moment, as the
 * Market info page shows it. Prices are decimal strings exactly as the venue sent
 * them; any statistic the symbol has not produced yet today is null.
 */
public record SymbolSnapshot(
        String       symbol,
        FeedState    state,
        String       stateDetail,      // e.g. the venue's reject text; null when nothing to add
        List<Level>  bids,             // best (highest) first, at most the requested depth
        List<Level>  offers,           // best (lowest) first, at most the requested depth
        int          bidLevels,        // total price levels held on each side,
        int          offerLevels,      //   which can exceed the depth shown
        LastTrade    lastTrade,
        String       open,
        String       high,
        String       low,
        String       vwap,
        Long         volume,
        String       referencePrice,   // prior close, from the feed's MDEntryType 5
        long         rptSeq,           // last RptSeq applied, or -1 before the first
        String       mdReqId,
        int          gaps,             // RptSeq gaps detected since the symbol was added
        int          resyncs,          // snapshots that replaced a live book
        Instant      lastUpdate,
        long         version,          // rises on every change; compare to skip unchanged symbols
        Instrument   instrument        // reference data, or null until the SecurityList arrives
) implements Serializable {

    /** One aggregated price level. */
    public record Level(String price, long size, int orders) implements Serializable {}

    /** The symbol's most recent trade. {@code aggressorSide} is '1' buy, '2' sell, or null. */
    public record LastTrade(String price, long quantity, String tradeId, Character aggressorSide,
                            Instant time) implements Serializable {}

    public SymbolSnapshot {
        bids = bids == null ? List.of() : List.copyOf(bids);
        offers = offers == null ? List.of() : List.copyOf(offers);
    }
}

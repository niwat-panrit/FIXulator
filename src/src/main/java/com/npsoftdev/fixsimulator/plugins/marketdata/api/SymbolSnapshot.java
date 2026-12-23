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
        Instrument   instrument,       // reference data, or null until the SecurityList arrives
        TradingStatus tradingStatus,   // trading phase, or null until the venue sends one
        String       tradeDate,        // business date of the book, YYYYMMDD, when the venue sends one
        Auction      auction           // indicative price and imbalance; null outside a call auction
) implements Serializable {

    /**
     * What a call auction would do if it ended now. Either half can be absent:
     * no price may be able to form, and a balanced book has no imbalance.
     *
     * @param price          indicative price (MDEntryType Q), the price that trades the most volume
     * @param volume         volume that would trade at it
     * @param imbalance      surplus volume on the heavier side (MDEntryType A)
     * @param imbalanceSide  'P' more buyers, 'Q' more sellers (TradeCondition 277)
     */
    public record Auction(String price, Long volume, Long imbalance, Character imbalanceSide)
            implements Serializable {

        /** "Buy", "Sell", or null when the venue did not say. */
        public String imbalanceSideLabel() {
            if (imbalanceSide == null) return null;
            return imbalanceSide == 'P' ? "Buy" : imbalanceSide == 'Q' ? "Sell" : String.valueOf(imbalanceSide);
        }
    }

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

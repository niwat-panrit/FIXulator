package com.npsoftdev.fixsimulator.plugins.marketdata.internal;

import com.npsoftdev.fixsimulator.plugins.marketdata.api.SymbolSnapshot;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * One symbol's aggregated order book, last trade and statistics, built from a
 * snapshot {@code (W)} and kept current with incremental updates {@code (X)},
 * following "Interpreting the feed" in the SME specification.
 *
 * <p>Not thread-safe: the caller serialises access.</p>
 */
final class SymbolBook {

    /** What applying one incremental entry did. */
    enum Outcome {
        /** The entry changed the book. */
        APPLIED,
        /** The entry's {@code RptSeq} is already reflected in the book; it was skipped. */
        ALREADY_APPLIED,
        /** The entry's {@code RptSeq} skips numbers: data was missed and the book is now unreliable. */
        GAP
    }

    private record Level(String priceText, long size, int orders) {}

    private final TreeMap<BigDecimal, Level> bids = new TreeMap<>(Collections.reverseOrder());
    private final TreeMap<BigDecimal, Level> offers = new TreeMap<>();

    private SymbolSnapshot.LastTrade lastTrade;
    private String open;
    private String high;
    private String low;
    private String vwap;
    private Long volume;
    private String reference;

    // Call auction state; all null outside an auction.
    private String indicativePrice;
    private Long indicativeVolume;
    private Long imbalance;
    private Character imbalanceSide;

    /** Last RptSeq applied, or -1 when unknown (before a snapshot, or one with no entries). */
    private long rptSeq = -1;

    /** Replaces everything with the content of a snapshot. */
    void applySnapshot(List<MdEntry> entries, Instant time) {
        bids.clear();
        offers.clear();
        lastTrade = null;
        open = high = low = vwap = reference = null;
        volume = null;
        clearIndicative();
        clearImbalance();
        rptSeq = -1;
        for (MdEntry e : entries) {
            switch (e.type()) {
                case MdEntry.BID, MdEntry.OFFER -> putLevel(e);
                case MdEntry.TRADE -> lastTrade = trade(e, time);
                case MdEntry.AUCTION_PRICE -> setIndicative(e);
                case MdEntry.IMBALANCE -> setImbalance(e);
                default -> applyStatistic(e);
            }
            // Every entry of a snapshot carries the same RptSeq: the last one it reflects.
            if (e.rptSeq() != null) rptSeq = Math.max(rptSeq, e.rptSeq());
        }
    }

    /**
     * Applies one incremental entry. A full, unfiltered subscriber sees every
     * RptSeq, each one more than the last, so a larger step means a lost update.
     * An entry at or below the last RptSeq is already in the book — typically one
     * the snapshot reflected — and is skipped.
     */
    Outcome applyIncremental(MdEntry e, Instant time) {
        Long seq = e.rptSeq();
        if (seq != null && rptSeq >= 0) {
            if (seq <= rptSeq) return Outcome.ALREADY_APPLIED;
            if (seq > rptSeq + 1) return Outcome.GAP;
        }
        switch (e.type()) {
            case MdEntry.BID, MdEntry.OFFER -> {
                if (isDelete(e)) {
                    if (e.price() != null) side(e.type()).remove(e.price());
                } else {
                    putLevel(e);
                }
            }
            case MdEntry.TRADE -> lastTrade = trade(e, time);
            // Indicative price and imbalance: new or change replaces, delete removes.
            case MdEntry.AUCTION_PRICE -> {
                if (isDelete(e)) clearIndicative(); else setIndicative(e);
            }
            case MdEntry.IMBALANCE -> {
                if (isDelete(e)) clearImbalance(); else setImbalance(e);
            }
            default -> applyStatistic(e);
        }
        if (seq != null) rptSeq = seq;
        return Outcome.APPLIED;
    }

    long rptSeq() {
        return rptSeq;
    }

    /** Copies the book into the snapshot fields, at most {@code depth} levels per side. */
    void copyInto(Builder b, int depth) {
        b.bids = top(bids, depth);
        b.offers = top(offers, depth);
        b.bidLevels = bids.size();
        b.offerLevels = offers.size();
        b.lastTrade = lastTrade;
        b.open = open;
        b.high = high;
        b.low = low;
        b.vwap = vwap;
        b.volume = volume;
        b.reference = reference;
        b.rptSeq = rptSeq;
        b.auction = indicativePrice == null && imbalance == null ? null
                : new SymbolSnapshot.Auction(indicativePrice, indicativeVolume, imbalance, imbalanceSide);
    }

    /** The parts of a {@link SymbolSnapshot} the book supplies. */
    static final class Builder {
        List<SymbolSnapshot.Level> bids = List.of();
        List<SymbolSnapshot.Level> offers = List.of();
        int bidLevels;
        int offerLevels;
        SymbolSnapshot.LastTrade lastTrade;
        String open, high, low, vwap, reference;
        Long volume;
        long rptSeq = -1;
        SymbolSnapshot.Auction auction;
    }

    // ── Internals ────────────────────────────────────────────────────────────

    private void putLevel(MdEntry e) {
        if (e.price() == null) return;
        side(e.type()).put(e.price(), new Level(e.priceText().trim(),
                e.size() != null ? e.size() : 0L,
                e.orders() != null ? e.orders() : 0));
    }

    private static boolean isDelete(MdEntry e) {
        return e.action() != null && e.action() == MdEntry.DELETE;
    }

    private void setIndicative(MdEntry e) {
        indicativePrice = e.priceText() != null ? e.priceText().trim() : null;
        indicativeVolume = e.size();
    }

    private void clearIndicative() {
        indicativePrice = null;
        indicativeVolume = null;
    }

    private void setImbalance(MdEntry e) {
        imbalance = e.size();
        imbalanceSide = e.tradeCondition();
    }

    private void clearImbalance() {
        imbalance = null;
        imbalanceSide = null;
    }

    private TreeMap<BigDecimal, Level> side(char type) {
        return type == MdEntry.BID ? bids : offers;
    }

    private void applyStatistic(MdEntry e) {
        String px = e.priceText() != null ? e.priceText().trim() : null;
        switch (e.type()) {
            case MdEntry.OPEN -> open = px;
            case MdEntry.HIGH -> high = px;
            case MdEntry.LOW -> low = px;
            case MdEntry.VWAP -> vwap = px;
            case MdEntry.REFERENCE -> reference = px;
            case MdEntry.VOLUME -> volume = e.size();
            default -> { /* an entry type SME does not send; nothing to keep */ }
        }
    }

    private static SymbolSnapshot.LastTrade trade(MdEntry e, Instant time) {
        return new SymbolSnapshot.LastTrade(
                e.priceText() != null ? e.priceText().trim() : null,
                e.size() != null ? e.size() : 0L,
                e.tradeId(), e.aggressor(), time);
    }

    private static List<SymbolSnapshot.Level> top(TreeMap<BigDecimal, Level> side, int depth) {
        List<SymbolSnapshot.Level> out = new ArrayList<>(Math.min(depth, side.size()));
        for (Map.Entry<BigDecimal, Level> lv : side.entrySet()) {
            if (out.size() >= depth) break;
            Level l = lv.getValue();
            out.add(new SymbolSnapshot.Level(l.priceText(), l.size(), l.orders()));
        }
        return out;
    }
}

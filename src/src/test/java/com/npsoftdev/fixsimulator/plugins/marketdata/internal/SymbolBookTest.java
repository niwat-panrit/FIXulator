package com.npsoftdev.fixsimulator.plugins.marketdata.internal;

import com.npsoftdev.fixsimulator.plugins.marketdata.api.SymbolSnapshot;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Building and maintaining one symbol's book, per "Interpreting the feed". */
class SymbolBookTest {

    private static final Instant T = Instant.parse("2026-12-19T05:47:59Z");

    @Test
    void specWalkthrough_buildsTheBookTheSpecificationDescribes() {
        SymbolBook book = new SymbolBook();
        book.applySnapshot(entries(SmeFixtures.W_EMPTY), T);
        assertEquals(0, book.rptSeq(), "RptSeq 0 before the symbol's first update of the day");

        apply(book, SmeFixtures.X_OFFER);
        apply(book, SmeFixtures.X_BID);

        SymbolBook.Builder b = copy(book);
        assertEquals(List.of(new SymbolSnapshot.Level("60.25", 200, 1)), b.bids);
        assertEquals(List.of(new SymbolSnapshot.Level("60.50", 1000, 1)), b.offers);
        assertEquals("60.50", b.reference);
        assertNull(b.lastTrade);
        assertEquals(2, book.rptSeq());
    }

    @Test
    void trade_recordsTheLastTradeAndUpdatesVolumeAndTheLevel() {
        SymbolBook book = liveBookWithOfferAndBid();
        // Spec example 6 is from a filtered subscription (RptSeq 3, 8, 9); number
        // its entries 3, 4, 5, as a full subscriber's contiguous sequence.
        for (MdEntry e : renumber(entries(SmeFixtures.X_TRADE_FILTERED), 3)) {
            assertEquals(SymbolBook.Outcome.APPLIED, book.applyIncremental(e, T));
        }

        SymbolBook.Builder b = copy(book);
        assertEquals("60.50", b.lastTrade.price());
        assertEquals(400, b.lastTrade.quantity());
        assertEquals("3", b.lastTrade.tradeId());
        assertEquals('1', b.lastTrade.aggressorSide());
        assertEquals(400L, b.volume);
        assertEquals(List.of(new SymbolSnapshot.Level("60.50", 600, 1)), b.offers);
    }

    @Test
    void delete_removesTheLevel() {
        SymbolBook book = liveBookWithOfferAndBid();
        MdEntry delete = new MdEntry('2', MdEntry.BID, "AOT", new BigDecimal("60.25"), "60.25",
                null, null, null, null, 3L);

        assertEquals(SymbolBook.Outcome.APPLIED, book.applyIncremental(delete, T));
        assertTrue(copy(book).bids.isEmpty());
    }

    @Test
    void levelsAreOrderedBestFirstAndLimitedToTheDepth() {
        SymbolBook book = new SymbolBook();
        book.applySnapshot(List.of(
                level(MdEntry.BID, "34.00", 100, 1),
                level(MdEntry.BID, "34.25", 200, 2),
                level(MdEntry.BID, "33.75", 300, 3),
                level(MdEntry.OFFER, "34.75", 100, 1),
                level(MdEntry.OFFER, "34.50", 500, 4)), T);

        SymbolBook.Builder b = new SymbolBook.Builder();
        book.copyInto(b, 2);

        assertEquals(List.of("34.25", "34.00"), b.bids.stream().map(SymbolSnapshot.Level::price).toList());
        assertEquals(List.of("34.50", "34.75"), b.offers.stream().map(SymbolSnapshot.Level::price).toList());
        assertEquals(3, b.bidLevels, "the total is kept even when fewer levels are shown");
        assertEquals(2, b.offerLevels);
    }

    @Test
    void gap_isReportedAndNotApplied() {
        SymbolBook book = liveBookWithOfferAndBid();   // RptSeq 2
        MdEntry skipped = new MdEntry('1', MdEntry.OFFER, "AOT", new BigDecimal("60.50"), "60.50",
                1L, 1, null, null, 4L);

        assertEquals(SymbolBook.Outcome.GAP, book.applyIncremental(skipped, T));
        assertEquals(1000, copy(book).offers.get(0).size(), "a gapped entry must not change the book");
        assertEquals(2, book.rptSeq());
    }

    @Test
    void entryAlreadyInTheSnapshot_isSkipped() {
        SymbolBook book = new SymbolBook();
        book.applySnapshot(entries(SmeFixtures.W_AFTER_RESTART), T);   // reflects RptSeq 10

        MdEntry old = new MdEntry('2', MdEntry.OFFER, "AOT", new BigDecimal("60.50"), "60.50",
                null, null, null, null, 9L);

        assertEquals(SymbolBook.Outcome.ALREADY_APPLIED, book.applyIncremental(old, T));
        assertEquals(1, copy(book).offers.size());
    }

    @Test
    void snapshot_replacesEverythingHeldBefore() {
        SymbolBook book = liveBookWithOfferAndBid();

        book.applySnapshot(entries(SmeFixtures.W_AFTER_RESTART), T);

        SymbolBook.Builder b = copy(book);
        assertTrue(b.bids.isEmpty(), "the bid was cancelled before the restart");
        assertEquals(List.of(new SymbolSnapshot.Level("60.50", 600, 1)), b.offers);
        assertEquals("60.50", b.lastTrade.price());
        assertEquals(400L, b.volume);
        assertNull(b.reference, "this snapshot did not ask for the reference price");
        assertEquals(10, book.rptSeq());
    }

    @Test
    void statistics_replaceTheHeldValue() {
        SymbolBook book = liveBookWithOfferAndBid();
        book.applyIncremental(stat(MdEntry.OPEN, "60.50", 3), T);
        book.applyIncremental(stat(MdEntry.HIGH, "60.50", 4), T);
        book.applyIncremental(stat(MdEntry.LOW, "60.50", 5), T);
        book.applyIncremental(stat(MdEntry.VWAP, "60.500000", 6), T);
        book.applyIncremental(stat(MdEntry.HIGH, "61.00", 7), T);

        SymbolBook.Builder b = copy(book);
        assertEquals("60.50", b.open);
        assertEquals("61.00", b.high);
        assertEquals("60.50", b.low);
        assertEquals("60.500000", b.vwap);
    }

    @Test
    void callAuction_keepsTheIndicativePriceAndImbalanceUntilDeleted() {
        SymbolBook book = new SymbolBook();
        book.applySnapshot(List.of(level(MdEntry.BID, "35.00", 1000, 1)), T);   // RptSeq 5 in the helper
        long seq = book.rptSeq();

        for (MdEntry e : renumber(entries(SmeFixtures.X_AUCTION_CROSS), seq + 1)) {
            assertEquals(SymbolBook.Outcome.APPLIED, book.applyIncremental(e, T));
        }
        SymbolBook.Builder b = copy(book);
        assertEquals(new SymbolSnapshot.Auction("35.00", 600L, 400L, 'P'), b.auction);
        assertEquals("Buy", b.auction.imbalanceSideLabel());
        assertEquals("35.00", b.bids.get(0).price());
        assertEquals("34.50", b.offers.get(0).price(), "a crossed book is normal during an auction");

        for (MdEntry e : renumber(entries(SmeFixtures.X_AUCTION_CHANGE), seq + 4)) book.applyIncremental(e, T);
        assertEquals(600L, copy(book).auction.imbalance());

        // The auction uncrosses: Q and A are deleted, each in its own entry.
        book.applyIncremental(new MdEntry('2', MdEntry.AUCTION_PRICE, "PTT", new BigDecimal("35.00"), "35.00",
                null, null, null, null, seq + 6), T);
        assertNull(copy(book).auction.price());
        assertEquals(600L, copy(book).auction.imbalance(), "the imbalance has its own delete");
        book.applyIncremental(new MdEntry('2', MdEntry.IMBALANCE, "PTT", null, null,
                null, null, null, null, seq + 7), T);
        assertNull(copy(book).auction, "no auction state outside an auction");
    }

    @Test
    void auctionUncross_tradeHasNoAggressor() {
        SymbolBook book = liveBookWithOfferAndBid();
        book.applyIncremental(new MdEntry('0', MdEntry.TRADE, "AOT", new BigDecimal("60.50"), "60.50",
                600L, null, "7", null, 3L), T);

        assertNull(copy(book).lastTrade.aggressorSide());
    }

    @Test
    void snapshotDuringAnAuction_loadsTheIndicativePriceAndImbalance() {
        SymbolBook book = new SymbolBook();
        book.applySnapshot(List.of(
                new MdEntry(null, MdEntry.AUCTION_PRICE, null, new BigDecimal("35.00"), "35.00", 600L,
                        null, null, null, 4L),
                new MdEntry(null, MdEntry.IMBALANCE, null, null, null, 400L, null, null, null, 4L, 'Q')), T);

        assertEquals(new SymbolSnapshot.Auction("35.00", 600L, 400L, 'Q'), copy(book).auction);
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private static SymbolBook liveBookWithOfferAndBid() {
        SymbolBook book = new SymbolBook();
        book.applySnapshot(entries(SmeFixtures.W_EMPTY), T);
        apply(book, SmeFixtures.X_OFFER);
        apply(book, SmeFixtures.X_BID);
        return book;
    }

    private static void apply(SymbolBook book, String raw) {
        for (MdEntry e : entries(raw)) assertEquals(SymbolBook.Outcome.APPLIED, book.applyIncremental(e, T));
    }

    private static List<MdEntry> entries(String raw) {
        return MarketDataMessages.entries(SmeFixtures.parse(raw));
    }

    private static List<MdEntry> renumber(List<MdEntry> entries, long first) {
        long[] next = {first};
        return entries.stream().map(e -> new MdEntry(e.action(), e.type(), e.symbol(), e.price(),
                e.priceText(), e.size(), e.orders(), e.tradeId(), e.aggressor(), next[0]++,
                e.tradeCondition())).toList();
    }

    private static SymbolBook.Builder copy(SymbolBook book) {
        SymbolBook.Builder b = new SymbolBook.Builder();
        book.copyInto(b, 10);
        return b;
    }

    private static MdEntry level(char type, String px, long size, int orders) {
        return new MdEntry(null, type, null, new BigDecimal(px), px, size, orders, null, null, 5L);
    }

    private static MdEntry stat(char type, String px, long seq) {
        return new MdEntry('0', type, "AOT", new BigDecimal(px), px, null, null, null, null, seq);
    }
}

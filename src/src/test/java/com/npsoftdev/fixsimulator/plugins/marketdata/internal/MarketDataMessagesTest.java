package com.npsoftdev.fixsimulator.plugins.marketdata.internal;

import com.npsoftdev.fixsimulator.plugins.marketdata.api.Instrument;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import quickfix.Message;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Reading and writing the messages of the SME market data specification, using
 * the specification's own examples.
 */
class MarketDataMessagesTest {

    @Nested
    class Outbound {

        @Test
        void subscribe_isSnapshotPlusUpdatesForTheFullBookAndEveryEntryType() {
            String fix = MarketDataMessages.subscribe("FXL-MD-1", "AOT").toString();

            assertTrue(fix.contains("\u000135=V\u0001"), fix);
            assertTrue(fix.contains("\u0001146=1\u000155=AOT\u0001"), "symbol in NoRelatedSym: " + fix);
            assertTrue(fix.contains("\u0001262=FXL-MD-1\u0001"), fix);
            assertTrue(fix.contains("\u0001263=1\u0001"), "snapshot then updates: " + fix);
            assertTrue(fix.contains("\u0001264=0\u0001"), "full book: " + fix);
            assertTrue(fix.contains("\u0001265=1\u0001"), "incremental refresh: " + fix);
            // No NoMDEntryTypes: every type, which keeps RptSeq contiguous for gap detection.
            assertFalse(fix.contains("\u0001267="), fix);
        }

        @Test
        void unsubscribe_namesTheSubscriptionAndKeepsTheRequiredDepth() {
            String fix = MarketDataMessages.unsubscribe("FXL-MD-1", "AOT").toString();

            assertTrue(fix.contains("\u0001262=FXL-MD-1\u0001"), fix);
            assertTrue(fix.contains("\u0001263=2\u0001"), fix);
            assertTrue(fix.contains("\u0001264=0\u0001"), "MarketDepth is required even here: " + fix);
        }

        @Test
        void securityListRequest_asksForAllInstrumentsAndForUpdates() {
            String fix = MarketDataMessages.securityListRequest("FXL-SL-1", true).toString();

            assertTrue(fix.contains("\u000135=x\u0001"), fix);
            assertTrue(fix.contains("\u0001320=FXL-SL-1\u0001"), fix);
            assertTrue(fix.contains("\u0001559=4\u0001"), fix);
            assertTrue(fix.contains("\u0001263=1\u0001"), "the list again whenever reference data changes: " + fix);
        }

        @Test
        void securityListRequest_withoutUpdates_isASnapshot() {
            String fix = MarketDataMessages.securityListRequest("FXL-SL-1", false).toString();

            assertFalse(fix.contains("\u0001263="), "absent means snapshot: " + fix);
        }
    }

    @Nested
    class Inbound {

        @Test
        void snapshot_keepsEveryEntryIncludingTradeIdAndAggressorSide() {
            Message w = SmeFixtures.parse(SmeFixtures.W_AFTER_RESTART);

            List<MdEntry> entries = MarketDataMessages.entries(w);

            assertEquals(3, entries.size(), "the stock dictionary would end the group at TradeID");
            MdEntry trade = entries.get(1);
            assertEquals(MdEntry.TRADE, trade.type());
            assertEquals("60.50", trade.priceText());
            assertEquals(400L, trade.size());
            assertEquals("3", trade.tradeId());
            assertEquals('1', trade.aggressor());
            assertEquals(10L, trade.rptSeq());
            assertEquals(MdEntry.VOLUME, entries.get(2).type());
            assertEquals(400L, entries.get(2).size());
            // LastUpdateTime comes after the group and must survive too.
            assertEquals("20261219-05:48:08.307",
                    MarketDataMessages.str(w, MarketDataMessages.LAST_UPDATE_TIME));
        }

        @Test
        void incremental_keepsEveryEntryAfterAnAggressorSide() {
            List<MdEntry> entries = MarketDataMessages.entries(SmeFixtures.parse(SmeFixtures.X_TRADE_FILTERED));

            assertEquals(3, entries.size());
            assertEquals('0', entries.get(0).action());
            assertEquals(MdEntry.TRADE, entries.get(0).type());
            assertEquals('1', entries.get(0).aggressor());
            assertEquals("AOT", entries.get(0).symbol());
            assertEquals(MdEntry.VOLUME, entries.get(1).type());
            assertEquals(8L, entries.get(1).rptSeq());
            MdEntry offer = entries.get(2);
            assertEquals('1', offer.action());
            assertEquals(MdEntry.OFFER, offer.type());
            assertEquals(600L, offer.size());
            assertEquals(1, offer.orders());
            assertEquals(9L, offer.rptSeq());
        }

        @Test
        void securityList_readsReferenceDataAndTheTickTable() {
            Message y = SmeFixtures.parse(SmeFixtures.Y_ADVANC);

            List<Instrument> list = MarketDataMessages.instruments(y);

            assertEquals(1, list.size());
            Instrument i = list.get(0);
            assertEquals("ADVANC", i.symbol());
            assertEquals("1005", i.securityId());
            assertEquals("1", i.securityStatus());
            assertEquals("Active", i.securityStatusLabel());
            assertEquals("THB", i.currency());
            assertEquals(100L, i.roundLot());
            assertEquals(100L, i.minTradeVol());
            assertEquals(10_000_000L, i.maxTradeVol());
            assertEquals("147.00", i.lowLimitPrice());
            assertEquals("273.00", i.highLimitPrice());
            assertEquals("210.00", i.referencePrice());
            assertEquals(8, i.tickRules().size());
            assertEquals(new Instrument.TickRule("0.00", "2.00", "0.01"), i.tickRules().get(0));
            assertEquals(new Instrument.TickRule("400.00", null, "2.00"), i.tickRules().get(7),
                    "the top tier has no end");
            // Body fields after the group: the response's identity and completeness.
            assertEquals("ONE1", MarketDataMessages.str(y, MarketDataMessages.SECURITY_REQ_ID));
            assertEquals("Y", MarketDataMessages.str(y, MarketDataMessages.LAST_FRAGMENT));
        }

        @Test
        void auctionEntries_carryIndicativePriceAndImbalanceSide() {
            List<MdEntry> entries = MarketDataMessages.entries(SmeFixtures.parse(SmeFixtures.X_AUCTION_CROSS));

            assertEquals(3, entries.size());
            MdEntry indicative = entries.get(1);
            assertEquals(MdEntry.AUCTION_PRICE, indicative.type());
            assertEquals("35.00", indicative.priceText());
            assertEquals(600L, indicative.size());
            MdEntry imbalance = entries.get(2);
            assertEquals(MdEntry.IMBALANCE, imbalance.type());
            assertEquals(400L, imbalance.size());
            assertEquals('P', imbalance.tradeCondition(), "more buyers");
            assertEquals(4L, imbalance.rptSeq());
        }

        @Test
        void snapshot_carriesTradeDateAndTradingStatusInItsBody() {
            Message w = SmeFixtures.parse(SmeFixtures.W_PTT);

            assertEquals("20261223", MarketDataMessages.str(w, MarketDataMessages.TRADE_DATE));
            assertEquals("17", MarketDataMessages.str(w, MarketDataMessages.MD_SECURITY_TRADING_STATUS));
            assertEquals(1, MarketDataMessages.entries(w).size());
        }

        @Test
        void securityStatus_splitsThePhaseIdFromItsTitle() {
            Message f = SmeFixtures.parse(SmeFixtures.F_PRE_CLOSE);
            Instant t = Instant.parse("2026-12-23T03:21:40.901Z");

            var status = MarketDataMessages.tradingStatus(f, t);

            assertEquals("PRE_CLOSE", status.phaseId());
            assertEquals("Pre-Close", status.phaseTitle());
            assertEquals("21", status.statusCode());
            assertEquals("Pre-open (call auction)", status.statusLabel());
            assertEquals("4", status.sessionSubId());
            assertEquals("Closing auction", status.sessionLabel());
            assertEquals("20261223", status.tradeDate());
            assertEquals(t, status.time());
            assertEquals("PTT1", MarketDataMessages.str(f, MarketDataMessages.SECURITY_STATUS_REQ_ID));
        }

        @Test
        void securityStatusError_keepsTheReasonAsTitle() {
            Message f = SmeFixtures.parse("8=FIXT.1.1|9=0|35=f|34=3|49=SME|52=20261223-03:21:27.132|56=MD_CLIENT1|1128=9"
                    + "|58=Unknown symbol NOPE|324=ST9|326=20|10=000|");

            var status = MarketDataMessages.tradingStatus(f, Instant.EPOCH);

            assertNull(status.phaseId());
            assertEquals("Unknown symbol NOPE", status.phaseTitle());
            assertEquals("20", status.statusCode());
        }

        @Test
        void refusedSecurityList_hasNoInstruments() {
            Message y = SmeFixtures.parse(SmeFixtures.Y_REFUSED);

            assertTrue(MarketDataMessages.instruments(y).isEmpty());
            assertEquals("2", MarketDataMessages.str(y, MarketDataMessages.SECURITY_REQUEST_RESULT));
        }

        @Test
        void timestamp_readsFixUtcTimestampsWithAndWithoutMillis() {
            assertEquals(Instant.parse("2026-12-19T05:48:08.307Z"),
                    MarketDataMessages.timestamp("20261219-05:48:08.307"));
            assertEquals(Instant.parse("2026-12-19T05:48:08Z"),
                    MarketDataMessages.timestamp("20261219-05:48:08"));
            assertNull(MarketDataMessages.timestamp("yesterday"));
        }
    }
}

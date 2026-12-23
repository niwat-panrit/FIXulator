package com.npsoftdev.fixsimulator.plugins.marketdata.internal;

import com.npsoftdev.fixsimulator.plugins.connection.internal.MarketDataDictionary;
import quickfix.DataDictionary;
import quickfix.Message;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Messages from the SME Market Data Interface Specification (Draft 2, "Message
 * examples"), and a parser that reads them the way a market data session does:
 * with the patched FIX 5.0 SP2 dictionary and lenient group ordering.
 */
final class SmeFixtures {

    private SmeFixtures() {}

    /** 3. Snapshot: empty book, AOT not traded, only the reference price; RptSeq 0. */
    static final String W_EMPTY =
            "8=FIXT.1.1|9=138|35=W|34=2|49=SME|52=20261219-05:47:58.900|56=MD_CLIENT1|1128=9|55=AOT|262=AOT1|268=1|269=5|270=60.50|286=4|83=0|779=20261219-05:47:58.900|10=011|";

    /** 4. A sell of 1,000 @ 60.50 rests: a new offer level (RptSeq 1). */
    static final String X_OFFER =
            "8=FIXT.1.1|9=127|35=X|34=3|49=SME|52=20261219-05:47:59.713|56=MD_CLIENT1|1128=9|262=AOT1|268=1|279=0|269=1|55=AOT|270=60.50|271=1000|346=1|83=1|10=141|";

    /** 5. A buy of 200 @ 60.25 rests: a new bid level (RptSeq 2). */
    static final String X_BID =
            "8=FIXT.1.1|9=126|35=X|34=4|49=SME|52=20261219-05:47:59.713|56=MD_CLIENT1|1128=9|262=AOT1|268=1|279=0|269=0|55=AOT|270=60.25|271=200|346=1|83=2|10=096|";

    /**
     * 6. A market buy of 400 trades against the offer: trade (RptSeq 3), volume
     * (RptSeq 8), offer reduced to 600 (RptSeq 9). This subscription filtered out
     * the open/high/low/VWAP entries 4–7, so RptSeq jumps by design.
     */
    static final String X_TRADE_FILTERED =
            "8=FIXT.1.1|9=214|35=X|34=5|49=SME|52=20261219-05:47:59.713|56=MD_CLIENT1|1128=9|262=AOT1|268=3|279=0|269=2|55=AOT|270=60.50|271=400|1003=3|2446=1|83=3|279=0|269=B|55=AOT|271=400|83=8|279=1|269=1|55=AOT|270=60.50|271=600|346=1|83=9|10=175|";

    /** 7. The bid is cancelled: its level is deleted (RptSeq 10). */
    static final String X_DELETE_BID =
            "8=FIXT.1.1|9=113|35=X|34=6|49=SME|52=20261219-05:47:59.718|56=MD_CLIENT1|1128=9|262=AOT1|268=1|279=2|269=0|55=AOT|270=60.25|83=10|10=030|";

    /** 8. Reject: unknown symbol. */
    static final String Y_UNKNOWN =
            "8=FIXT.1.1|9=101|35=Y|34=7|49=SME|52=20261219-05:47:59.719|56=MD_CLIENT1|1128=9|58=Unknown symbol NOPE|262=BAD1|281=0|10=021|";

    /** 9. Snapshot after a restart: offer 600 @ 60.50, last trade 400 @ 60.50, volume 400, RptSeq 10. */
    static final String W_AFTER_RESTART =
            "8=FIXT.1.1|9=211|35=W|34=2|49=SME|52=20261219-05:48:08.307|56=MD_CLIENT1|1128=9|55=AOT|262=AOT2|268=3|269=1|270=60.50|271=600|346=1|83=10|269=2|270=60.50|271=400|1003=3|83=10|2446=1|269=B|271=400|83=10|779=20261219-05:48:08.307|10=247|";

    /** 10. SecurityList for ADVANC: one fragment, eight tick tiers, fields after the group. */
    static final String Y_ADVANC =
            "8=FIXT.1.1|9=527|35=y|34=3|49=SME|52=20261219-15:16:29.641|56=MD_CLIENT2|1128=9|146=1|55=ADVANC|48=1005|22=M|167=CS|965=1|15=THB|561=100|562=100|1140=10000000|1148=147.00|1149=273.00|1150=210.00|1205=8|1206=0.00|1207=2.00|1208=0.01|1209=0|1206=2.00|1207=5.00|1208=0.02|1209=0|1206=5.00|1207=10.00|1208=0.05|1209=0|1206=10.00|1207=25.00|1208=0.10|1209=0|1206=25.00|1207=100.00|1208=0.25|1209=0|1206=100.00|1207=200.00|1208=0.50|1209=0|1206=200.00|1207=400.00|1208=1.00|1209=0|1206=400.00|1208=2.00|1209=0|1306=0|320=ONE1|322=2|393=1|560=0|893=Y|10=253|";

    // ── Draft 3/4: trading phases, call auctions, status with market data ────
    // The specification writes SOH as '|', which Text (58) of a SecurityStatus
    // also contains ("OPEN1|Open1"). Here a literal bar is written '¦'.

    /** 14. Opening auction: a sell crosses a bid without trading; indicative price and buy imbalance (RptSeq 2–4). */
    static final String X_AUCTION_CROSS =
            "8=FIXT.1.1|9=214|35=X|34=12|49=SME|52=20261220-15:24:03.588|56=MD_CLIENT1|1128=9|262=PTT1|268=3|279=0|269=1|55=PTT|270=34.50|271=600|346=1|83=2|279=0|269=Q|55=PTT|270=35.00|271=600|1070=0|83=3|279=0|269=A|55=PTT|271=400|277=P|83=4|10=034|";

    /** 14. A second buy changes the imbalance to 600 (RptSeq 5 and 6). */
    static final String X_AUCTION_CHANGE =
            "8=FIXT.1.1|9=166|35=X|34=13|49=SME|52=20261220-15:24:03.589|56=MD_CLIENT1|1128=9|262=PTT1|268=2|279=1|269=Q|55=PTT|270=35.00|271=600|1070=0|83=5|279=1|269=A|55=PTT|271=600|277=P|83=6|10=075|";

    /** 15. Snapshot of PTT with TradeDate and MDSecurityTradingStatus 17. */
    static final String W_PTT =
            "8=FIXT.1.1|9=158|35=W|34=2|49=SME|52=20261223-03:21:27.132|56=MD_CLIENT1|1128=9|55=PTT|75=20261223|262=PTT1|268=1|269=5|270=34.25|286=4|83=0|779=20261223-03:21:27.132|1682=17|10=191|";

    /** 15. The status that follows the snapshot: continuous trading, Open1. */
    static final String F_OPEN1 =
            "8=FIXT.1.1|9=125|35=f|34=3|49=SME|52=20261223-03:21:27.132|56=MD_CLIENT1|1128=9|55=PTT|58=OPEN1¦Open1|75=20261223|324=PTT1|325=N|326=17|625=3|10=039|";

    /** 15. A later change: the closing auction. */
    static final String F_PRE_CLOSE =
            "8=FIXT.1.1|9=133|35=f|34=4|49=SME|52=20261223-03:21:40.901|56=MD_CLIENT1|1128=9|55=PTT|58=PRE_CLOSE¦Pre-Close|75=20261223|324=PTT1|325=Y|326=21|625=4|10=013|";

    /** 15. The end of the day. */
    static final String F_CLOSED =
            "8=FIXT.1.1|9=127|35=f|34=6|49=SME|52=20261223-03:21:55.906|56=MD_CLIENT1|1128=9|55=PTT|58=CLOSED¦Closed|75=20261223|324=PTT1|325=Y|326=18|625=5|10=050|";

    /** 15. The fresh snapshot for the next business day. */
    static final String W_PTT_NEXT_DAY =
            "8=FIXT.1.1|9=158|35=W|34=7|49=SME|52=20261223-03:21:55.906|56=MD_CLIENT1|1128=9|55=PTT|75=20261224|262=PTT1|268=1|269=5|270=34.25|286=4|83=0|779=20261223-03:21:55.906|1682=18|10=218|";

    /** 15. …and the new day's status. */
    static final String F_CLOSED_NEXT_DAY =
            "8=FIXT.1.1|9=127|35=f|34=8|49=SME|52=20261223-03:21:55.906|56=MD_CLIENT1|1128=9|55=PTT|58=CLOSED¦Closed|75=20261224|324=PTT1|325=Y|326=18|625=5|10=053|";

    /** 11. SecurityList refused: unknown symbol. */
    static final String Y_REFUSED =
            "8=FIXT.1.1|9=91|35=y|34=4|49=SME|52=20261219-15:16:29.641|56=MD_CLIENT2|1128=9|320=BAD1|322=3|560=2|1607=1|10=158|";

    private static DataDictionary transport;
    private static DataDictionary application;

    /** Parses a {@code |}-delimited message as a market data session would. */
    static synchronized Message parse(String pipeDelimited) {
        try {
            if (application == null) {
                Path dir = Files.createTempDirectory("md-dictionary");
                transport = new DataDictionary(MarketDataDictionary.TRANSPORT_DICTIONARY);
                application = new DataDictionary(MarketDataDictionary.ensure(dir).toString());
                // What ValidateUnorderedGroupFields=N does for a session.
                transport.setCheckUnorderedGroupFields(false);
                application.setCheckUnorderedGroupFields(false);
            }
            Message m = new Message();
            m.fromString(pipeDelimited.replace('|', '\u0001').replace('¦', '|'), transport, application, false);
            return m;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Replaces the MDReqID (262) of a spec message, for a subscription the service named itself. */
    static String withReqId(String pipeDelimited, String mdReqId) {
        return pipeDelimited.replaceFirst("\\|262=[^|]*\\|", "|262=" + mdReqId + "|");
    }

    /** Replaces the SecurityStatusReqID (324) of a spec message. */
    static String withStatusReqId(String pipeDelimited, String reqId) {
        return pipeDelimited.replaceFirst("\\|324=[^|]*\\|", "|324=" + reqId + "|");
    }

    /** Replaces the SecurityReqID (320) of a spec message. */
    static String withSecurityReqId(String pipeDelimited, String reqId) {
        return pipeDelimited.replaceFirst("\\|320=[^|]*\\|", "|320=" + reqId + "|");
    }
}

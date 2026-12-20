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
            m.fromString(pipeDelimited.replace('|', '\u0001'), transport, application, false);
            return m;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Replaces the MDReqID (262) of a spec message, for a subscription the service named itself. */
    static String withReqId(String pipeDelimited, String mdReqId) {
        return pipeDelimited.replaceFirst("\\|262=[^|]*\\|", "|262=" + mdReqId + "|");
    }

    /** Replaces the SecurityReqID (320) of a spec message. */
    static String withSecurityReqId(String pipeDelimited, String reqId) {
        return pipeDelimited.replaceFirst("\\|320=[^|]*\\|", "|320=" + reqId + "|");
    }
}

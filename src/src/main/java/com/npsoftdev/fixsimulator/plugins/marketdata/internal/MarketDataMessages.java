package com.npsoftdev.fixsimulator.plugins.marketdata.internal;

import com.npsoftdev.fixsimulator.plugins.marketdata.api.Instrument;
import com.npsoftdev.fixsimulator.plugins.marketdata.api.TradingStatus;
import quickfix.FieldMap;
import quickfix.FieldNotFound;
import quickfix.Group;
import quickfix.Message;
import quickfix.field.MsgType;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.ArrayList;
import java.util.List;

/**
 * Builds the messages a market data subscriber sends, and reads the ones SME
 * sends back, per the SME Market Data Interface Specification (FIX 5.0 SP2).
 *
 * <p>Plain {@link Message} objects with tags set by number are used rather than
 * the generated FIX 5.0 SP2 classes, which this project does not depend on.
 * Reading relies on the session's data dictionary to have split the repeating
 * groups (see {@code MarketDataDictionary}).</p>
 */
final class MarketDataMessages {

    // ── Tags ─────────────────────────────────────────────────────────────────
    static final int SYMBOL = 55;
    static final int TEXT = 58;
    static final int SENDING_TIME = 52;
    static final int RPT_SEQ = 83;
    static final int NO_RELATED_SYM = 146;
    static final int MD_REQ_ID = 262;
    static final int SUBSCRIPTION_REQUEST_TYPE = 263;
    static final int MARKET_DEPTH = 264;
    static final int MD_UPDATE_TYPE = 265;
    static final int NO_MD_ENTRIES = 268;
    static final int MD_ENTRY_TYPE = 269;
    static final int MD_ENTRY_PX = 270;
    static final int MD_ENTRY_SIZE = 271;
    static final int MD_UPDATE_ACTION = 279;
    static final int MD_REQ_REJ_REASON = 281;
    static final int SECURITY_REQ_ID = 320;
    static final int SECURITY_RESPONSE_ID = 322;
    static final int NUMBER_OF_ORDERS = 346;
    static final int REF_MSG_TYPE = 372;
    static final int TOT_NO_RELATED_SYM = 393;
    static final int SECURITY_LIST_REQUEST_TYPE = 559;
    static final int SECURITY_REQUEST_RESULT = 560;
    static final int ROUND_LOT = 561;
    static final int MIN_TRADE_VOL = 562;
    static final int LAST_UPDATE_TIME = 779;
    static final int LAST_FRAGMENT = 893;
    static final int SECURITY_STATUS = 965;
    static final int TRADE_ID = 1003;
    static final int MAX_TRADE_VOL = 1140;
    static final int LOW_LIMIT_PRICE = 1148;
    static final int HIGH_LIMIT_PRICE = 1149;
    static final int TRADING_REFERENCE_PRICE = 1150;
    static final int NO_TICK_RULES = 1205;
    static final int START_TICK_PRICE_RANGE = 1206;
    static final int END_TICK_PRICE_RANGE = 1207;
    static final int TICK_INCREMENT = 1208;
    static final int SECURITY_REJECT_REASON = 1607;
    static final int AGGRESSOR_SIDE = 2446;
    static final int SECURITY_ID = 48;
    static final int CURRENCY = 15;
    static final int TRADE_DATE = 75;
    static final int TRADE_CONDITION = 277;
    static final int SECURITY_STATUS_REQ_ID = 324;
    static final int UNSOLICITED_INDICATOR = 325;
    static final int SECURITY_TRADING_STATUS = 326;
    static final int TRADING_SESSION_SUB_ID = 625;
    static final int MD_SECURITY_TRADING_STATUS = 1682;

    static final String SECURITY_LIST_REQUEST = "x";
    static final String SECURITY_LIST = "y";
    static final String SECURITY_STATUS_MSG = "f";

    private MarketDataMessages() {}

    // ── Outbound ─────────────────────────────────────────────────────────────

    /**
     * {@code SecurityListRequest (x)} for every instrument the venue lists. With
     * {@code updates}, the venue sends the whole list again whenever reference
     * data changes — at each new business day, with the new reference prices and
     * bands. Without, one snapshot.
     */
    static Message securityListRequest(String securityReqId, boolean updates) {
        Message m = withType(SECURITY_LIST_REQUEST);
        m.setString(SECURITY_REQ_ID, securityReqId);
        m.setInt(SECURITY_LIST_REQUEST_TYPE, 4);
        if (updates) m.setChar(SUBSCRIPTION_REQUEST_TYPE, '1');
        return m;
    }

    /**
     * {@code MarketDataRequest (V)}: snapshot then updates, full book, every entry
     * type. Asking for everything is what makes {@code RptSeq} a gap check — a
     * filtered or top-N subscriber sees gaps by design.
     */
    static Message subscribe(String mdReqId, String symbol) {
        Message m = request(mdReqId, '1', symbol);
        m.setInt(MD_UPDATE_TYPE, 1);
        return m;
    }

    /** {@code MarketDataRequest (V)} ending every subscription with {@code mdReqId}. */
    static Message unsubscribe(String mdReqId, String symbol) {
        return request(mdReqId, '2', symbol);
    }

    private static Message request(String mdReqId, char type, String symbol) {
        Message m = withType(MsgType.MARKET_DATA_REQUEST);
        m.setString(MD_REQ_ID, mdReqId);
        m.setChar(SUBSCRIPTION_REQUEST_TYPE, type);
        // Required even when unsubscribing, where SME ignores it.
        m.setInt(MARKET_DEPTH, 0);
        Group sym = new Group(NO_RELATED_SYM, SYMBOL);
        sym.setString(SYMBOL, symbol);
        m.addGroup(sym);
        return m;
    }

    private static Message withType(String msgType) {
        Message m = new Message();
        m.getHeader().setString(MsgType.FIELD, msgType);
        return m;
    }

    // ── Inbound ──────────────────────────────────────────────────────────────

    static String msgType(Message m) {
        return str(m.getHeader(), MsgType.FIELD);
    }

    /** The entries of a {@code W} or {@code X}, in message order. */
    static List<MdEntry> entries(Message m) {
        List<MdEntry> out = new ArrayList<>();
        if (!m.hasGroup(NO_MD_ENTRIES)) return out;
        for (Group g : m.getGroups(NO_MD_ENTRIES)) {
            String type = str(g, MD_ENTRY_TYPE);
            if (type == null || type.isEmpty()) continue;
            String action = str(g, MD_UPDATE_ACTION);
            String px = str(g, MD_ENTRY_PX);
            String aggressor = str(g, AGGRESSOR_SIDE);
            String condition = str(g, TRADE_CONDITION);
            out.add(new MdEntry(
                    action == null || action.isEmpty() ? null : action.charAt(0),
                    type.charAt(0),
                    str(g, SYMBOL),
                    decimal(px),
                    px,
                    lng(g, MD_ENTRY_SIZE),
                    integer(g, NUMBER_OF_ORDERS),
                    str(g, TRADE_ID),
                    aggressor == null || aggressor.isEmpty() ? null : aggressor.charAt(0),
                    lng(g, RPT_SEQ),
                    condition == null || condition.isEmpty() ? null : condition.charAt(0)));
        }
        return out;
    }

    /**
     * The trading status in a {@code SecurityStatus (f)}. Text (58) carries the
     * phase ID and title joined by '|'; an error reply has no symbol and its
     * Text is the reason, so it is kept as the title.
     */
    static TradingStatus tradingStatus(Message m, Instant time) {
        String text = str(m, TEXT);
        String id = null;
        String title = text;
        if (text != null) {
            int bar = text.indexOf('|');
            if (bar >= 0) {
                id = text.substring(0, bar).trim();
                title = text.substring(bar + 1).trim();
            }
        }
        return new TradingStatus(id, title, str(m, TRADING_SESSION_SUB_ID),
                str(m, SECURITY_TRADING_STATUS), str(m, TRADE_DATE), time);
    }

    /** The instruments in one {@code SecurityList (y)} fragment. */
    static List<Instrument> instruments(Message m) {
        List<Instrument> out = new ArrayList<>();
        if (!m.hasGroup(NO_RELATED_SYM)) return out;
        for (Group g : m.getGroups(NO_RELATED_SYM)) {
            String symbol = str(g, SYMBOL);
            if (symbol == null || symbol.isBlank()) continue;
            List<Instrument.TickRule> ticks = new ArrayList<>();
            if (g.hasGroup(NO_TICK_RULES)) {
                for (Group t : g.getGroups(NO_TICK_RULES)) {
                    ticks.add(new Instrument.TickRule(str(t, START_TICK_PRICE_RANGE),
                            str(t, END_TICK_PRICE_RANGE), str(t, TICK_INCREMENT)));
                }
            }
            out.add(new Instrument(symbol, str(g, SECURITY_ID), str(g, SECURITY_STATUS),
                    str(g, CURRENCY), lng(g, ROUND_LOT), lng(g, MIN_TRADE_VOL), lng(g, MAX_TRADE_VOL),
                    str(g, LOW_LIMIT_PRICE), str(g, HIGH_LIMIT_PRICE), str(g, TRADING_REFERENCE_PRICE),
                    ticks));
        }
        return out;
    }

    // ── Field helpers ────────────────────────────────────────────────────────

    /** A field's value, or null when absent. Never throws. */
    static String str(FieldMap map, int tag) {
        try {
            return map.isSetField(tag) ? map.getString(tag) : null;
        } catch (FieldNotFound e) {
            return null;
        }
    }

    static Long lng(FieldMap map, int tag) {
        String v = str(map, tag);
        if (v == null || v.isBlank()) return null;
        try { return Long.parseLong(v.trim()); }
        catch (NumberFormatException e) {
            BigDecimal d = decimal(v);
            return d != null ? d.longValue() : null;
        }
    }

    static Integer integer(FieldMap map, int tag) {
        Long v = lng(map, tag);
        return v != null ? v.intValue() : null;
    }

    static BigDecimal decimal(String v) {
        if (v == null || v.isBlank()) return null;
        try { return new BigDecimal(v.trim()); }
        catch (NumberFormatException e) { return null; }
    }

    private static final DateTimeFormatter UTC_TIMESTAMP = new DateTimeFormatterBuilder()
            .appendPattern("yyyyMMdd-HH:mm:ss")
            .optionalStart().appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true).optionalEnd()
            .toFormatter();

    /** A FIX UTCTimestamp such as {@code 20261219-05:48:08.307}, or null if absent or malformed. */
    static Instant timestamp(String v) {
        if (v == null || v.isBlank()) return null;
        try {
            return LocalDateTime.parse(v.trim(), UTC_TIMESTAMP).toInstant(ZoneOffset.UTC);
        } catch (RuntimeException e) {
            return null;
        }
    }
}

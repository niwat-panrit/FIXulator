package com.npsoftdev.fixsimulator.plugins.marketdata.internal;

import java.math.BigDecimal;

/**
 * One {@code NoMDEntries (268)} entry of a {@code W} or {@code X}, reduced to the
 * fields SME sends. Absent fields are null.
 *
 * @param action    MDUpdateAction (279): '0' new, '1' change, '2' delete; null in a W
 * @param type      MDEntryType (269)
 * @param symbol    Symbol (55); null in a W, where it is in the message body
 * @param price     MDEntryPx (270)
 * @param priceText MDEntryPx exactly as sent, for display
 * @param size      MDEntrySize (271)
 * @param orders    NumberOfOrders (346)
 * @param tradeId   TradeID (1003)
 * @param aggressor AggressorSide (2446): '1' buy, '2' sell
 * @param rptSeq    RptSeq (83)
 * @param tradeCondition TradeCondition (277) on an imbalance entry: 'P' more buyers, 'Q' more sellers
 */
record MdEntry(Character action, char type, String symbol, BigDecimal price, String priceText,
               Long size, Integer orders, String tradeId, Character aggressor, Long rptSeq,
               Character tradeCondition) {

    /** An entry with no TradeCondition: every type but the auction imbalance. */
    MdEntry(Character action, char type, String symbol, BigDecimal price, String priceText,
            Long size, Integer orders, String tradeId, Character aggressor, Long rptSeq) {
        this(action, type, symbol, price, priceText, size, orders, tradeId, aggressor, rptSeq, null);
    }

    static final char BID = '0';
    static final char OFFER = '1';
    static final char TRADE = '2';
    static final char OPEN = '4';
    static final char REFERENCE = '5';
    static final char HIGH = '7';
    static final char LOW = '8';
    static final char VWAP = '9';
    static final char VOLUME = 'B';
    /** During a call auction: the price the book would uncross at now, and the volume that would trade. */
    static final char AUCTION_PRICE = 'Q';
    /** During a call auction: surplus volume on the heavier side at the indicative price. */
    static final char IMBALANCE = 'A';

    static final char NEW = '0';
    static final char CHANGE = '1';
    static final char DELETE = '2';
}

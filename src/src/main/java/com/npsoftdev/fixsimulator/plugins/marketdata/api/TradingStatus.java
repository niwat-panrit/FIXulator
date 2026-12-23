package com.npsoftdev.fixsimulator.plugins.marketdata.api;

import java.io.Serializable;
import java.time.Instant;

/**
 * An instrument's trading phase, from {@code SecurityStatus (f)}: SME sends one
 * after each snapshot of a market data subscription and another whenever the
 * phase changes.
 *
 * <p>Any part the venue left out is null. A snapshot's
 * {@code MDSecurityTradingStatus (1682)} gives only the status code; the phase ID
 * and title arrive with the {@code f} that follows it.</p>
 *
 * @param phaseId       stable phase ID, the part of Text (58) before '|', e.g. {@code PRE_OPEN1}
 * @param phaseTitle    display title, the part after '|', e.g. {@code Pre-Open1}
 * @param sessionSubId  TradingSessionSubID (625): 1 pre-trading, 2 opening auction, 3 continuous,
 *                      4 closing auction, 5 post-trading, 6 intraday auction, 7 quiescent
 * @param statusCode    SecurityTradingStatus (326) or MDSecurityTradingStatus (1682):
 *                      17 ready to trade, 21 pre-open, 18 not available, 2 halt, 20 unknown
 * @param tradeDate     TradeDate (75), YYYYMMDD
 * @param time          when the venue sent it
 */
public record TradingStatus(String phaseId, String phaseTitle, String sessionSubId, String statusCode,
                            String tradeDate, Instant time) implements Serializable {

    public static final String READY_TO_TRADE = "17";
    public static final String PRE_OPEN = "21";
    public static final String NOT_AVAILABLE = "18";
    public static final String HALT = "2";
    public static final String UNKNOWN = "20";

    /** What {@link #statusCode} means, in words; null when there is no code. */
    public String statusLabel() {
        return statusLabel(statusCode);
    }

    public static String statusLabel(String code) {
        if (code == null) return null;
        return switch (code) {
            case READY_TO_TRADE -> "Ready to trade";
            case PRE_OPEN       -> "Pre-open (call auction)";
            case NOT_AVAILABLE  -> "Not available for trading";
            case HALT           -> "Halted";
            case UNKNOWN        -> "Unknown";
            default             -> "Status " + code;
        };
    }

    /** What {@link #sessionSubId} means, in words; null when there is none. */
    public String sessionLabel() {
        if (sessionSubId == null) return null;
        return switch (sessionSubId) {
            case "1" -> "Pre-trading";
            case "2" -> "Opening auction";
            case "3" -> "Continuous trading";
            case "4" -> "Closing auction";
            case "5" -> "Post-trading";
            case "6" -> "Intraday auction";
            case "7" -> "Quiescent";
            default  -> "Session " + sessionSubId;
        };
    }

    /** The phase's display name: its title, else its ID, else the status in words. */
    public String displayName() {
        if (phaseTitle != null && !phaseTitle.isBlank()) return phaseTitle;
        if (phaseId != null && !phaseId.isBlank()) return phaseId;
        return statusLabel();
    }
}

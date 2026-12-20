package com.npsoftdev.fixsimulator.plugins.marketdata.api;

import java.io.Serializable;
import java.util.List;

/**
 * Reference data for one instrument, from a {@code SecurityList (y)} entry.
 * Prices are kept as the decimal strings the venue sent, so they display with
 * the instrument's own number of decimals. Any field the venue left out is null.
 */
public record Instrument(
        String symbol,                 // Symbol (55)
        String securityId,             // SecurityID (48)
        String securityStatus,         // SecurityStatus (965): "1" active, "9" suspended
        String currency,               // Currency (15)
        Long   roundLot,               // RoundLot (561)
        Long   minTradeVol,            // MinTradeVol (562)
        Long   maxTradeVol,            // MaxTradeVol (1140)
        String lowLimitPrice,          // LowLimitPrice (1148)
        String highLimitPrice,         // HighLimitPrice (1149)
        String referencePrice,         // TradingReferencePrice (1150)
        List<TickRule> tickRules       // NoTickRules (1205), lowest price first
) implements Serializable {

    /** One tier of the tick table. {@code end} is null on the top tier. */
    public record TickRule(String start, String end, String increment) implements Serializable {}

    public Instrument {
        tickRules = tickRules == null ? List.of() : List.copyOf(tickRules);
    }

    /** "Active", "Suspended", or the raw code for any other value; null when not sent. */
    public String securityStatusLabel() {
        if (securityStatus == null) return null;
        return switch (securityStatus) {
            case "1" -> "Active";
            case "9" -> "Suspended";
            default  -> "Status " + securityStatus;
        };
    }
}

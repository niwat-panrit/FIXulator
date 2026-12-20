package com.npsoftdev.fixsimulator.plugins.connection.api;

/**
 * What a FIX session is for, which decides the handler its messages go to.
 *
 * <p>Stored per session in {@code fix-gateway.cfg} under {@link #SETTING_KEY}.
 * A session with no value predates market data and is an order entry session:
 * {@link #fromSetting} reads a missing or unknown value that way, and the gateway
 * writes the value back on startup so the file says so explicitly.</p>
 */
public enum SessionPurpose {

    /** Orders, trades, templates and the topbar session switcher. */
    ORDER_ENTRY("Order entry"),

    /** Reference data and level-2 market data, shown on the Market info page. */
    MARKET_DATA("Market data");

    /** Key in a {@code [SESSION]} section of {@code fix-gateway.cfg}. QuickFIX/J ignores it. */
    public static final String SETTING_KEY = "SessionPurpose";

    private final String label;

    SessionPurpose(String label) {
        this.label = label;
    }

    /** Human-readable name shown in the UI, e.g. "Market data". */
    public String label() {
        return label;
    }

    /**
     * Reads a stored value. Accepts the enum name or the label, in any case;
     * anything else, including {@code null}, is {@link #ORDER_ENTRY}.
     */
    public static SessionPurpose fromSetting(String value) {
        if (value == null || value.isBlank()) return ORDER_ENTRY;
        String v = value.trim();
        for (SessionPurpose p : values()) {
            if (p.name().equalsIgnoreCase(v) || p.label.equalsIgnoreCase(v)) return p;
        }
        return ORDER_ENTRY;
    }
}

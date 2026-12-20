package com.npsoftdev.fixsimulator.plugins.connection.api;

import quickfix.Message;
import quickfix.SessionID;

/**
 * Observer for FIX application-level messages flowing through
 * {@link com.npsoftdev.fixsimulator.plugins.connection.DefaultFixGatewayPlugin}.
 *
 * <p>Listeners are registered via
 * {@link com.npsoftdev.fixsimulator.plugins.connection.DefaultFixGatewayPlugin#addMessageListener}.
 * The gateway calls these methods from within the QuickFIX/J
 * {@code toApp} / {@code fromApp} callbacks, so implementations must be
 * thread-safe.</p>
 *
 * <p>Every method has a default implementation — override only what you need.</p>
 */
public interface FixMessageListener {

    /** Called after every outbound application-level message ({@code toApp}). */
    default void onOutbound(SessionID sessionID, Message message) {}

    /** Called after every inbound application-level message ({@code fromApp}). */
    default void onInbound(SessionID sessionID, Message message) {}

    /** Called when a session this listener {@link #accepts accepts} logs on. */
    default void onLogon(SessionID sessionID) {}

    /** Called when a session this listener {@link #accepts accepts} logs out or drops. */
    default void onLogout(SessionID sessionID) {}

    /**
     * Whether this listener handles sessions of {@code purpose}. The gateway calls
     * no other method of a listener for a session it does not accept.
     *
     * <p>Defaults to order entry only: every listener written before market data
     * existed is an order entry handler, and must not see — or, like the order
     * cache, write a file for — every incremental refresh of a market data feed.</p>
     */
    default boolean accepts(SessionPurpose purpose) {
        return purpose == SessionPurpose.ORDER_ENTRY;
    }
}

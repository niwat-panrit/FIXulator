package com.npsoftdev.fixsimulator.plugins.connection.api;

import java.io.Serializable;
import java.util.List;

/**
 * Manages FIX protocol session lifecycle and sequence numbers.
 */
public interface ConnectionService {

    /**
     * A snapshot of one FIX session's configuration and live state,
     * used to populate the Connection Management page.
     */
    record SessionDetails(
            String sessionId,
            String name,
            String fixVersion,        // e.g. "FIX.4.4"
            String senderCompID,
            String targetCompID,
            String connectionType,    // "Initiator" | "Acceptor"
            String hostPort,          // e.g. "localhost:9876"
            int    heartbeatSecs,
            String status,
            int    txSeq,
            int    rxSeq,
            SessionPurpose purpose
    ) implements Serializable {

        /** An order entry session: what every session was before market data existed. */
        public SessionDetails(String sessionId, String name, String fixVersion, String senderCompID,
                              String targetCompID, String connectionType, String hostPort,
                              int heartbeatSecs, String status, int txSeq, int rxSeq) {
            this(sessionId, name, fixVersion, senderCompID, targetCompID, connectionType, hostPort,
                    heartbeatSecs, status, txSeq, rxSeq, SessionPurpose.ORDER_ENTRY);
        }
    }

    /**
     * Returns a {@link SessionDetails} snapshot for every registered session,
     * combining static configuration with live sequence numbers and status.
     */
    List<SessionDetails> listSessions();

    /** The sessions configured for {@code purpose}, e.g. only market data sessions. */
    default List<SessionDetails> listSessions(SessionPurpose purpose) {
        return listSessions().stream().filter(s -> s.purpose() == purpose).toList();
    }

    /**
     * What the session is for. An unknown session is {@link SessionPurpose#ORDER_ENTRY},
     * the purpose every session had before market data existed.
     */
    default SessionPurpose getSessionPurpose(String sessionId) {
        return SessionPurpose.ORDER_ENTRY;
    }

    /** Returns the IDs of all configured FIX sessions. */
    List<String> listSessionIds();

    /** Returns the human-readable name of a session (e.g. "OrderRouter-01"). */
    String getSessionName(String sessionId);

    /** Returns the connection status string for a session (e.g. "CONNECTED"). */
    String getStatus(String sessionId);

    /**
     * Returns {@code "Initiator"} or {@code "Acceptor"} for a session, or an empty
     * string when it is unknown. The UI uses this to label the action a session
     * actually performs: an initiator <em>connects</em>, an acceptor <em>listens</em>.
     */
    String getConnectionType(String sessionId);

    /** What a session is currently doing, which decides what its control offers. */
    enum SessionActivity {
        /** Doing nothing. The control starts it: Connect, or Listen. */
        IDLE,
        /**
         * An initiator dialling out, or an acceptor bound and waiting, with no
         * counterparty logged on yet. The control stops it.
         */
        PENDING,
        /** Logged on. The control disconnects it. */
        ESTABLISHED
    }

    /**
     * The session's current activity. Distinguishes "trying" from "doing nothing",
     * which a status alone cannot: an initiator retrying a refused connection and
     * one the user never started both sit outside CONNECTED.
     */
    SessionActivity getSessionActivity(String sessionId);

    /** Initiates a FIX connection for the given session. */
    void connect(String sessionId);

    /** Terminates the FIX connection for the given session. */
    void disconnect(String sessionId);

    /** Returns the current outbound (TX) sequence number. */
    int getTxSequence(String sessionId);

    /** Returns the current inbound (RX) sequence number. */
    int getRxSequence(String sessionId);

    /** Resets TX and RX sequence numbers to 1. */
    void resetSequence(String sessionId);

    /** Sets the next outbound (TX) sequence number for the given session. */
    void setTxSequence(String sessionId, int nextNum);

    /** Sets the next inbound (RX) sequence number for the given session. */
    void setRxSequence(String sessionId, int nextNum);

    /** Parameters for creating a new FIX session at runtime. */
    record NewSessionRequest(
            String  connectionType,   // "Initiator" | "Acceptor"
            String  fixVersion,       // application version, e.g. "FIX.4.4" or "FIX.5.0"
            String  beginString,      // transport version: same as fixVersion for FIX 4.x; "FIXT.1.1" for FIX 5.0+
            String  senderCompID,
            String  targetCompID,
            String  host,             // connect host (initiator) or bind host (acceptor)
            int     port,
            int     heartbeatSecs,
            boolean resetOnLogon,
            SessionPurpose purpose
    ) {
        public NewSessionRequest {
            if (purpose == null) purpose = SessionPurpose.ORDER_ENTRY;
        }

        /** An order entry session. */
        public NewSessionRequest(String connectionType, String fixVersion, String beginString,
                                 String senderCompID, String targetCompID, String host, int port,
                                 int heartbeatSecs, boolean resetOnLogon) {
            this(connectionType, fixVersion, beginString, senderCompID, targetCompID, host, port,
                    heartbeatSecs, resetOnLogon, SessionPurpose.ORDER_ENTRY);
        }
    }

    /** Adds and starts a new FIX session without restarting existing sessions. */
    void addSession(NewSessionRequest request);

    /** Removes the existing session identified by {@code sessionId} and replaces it with a new one. */
    void updateSession(String sessionId, NewSessionRequest request);

    /**
     * Disconnects (if currently connected) and permanently removes the session.
     * Any on-disk QuickFIX/J session files are archived with a {@code .deleted.{unix_timestamp}} suffix.
     */
    void deleteSession(String sessionId);

    /**
     * Parses {@code rawMessage} (fields delimited by {@code delimiter}) into a FIX
     * {@link quickfix.Message} and sends it to the given session.
     *
     * <p>Engine-owned tags (8 BeginString, 9 BodyLength, 10 CheckSum, 34 MsgSeqNum,
     * 49 SenderCompID, 52 SendingTime, 56 TargetCompID) are always stripped —
     * QuickFIX/J unconditionally overwrites them from the live session configuration.</p>
     *
     * @throws IllegalArgumentException if the session is not registered or tag 35 is absent
     * @throws RuntimeException         wrapping {@link quickfix.SessionNotFound} if the
     *                                  session is not connected
     */
    void sendRaw(String sessionId, String rawMessage, String delimiter);
}

package com.npsoftdev.fixsimulator.plugins.marketdata.internal;

import com.npsoftdev.fixsimulator.plugins.persistence.api.YamlPersistenceService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Saves each user's market data session and watched symbols to
 * {@code market-watchlists.yaml}, so a watchlist survives sign-out and restarts.
 */
public class WatchlistStore {

    private static final Logger log = LoggerFactory.getLogger(WatchlistStore.class);
    static final String FILENAME = "market-watchlists.yaml";

    /** One user's selection. Mutable; the service guards it. */
    static final class Watch {
        String sessionId;
        final LinkedHashSet<String> symbols = new LinkedHashSet<>();
    }

    private final YamlPersistenceService yaml;

    /** {@code yaml} may be null, for an in-memory store (tests). */
    public WatchlistStore(YamlPersistenceService yaml) {
        this.yaml = yaml;
    }

    Map<String, Watch> load() {
        Map<String, Watch> out = new LinkedHashMap<>();
        if (yaml == null || !yaml.exists(FILENAME)) return out;
        try {
            WatchFile f = yaml.load(FILENAME, WatchFile.class);
            if (f == null || f.entries == null) return out;
            for (WatchEntry e : f.entries) {
                if (e == null || e.username == null) continue;
                Watch w = new Watch();
                w.sessionId = e.sessionId;
                if (e.symbols != null) e.symbols.stream().filter(s -> s != null && !s.isBlank())
                        .forEach(w.symbols::add);
                out.put(e.username, w);
            }
        } catch (IOException | RuntimeException e) {
            log.warn("Could not read {}: {}", FILENAME, e.getMessage());
        }
        return out;
    }

    void save(Map<String, Watch> watches) {
        if (yaml == null) return;
        WatchFile f = new WatchFile();
        watches.forEach((user, w) -> {
            WatchEntry e = new WatchEntry();
            e.username = user;
            e.sessionId = w.sessionId;
            e.symbols = new ArrayList<>(w.symbols);
            f.entries.add(e);
        });
        try {
            yaml.save(FILENAME, f);
        } catch (IOException e) {
            log.error("Could not save {}: {}", FILENAME, e.getMessage());
        }
    }

    // ── YAML DTOs ─────────────────────────────────────────────────────────────

    public static class WatchFile {
        public List<WatchEntry> entries = new ArrayList<>();
    }

    public static class WatchEntry {
        public String username;
        public String sessionId;
        public List<String> symbols = new ArrayList<>();
    }
}

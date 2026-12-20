package com.npsoftdev.fixsimulator.plugins.marketdata.internal;

import com.npsoftdev.fixsimulator.plugins.persistence.api.YamlPersistenceService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;

/**
 * Backend settings for market data, in {@code market-data.yaml} in the data
 * directory. The file is written with defaults on first start so there is
 * something to edit; changes take effect on the next start.
 *
 * <p>{@code -Dfixulator.marketdata.maxSymbolsPerUser=N} overrides the file, for
 * a one-off run or a launcher's java options.</p>
 */
public final class MarketDataSettings {

    private static final Logger log = LoggerFactory.getLogger(MarketDataSettings.class);

    static final String FILENAME = "market-data.yaml";
    public static final String MAX_SYMBOLS_PROPERTY = "fixulator.marketdata.maxSymbolsPerUser";
    public static final int DEFAULT_MAX_SYMBOLS_PER_USER = 10;

    private final int maxSymbolsPerUser;

    MarketDataSettings(int maxSymbolsPerUser) {
        this.maxSymbolsPerUser = Math.max(1, maxSymbolsPerUser);
    }

    /** Soft limit on the symbols one user may watch. */
    public int maxSymbolsPerUser() {
        return maxSymbolsPerUser;
    }

    /** Reads the settings file, creating it with defaults when missing. {@code yaml} may be null. */
    public static MarketDataSettings load(YamlPersistenceService yaml) {
        int limit = DEFAULT_MAX_SYMBOLS_PER_USER;
        if (yaml != null) {
            try {
                if (yaml.exists(FILENAME)) {
                    SettingsFile f = yaml.load(FILENAME, SettingsFile.class);
                    if (f != null && f.maxSymbolsPerUser != null && f.maxSymbolsPerUser > 0) {
                        limit = f.maxSymbolsPerUser;
                    }
                } else {
                    SettingsFile f = new SettingsFile();
                    f.maxSymbolsPerUser = DEFAULT_MAX_SYMBOLS_PER_USER;
                    yaml.save(FILENAME, f);
                }
            } catch (IOException | RuntimeException e) {
                log.warn("Could not read {}; using defaults: {}", FILENAME, e.getMessage());
            }
        }
        String override = System.getProperty(MAX_SYMBOLS_PROPERTY);
        if (override != null && !override.isBlank()) {
            try {
                int v = Integer.parseInt(override.trim());
                if (v > 0) limit = v;
            } catch (NumberFormatException e) {
                log.warn("Ignoring -D{}={}: not a number", MAX_SYMBOLS_PROPERTY, override);
            }
        }
        return new MarketDataSettings(limit);
    }

    /** YAML DTO. */
    public static class SettingsFile {
        /** Most symbols one user may watch on the Market info page. */
        public Integer maxSymbolsPerUser;
    }
}

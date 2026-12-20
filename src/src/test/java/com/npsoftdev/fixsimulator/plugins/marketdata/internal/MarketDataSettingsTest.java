package com.npsoftdev.fixsimulator.plugins.marketdata.internal;

import com.npsoftdev.fixsimulator.plugins.persistence.api.YamlPersistenceService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** The per-user symbol limit, from {@code market-data.yaml} or a system property. */
class MarketDataSettingsTest {

    @TempDir
    Path dataDir;

    @AfterEach
    void clearProperty() {
        System.clearProperty(MarketDataSettings.MAX_SYMBOLS_PROPERTY);
    }

    @Test
    void firstStart_writesTheDefaultsSoThereIsSomethingToEdit() {
        MarketDataSettings s = MarketDataSettings.load(new YamlPersistenceService(dataDir));

        assertEquals(10, s.maxSymbolsPerUser());
        assertTrue(Files.exists(dataDir.resolve(MarketDataSettings.FILENAME)));
    }

    @Test
    void editedFile_setsTheLimit() throws Exception {
        Files.writeString(dataDir.resolve(MarketDataSettings.FILENAME), "maxSymbolsPerUser: 25\n");

        assertEquals(25, MarketDataSettings.load(new YamlPersistenceService(dataDir)).maxSymbolsPerUser());
    }

    @Test
    void systemProperty_overridesTheFile() throws Exception {
        Files.writeString(dataDir.resolve(MarketDataSettings.FILENAME), "maxSymbolsPerUser: 25\n");
        System.setProperty(MarketDataSettings.MAX_SYMBOLS_PROPERTY, "3");

        assertEquals(3, MarketDataSettings.load(new YamlPersistenceService(dataDir)).maxSymbolsPerUser());
    }

    @Test
    void nonsense_fallsBackToTheDefault() throws Exception {
        Files.writeString(dataDir.resolve(MarketDataSettings.FILENAME), "maxSymbolsPerUser: -4\n");
        System.setProperty(MarketDataSettings.MAX_SYMBOLS_PROPERTY, "lots");

        assertEquals(10, MarketDataSettings.load(new YamlPersistenceService(dataDir)).maxSymbolsPerUser());
    }
}

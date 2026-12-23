package com.npsoftdev.fixsimulator.plugins.connection.internal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import quickfix.DataDictionary;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** The FIX 5.0 SP2 dictionary a market data session parses SME's feed with. */
class MarketDataDictionaryTest {

    @TempDir
    Path dir;

    @Test
    void placesSmesExtraFieldsInTheEntryGroups() throws Exception {
        DataDictionary dd = new DataDictionary(MarketDataDictionary.ensure(dir).toString());

        assertTrue(dd.isField(2446), "AggressorSide is defined");
        DataDictionary snapshotEntry = dd.getGroup("W", 268).getDataDictionary();
        assertTrue(snapshotEntry.isField(1003), "TradeID in a W entry");
        assertTrue(snapshotEntry.isField(2446), "AggressorSide in a W entry");
        assertTrue(dd.getGroup("X", 268).getDataDictionary().isField(2446), "AggressorSide in an X entry");
        assertTrue(dd.isMsgField("W", 779), "LastUpdateTime in the W body");
        assertTrue(dd.isField(1682), "MDSecurityTradingStatus is defined");
        assertTrue(dd.isMsgField("W", 1682), "MDSecurityTradingStatus in the W body");
        assertTrue(dd.isMsgField("f", 75), "TradeDate in SecurityStatus");
        assertTrue(dd.getGroup("X", 268).getDataDictionary().isField(277), "TradeCondition on an imbalance entry");
    }

    @Test
    void ensure_writesOnceAndLeavesAnUpToDateFileAlone() throws Exception {
        Path file = MarketDataDictionary.ensure(dir);
        var written = Files.getLastModifiedTime(file);
        Thread.sleep(20);

        assertEquals(file, MarketDataDictionary.ensure(dir));
        assertEquals(written, Files.getLastModifiedTime(file));
    }

    @Test
    void ensure_replacesAStaleFile() throws Exception {
        Path file = dir.resolve(MarketDataDictionary.FILE_NAME);
        Files.writeString(file, "<fix/>");

        MarketDataDictionary.ensure(dir);

        assertTrue(Files.readString(file).contains("AggressorSide"));
    }
}

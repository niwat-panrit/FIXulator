package com.npsoftdev.fixsimulator.plugins.marketdata;

import com.npsoftdev.fixsimulator.core.FixSimulatorApplication;
import com.npsoftdev.fixsimulator.core.plugin.NavSection;
import com.npsoftdev.fixsimulator.core.plugin.SimulatorPlugin;
import com.npsoftdev.fixsimulator.core.ui.BasePage;
import com.npsoftdev.fixsimulator.plugins.connection.DefaultFixGatewayPlugin;
import com.npsoftdev.fixsimulator.plugins.connection.internal.LiveSessionFacade;
import com.npsoftdev.fixsimulator.plugins.marketdata.internal.GatewayMarketDataService;
import com.npsoftdev.fixsimulator.plugins.marketdata.internal.MarketDataSettings;
import com.npsoftdev.fixsimulator.plugins.marketdata.internal.WatchlistStore;
import com.npsoftdev.fixsimulator.plugins.marketdata.ui.MarketDataFeedResource;
import com.npsoftdev.fixsimulator.plugins.persistence.api.YamlPersistenceService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;

/**
 * Plugin that owns market data: the Market info page, its JSON feed, and the
 * service that subscribes over market data sessions.
 *
 * <p>It consumes only {@code MARKET_DATA} sessions from the gateway; the order
 * plugin consumes only {@code ORDER_ENTRY} ones. Neither sees the other's
 * traffic.</p>
 */
public class MarketDataPlugin implements SimulatorPlugin {

    private static final long serialVersionUID = 1L;
    private static final Logger log = LoggerFactory.getLogger(MarketDataPlugin.class);

    private final String id;
    private final String label;
    private final String iconClass;
    private final NavSection section;
    private final Class<? extends BasePage> pageClass;
    private final DefaultFixGatewayPlugin gateway;
    private final Path dataDir;

    public MarketDataPlugin(String id, String label, String iconClass, NavSection section,
                            Class<? extends BasePage> pageClass, DefaultFixGatewayPlugin gateway, Path dataDir) {
        this.id = id;
        this.label = label;
        this.iconClass = iconClass;
        this.section = section;
        this.pageClass = pageClass;
        this.gateway = gateway;
        this.dataDir = dataDir;
    }

    @Override public String getId()                           { return id; }
    @Override public String getLabel()                        { return label; }
    @Override public String getIconClass()                    { return iconClass; }
    @Override public NavSection getSection()                  { return section; }
    @Override public Class<? extends BasePage> getPageClass() { return pageClass; }

    @Override
    public void initialize(FixSimulatorApplication app) {
        YamlPersistenceService yaml = new YamlPersistenceService(dataDir);
        MarketDataSettings settings = MarketDataSettings.load(yaml);
        LiveSessionFacade facade = new LiveSessionFacade();

        GatewayMarketDataService service = new GatewayMarketDataService(
                gateway.getSessionIDs(), facade::sendToTarget,
                GatewayMarketDataService.defaultSendExecutor(),
                new WatchlistStore(yaml), settings.maxSymbolsPerUser());
        gateway.addMessageListener(service);
        app.setMarketDataService(service);
        app.mountResource(MarketDataFeedResource.PATH, MarketDataFeedResource.REFERENCE);
        log.info("Market data ready: up to {} symbol(s) per user", settings.maxSymbolsPerUser());
    }
}

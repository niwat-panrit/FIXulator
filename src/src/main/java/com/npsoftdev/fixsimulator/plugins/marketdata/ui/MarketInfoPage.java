package com.npsoftdev.fixsimulator.plugins.marketdata.ui;

import com.npsoftdev.fixsimulator.core.FixSimulatorSession;
import com.npsoftdev.fixsimulator.core.ui.BasePage;
import com.npsoftdev.fixsimulator.plugins.connection.api.ConnectionService;
import com.npsoftdev.fixsimulator.plugins.connection.api.ConnectionService.SessionActivity;
import com.npsoftdev.fixsimulator.plugins.connection.api.ConnectionService.SessionDetails;
import com.npsoftdev.fixsimulator.plugins.connection.api.SessionPurpose;
import com.npsoftdev.fixsimulator.plugins.connection.api.SessionStartException;
import com.npsoftdev.fixsimulator.plugins.marketdata.api.MarketDataService;
import com.npsoftdev.fixsimulator.plugins.user.api.AuthService;
import com.npsoftdev.fixsimulator.plugins.user.api.Permission;
import com.npsoftdev.fixsimulator.plugins.user.api.User;
import org.apache.wicket.AttributeModifier;
import org.apache.wicket.ajax.AbstractDefaultAjaxBehavior;
import org.apache.wicket.ajax.AjaxRequestTarget;
import org.apache.wicket.ajax.form.AjaxFormComponentUpdatingBehavior;
import org.apache.wicket.ajax.markup.html.AjaxLink;
import org.apache.wicket.ajax.markup.html.form.AjaxButton;
import org.apache.wicket.markup.head.CssHeaderItem;
import org.apache.wicket.markup.head.IHeaderResponse;
import org.apache.wicket.markup.head.JavaScriptHeaderItem;
import org.apache.wicket.markup.html.WebMarkupContainer;
import org.apache.wicket.markup.html.form.ChoiceRenderer;
import org.apache.wicket.markup.html.form.DropDownChoice;
import org.apache.wicket.markup.html.form.Form;
import org.apache.wicket.markup.html.form.TextField;
import org.apache.wicket.model.IModel;
import org.apache.wicket.model.LoadableDetachableModel;
import org.apache.wicket.model.Model;
import org.apache.wicket.request.cycle.RequestCycle;
import org.apache.wicket.request.resource.PackageResourceReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Market info: live level-2 market data from a market data session.
 *
 * <p>The user picks a market data session — independently of the order entry
 * session in the topbar, which this page never touches — and up to the
 * configured number of symbols. Each symbol gets a card with its depth, feed
 * status and statistics.</p>
 *
 * <p>The cards are drawn in the browser by {@code MarketInfoPage.js} from
 * {@link MarketDataFeedResource}, which long-polls; this class only renders the
 * controls and handles their actions. Services are looked up on every call so
 * none is captured in the serialised page.</p>
 */
public class MarketInfoPage extends BasePage {

    private static final Logger log = LoggerFactory.getLogger(MarketInfoPage.class);

    private final IModel<String> symbolModel = Model.of("");

    public MarketInfoPage() {
        super();

        IModel<List<SessionDetails>> mdSessions = new LoadableDetachableModel<>() {
            @Override
            protected List<SessionDetails> load() {
                ConnectionService cs = app().getConnectionService();
                return cs != null ? cs.listSessions(SessionPurpose.MARKET_DATA) : Collections.emptyList();
            }
        };

        // ── No market data session configured ───────────────────────────────
        WebMarkupContainer noSessions = new WebMarkupContainer("noMdSessions") {
            @Override
            protected void onConfigure() {
                super.onConfigure();
                setVisible(mdSessions.getObject().isEmpty());
            }
        };
        noSessions.add(new WebMarkupContainer("manageConnectionsHint") {
            @Override
            protected void onConfigure() {
                super.onConfigure();
                AuthService auth = app().getAuthService();
                setVisible(auth != null && auth.hasPermission(currentUser(), Permission.VIEW_MANAGE_FIX_CONNECTIONS));
            }
        });
        add(noSessions);

        // ── Everything else; the browser script reads its data attributes ───
        WebMarkupContainer root = new WebMarkupContainer("mdRoot");
        root.setOutputMarkupId(true);
        add(root);

        RemoveSymbolBehavior removeBehavior = new RemoveSymbolBehavior();
        root.add(removeBehavior);
        root.add(AttributeModifier.replace("data-feed-url",
                (IModel<String>) () -> urlFor(MarketDataFeedResource.REFERENCE, null).toString()));
        root.add(AttributeModifier.replace("data-remove-url",
                (IModel<String>) () -> removeBehavior.getCallbackUrl().toString()));

        // ── Session selection ────────────────────────────────────────────────
        IModel<String> selectedModel = new IModel<>() {
            @Override
            public String getObject() {
                MarketDataService md = mdSvc();
                User u = currentUser();
                return md != null && u != null ? md.getSelectedSession(u.username()).orElse(null) : null;
            }

            @Override
            public void setObject(String sessionId) {
                MarketDataService md = mdSvc();
                User u = currentUser();
                if (md == null || u == null) return;
                ConnectionService cs = app().getConnectionService();
                // Only a market data session may feed this page.
                if (sessionId != null && (cs == null
                        || cs.getSessionPurpose(sessionId) != SessionPurpose.MARKET_DATA)) {
                    return;
                }
                md.selectSession(u.username(), sessionId);
                log.info("User '{}' selected market data session {}", u.username(), sessionId);
            }
        };

        Form<Void> sessionForm = new Form<>("sessionForm");
        root.add(sessionForm);
        IModel<List<String>> sessionIds = () -> mdSessions.getObject().stream()
                .map(SessionDetails::sessionId).collect(Collectors.toList());
        DropDownChoice<String> sessionChoice = new DropDownChoice<>("mdSession", selectedModel, sessionIds,
                new ChoiceRenderer<>() {
                    @Override
                    public Object getDisplayValue(String id) {
                        Map<String, String> names = mdSessions.getObject().stream().collect(
                                Collectors.toMap(SessionDetails::sessionId, SessionDetails::name, (a, b) -> a));
                        return names.getOrDefault(id, id);
                    }

                    @Override
                    public String getIdValue(String id, int index) {
                        return id;
                    }
                });
        sessionChoice.setNullValid(false);
        sessionChoice.setMarkupId("mdSessionSelect");
        sessionChoice.add(new AjaxFormComponentUpdatingBehavior("change") {
            @Override
            protected void onUpdate(AjaxRequestTarget target) {
                // The feed notices the new selection and redraws the cards.
            }
        });
        sessionForm.add(sessionChoice);

        // ── Connect / disconnect the selected market data session ───────────
        // Shown and hidden by the browser script from the feed's session status.
        root.add(new AjaxLink<Void>("mdConnect") {
            @Override
            protected void onInitialize() {
                super.onInitialize();
                setMarkupId("mdConnectBtn");
            }

            @Override
            public void onClick(AjaxRequestTarget target) {
                String sid = selectedModel.getObject();
                ConnectionService cs = app().getConnectionService();
                if (!isMarketDataSession(cs, sid)) return;
                try {
                    if (cs.getSessionActivity(sid) == SessionActivity.PENDING) {
                        cs.disconnect(sid);
                    } else {
                        cs.connect(sid);
                    }
                } catch (SessionStartException e) {
                    error(e.getMessage());
                    target.add(getFeedbackArea());
                }
            }
        });
        root.add(new AjaxLink<Void>("mdDisconnect") {
            @Override
            protected void onInitialize() {
                super.onInitialize();
                setMarkupId("mdDisconnectBtn");
            }

            @Override
            public void onClick(AjaxRequestTarget target) {
                String sid = selectedModel.getObject();
                ConnectionService cs = app().getConnectionService();
                if (isMarketDataSession(cs, sid)) cs.disconnect(sid);
            }
        });

        // ── Add a symbol ─────────────────────────────────────────────────────
        Form<Void> addForm = new Form<>("addForm");
        addForm.setOutputMarkupId(true);
        root.add(addForm);
        TextField<String> symbolField = new TextField<>("symbol", symbolModel);
        symbolField.setOutputMarkupId(true);
        addForm.add(symbolField);
        addForm.add(new AjaxButton("addBtn", addForm) {
            @Override
            protected void onSubmit(AjaxRequestTarget target) {
                MarketDataService md = mdSvc();
                User u = currentUser();
                if (md == null || u == null) return;
                try {
                    md.addSymbol(u.username(), symbolModel.getObject());
                    log.info("User '{}' added {} to the market watchlist", u.username(), symbolModel.getObject());
                    symbolModel.setObject("");
                    target.add(addForm);
                } catch (MarketDataService.WatchlistException e) {
                    error(e.getMessage());
                }
                target.add(getFeedbackArea());
                target.focusComponent(symbolField);
            }
        });
    }

    @Override
    public void renderHead(IHeaderResponse response) {
        super.renderHead(response);
        response.render(CssHeaderItem.forReference(
                new PackageResourceReference(MarketInfoPage.class, "MarketInfoPage.css")));
        response.render(JavaScriptHeaderItem.forReference(
                new PackageResourceReference(MarketInfoPage.class, "MarketInfoPage.js")));
    }

    @Override
    protected void onDetach() {
        super.onDetach();
        symbolModel.detach();
    }

    /** Removes a symbol when its card's close button is pressed; the browser passes {@code symbol}. */
    private final class RemoveSymbolBehavior extends AbstractDefaultAjaxBehavior {
        private static final long serialVersionUID = 1L;

        @Override
        protected void respond(AjaxRequestTarget target) {
            String symbol = RequestCycle.get().getRequest().getRequestParameters()
                    .getParameterValue("symbol").toOptionalString();
            MarketDataService md = mdSvc();
            User u = currentUser();
            if (symbol == null || md == null || u == null) return;
            md.removeSymbol(u.username(), symbol);
            log.info("User '{}' removed {} from the market watchlist", u.username(), symbol);
        }
    }

    private MarketDataService mdSvc() {
        return app().getMarketDataService();
    }

    private static User currentUser() {
        return FixSimulatorSession.get().getAuthenticatedUser();
    }

    private static boolean isMarketDataSession(ConnectionService cs, String sid) {
        return sid != null && cs != null && cs.getSessionPurpose(sid) == SessionPurpose.MARKET_DATA;
    }
}

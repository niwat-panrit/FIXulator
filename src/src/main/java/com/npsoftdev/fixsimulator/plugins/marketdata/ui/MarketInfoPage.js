/*
 * Market info page: draws one card per watched symbol from the long-polling
 * JSON feed (MarketDataFeedResource).
 *
 * Speed without overload:
 *  - The feed answers as soon as anything shown changes, so updates are drawn
 *    without waiting for a timer.
 *  - Each answer carries only the symbols that changed, with their latest
 *    state; a burst of updates arrives as one answer instead of a queue.
 *  - Requests are at least MIN_INTERVAL_MS apart, so the page redraws at most
 *    ~10 times a second however busy the market is.
 *  - Drawing waits for the next animation frame and touches only the cells
 *    whose text changed. Nothing is drawn while the tab is hidden.
 *
 * CSP: no inline handlers or styles. Text is set with textContent, never
 * innerHTML, and bar widths through element.style, which CSP allows.
 */
(function () {
    'use strict';

    var MIN_INTERVAL_MS = 100;
    var HIDDEN_INTERVAL_MS = 2000;
    var DEPTH_KEY = 'fixulator.marketInfo.depth';

    function ready(fn) {
        if (document.readyState !== 'loading') fn();
        else document.addEventListener('DOMContentLoaded', fn);
    }

    ready(function () {
        var root = document.querySelector('.md-root');
        if (!root) return;

        var feedUrl = root.getAttribute('data-feed-url');
        var removeUrl = root.getAttribute('data-remove-url');
        var grid = document.getElementById('mdGrid');
        var empty = document.getElementById('mdEmpty');
        var countEl = document.getElementById('mdCount');
        var statusEl = document.getElementById('mdSessionStatus');
        var connectBtn = document.getElementById('mdConnectBtn');
        var connectLabel = document.getElementById('mdConnectLabel');
        var disconnectBtn = document.getElementById('mdDisconnectBtn');
        var linkEl = document.getElementById('mdLink');
        var linkLabel = document.getElementById('mdLinkLabel');
        var refEl = document.getElementById('mdReference');
        var datalist = document.getElementById('mdInstrumentList');
        var depthSel = document.getElementById('mdDepth');

        var state = { v: 0, sel: null, watch: '', st: '', depth: readDepth() };
        var cards = {};          // symbol -> card
        var order = [];          // symbols in display order
        var pending = null;      // merged answers not yet drawn
        var frameRequested = false;
        var controller = null;
        var restartRequested = false;
        var stopped = false;
        var failures = 0;
        var timer = null;

        depthSel.value = String(state.depth);
        depthSel.addEventListener('change', function () {
            state.depth = parseInt(depthSel.value, 10) || 10;
            try { window.localStorage.setItem(DEPTH_KEY, String(state.depth)); } catch (e) { /* storage unavailable */ }
            restart();
        });

        document.addEventListener('visibilitychange', function () {
            if (!document.hidden) restart();
        });

        grid.addEventListener('click', function (ev) {
            var btn = ev.target.closest('.md-remove');
            if (!btn) return;
            var symbol = btn.getAttribute('data-symbol');
            var card = cards[symbol];
            if (card) card.el.classList.add('md-removing');
            if (window.Wicket && Wicket.Ajax) {
                Wicket.Ajax.get({ u: removeUrl, ep: { symbol: symbol } });
            }
        });

        // ── Polling ────────────────────────────────────────────────────────

        function restart() {
            state.v = 0;   // ask for everything again
            if (controller) {
                restartRequested = true;
                controller.abort();
            } else {
                clearTimeout(timer);
                poll();
            }
        }

        function poll() {
            if (stopped) return;
            var started = Date.now();
            var waitForChange = !document.hidden && state.v > 0;
            var url = feedUrl + (feedUrl.indexOf('?') >= 0 ? '&' : '?')
                + 'since=' + state.v
                + '&sel=' + encodeURIComponent(state.sel || '')
                + '&depth=' + state.depth
                + '&w=' + encodeURIComponent(state.watch)
                + '&st=' + encodeURIComponent(state.st)
                + '&wait=' + (waitForChange ? '1' : '0');
            controller = typeof AbortController === 'function' ? new AbortController() : null;
            fetch(url, {
                credentials: 'same-origin',
                cache: 'no-store',
                headers: { 'Accept': 'application/json' },
                signal: controller ? controller.signal : undefined
            }).then(function (r) {
                if (r.status === 403) {
                    stopped = true;
                    setLink('down', 'Signed out — reload the page');
                    return null;
                }
                if (!r.ok) throw new Error('HTTP ' + r.status);
                return r.json();
            }).then(function (data) {
                controller = null;
                if (!data) return;
                failures = 0;
                setLink('live', 'Live');
                accept(data);
                schedule(Math.max(0, MIN_INTERVAL_MS - (Date.now() - started)));
            }).catch(function () {
                controller = null;
                if (restartRequested) {
                    restartRequested = false;
                    poll();
                    return;
                }
                failures++;
                setLink('down', 'Reconnecting…');
                schedule(Math.min(5000, 500 * failures));
            });
        }

        function schedule(delay) {
            clearTimeout(timer);
            timer = setTimeout(poll, document.hidden ? Math.max(delay, HIDDEN_INTERVAL_MS) : delay);
        }

        function accept(data) {
            if (data.full || data.sel !== state.sel) {
                pending = null;
                clearCards();
            }
            state.v = data.v;
            state.sel = data.sel;
            state.st = data.st || '';
            state.watch = (data.watch || []).join(',');

            if (!pending) pending = { symbols: {} };
            pending.session = data.session;
            pending.watch = data.watch || [];
            pending.limit = data.limit;
            if (data.instruments) pending.instruments = data.instruments;
            var syms = data.symbols || {};
            for (var k in syms) {
                if (Object.prototype.hasOwnProperty.call(syms, k)) pending.symbols[k] = syms[k];
            }
            if (!frameRequested && !document.hidden) {
                frameRequested = true;
                window.requestAnimationFrame(draw);
            } else if (document.hidden) {
                draw();
            }
        }

        // ── Drawing ────────────────────────────────────────────────────────

        function draw() {
            frameRequested = false;
            var p = pending;
            pending = null;
            if (!p) return;

            drawSession(p.session);
            countEl.textContent = p.watch.length + ' / ' + p.limit + ' symbols';
            countEl.classList.toggle('md-count-full', p.watch.length >= p.limit);
            if (p.instruments) drawInstruments(p.instruments);

            syncCards(p.watch);
            for (var symbol in p.symbols) {
                if (Object.prototype.hasOwnProperty.call(p.symbols, symbol) && cards[symbol]) {
                    updateCard(cards[symbol], p.symbols[symbol]);
                }
            }
            empty.hidden = p.watch.length > 0;
        }

        function drawSession(s) {
            if (!s) {
                setBadge(statusEl, 'No session selected', 'bg-secondary');
                connectBtn.hidden = true;
                disconnectBtn.hidden = true;
                refEl.textContent = '';
                return;
            }
            if (!s.known) {
                setBadge(statusEl, 'Session not found', 'bg-danger');
                connectBtn.hidden = true;
                disconnectBtn.hidden = true;
                refEl.textContent = 'The selected session no longer exists or is no longer a market data session.';
                return;
            }
            var connected = s.status === 'CONNECTED';
            var pendingActivity = s.activity === 'PENDING';
            if (connected) setBadge(statusEl, 'Logged on', 'bg-success');
            else if (pendingActivity) setBadge(statusEl, s.acceptor ? 'Listening…' : 'Connecting…', 'bg-warning text-dark');
            else setBadge(statusEl, 'Disconnected', 'bg-secondary');

            connectBtn.hidden = connected;
            disconnectBtn.hidden = !connected;
            connectLabel.textContent = pendingActivity
                ? (s.acceptor ? 'Stop listening' : 'Stop connecting')
                : (s.acceptor ? 'Listen' : 'Connect');
            connectBtn.classList.toggle('btn-success', !pendingActivity);
            connectBtn.classList.toggle('btn-warning', pendingActivity);

            refEl.textContent = s.reference
                ? s.reference
                : (s.instrumentCount + ' instrument' + (s.instrumentCount === 1 ? '' : 's') + ' in reference data');
        }

        function drawInstruments(list) {
            var frag = document.createDocumentFragment();
            for (var i = 0; i < list.length; i++) {
                var o = document.createElement('option');
                o.value = list[i].s;
                if (list[i].id) o.label = list[i].s + ' (' + list[i].id + ')';
                frag.appendChild(o);
            }
            datalist.textContent = '';
            datalist.appendChild(frag);
        }

        function clearCards() {
            grid.textContent = '';
            cards = {};
            order = [];
        }

        /** Adds, removes and orders cards to match the watchlist. */
        function syncCards(watch) {
            var wanted = {};
            var i;
            for (i = 0; i < watch.length; i++) wanted[watch[i]] = true;
            for (i = 0; i < order.length; i++) {
                if (!wanted[order[i]] && cards[order[i]]) {
                    grid.removeChild(cards[order[i]].el);
                    delete cards[order[i]];
                }
            }
            var same = order.length === watch.length;
            for (i = 0; same && i < watch.length; i++) same = order[i] === watch[i];
            for (i = 0; i < watch.length; i++) {
                if (!cards[watch[i]]) cards[watch[i]] = createCard(watch[i]);
            }
            if (!same) {
                for (i = 0; i < watch.length; i++) grid.appendChild(cards[watch[i]].el);
                order = watch.slice();
            }
        }

        // ── Cards ──────────────────────────────────────────────────────────

        function el(tag, cls, text) {
            var e = document.createElement(tag);
            if (cls) e.className = cls;
            if (text !== undefined && text !== null) e.textContent = text;
            return e;
        }

        function createCard(symbol) {
            var c = { symbol: symbol, rows: [], lastTradeId: null, lastPrice: null, cache: {} };
            c.el = el('div', 'md-card');

            var head = el('div', 'md-card-head');
            var title = el('div', 'md-title');
            title.appendChild(el('span', 'md-symbol', symbol));
            c.secId = title.appendChild(el('span', 'md-secid'));
            c.secStatus = title.appendChild(el('span', 'badge bg-danger md-secstatus'));
            c.secStatus.hidden = true;
            head.appendChild(title);
            var right = el('div', 'md-head-right');
            c.state = right.appendChild(el('span', 'badge bg-secondary md-state', 'Waiting'));
            var remove = right.appendChild(el('button', 'btn-close md-remove'));
            remove.type = 'button';
            remove.title = 'Unsubscribe ' + symbol;
            remove.setAttribute('aria-label', 'Unsubscribe ' + symbol);
            remove.setAttribute('data-symbol', symbol);
            head.appendChild(right);
            c.el.appendChild(head);

            c.detail = c.el.appendChild(el('div', 'md-detail'));
            c.detail.hidden = true;

            // Trading phase, from the venue's SecurityStatus
            var phase = el('div', 'md-phase');
            c.phaseBadge = phase.appendChild(el('span', 'badge md-phase-badge bg-light text-muted', 'Phase unknown'));
            c.phaseInfo = phase.appendChild(el('span', 'md-phase-info'));
            c.el.appendChild(phase);

            // Call auction: indicative price and imbalance
            c.auction = c.el.appendChild(el('div', 'md-auction'));
            c.auction.appendChild(el('span', 'md-auction-label', 'Auction'));
            c.auctionPx = c.auction.appendChild(el('span', 'md-auction-px'));
            c.auctionImb = c.auction.appendChild(el('span', 'md-auction-imb'));
            c.auction.hidden = true;

            // Last trade and change versus reference
            var last = el('div', 'md-last');
            c.lastPx = last.appendChild(el('span', 'md-last-px', '—'));
            c.chg = last.appendChild(el('span', 'md-chg'));
            c.lastInfo = last.appendChild(el('span', 'md-last-info'));
            c.el.appendChild(last);

            // Statistics
            var stats = el('div', 'md-stats');
            c.stat = {};
            [['open', 'Open'], ['high', 'High'], ['low', 'Low'], ['vwap', 'VWAP'],
             ['volume', 'Volume'], ['ref', 'Ref'], ['band', 'Price band']].forEach(function (s) {
                var cell = el('div', s[0] === 'band' ? 'md-stat md-stat-wide' : 'md-stat');
                cell.appendChild(el('span', 'md-stat-label', s[1]));
                c.stat[s[0]] = cell.appendChild(el('span', 'md-stat-value', '—'));
                stats.appendChild(cell);
            });
            c.el.appendChild(stats);

            // Depth
            var table = el('table', 'md-depth');
            var thead = el('thead');
            var hr = el('tr');
            ['Ord', 'Qty', 'Bid', 'Ask', 'Qty', 'Ord'].forEach(function (h, i) {
                hr.appendChild(el('th', i < 3 ? 'md-bid-h' : 'md-ask-h', h));
            });
            thead.appendChild(hr);
            table.appendChild(thead);
            c.tbody = table.appendChild(el('tbody'));
            c.el.appendChild(table);
            c.levelsNote = c.el.appendChild(el('div', 'md-levels-note'));

            c.foot = c.el.appendChild(el('div', 'md-foot'));
            ensureRows(c, state.depth);
            return c;
        }

        function ensureRows(c, depth) {
            if (c.rows.length === depth) return;
            c.tbody.textContent = '';
            c.rows = [];
            for (var i = 0; i < depth; i++) {
                var tr = el('tr');
                var r = {
                    bo: tr.appendChild(el('td', 'md-num md-muted')),
                    bq: tr.appendChild(el('td', 'md-num md-qty')),
                    bp: tr.appendChild(el('td', 'md-num md-bid')),
                    ap: tr.appendChild(el('td', 'md-num md-ask')),
                    aq: tr.appendChild(el('td', 'md-num md-qty')),
                    ao: tr.appendChild(el('td', 'md-num md-muted'))
                };
                r.bqBar = r.bq.appendChild(el('span', 'md-bar md-bar-bid'));
                r.bqText = r.bq.appendChild(el('span', 'md-bar-text'));
                r.aqBar = r.aq.appendChild(el('span', 'md-bar md-bar-ask'));
                r.aqText = r.aq.appendChild(el('span', 'md-bar-text'));
                c.rows.push(r);
                c.tbody.appendChild(tr);
            }
        }

        var STATE_CSS = {
            LIVE: 'bg-success',
            SUBSCRIBING: 'bg-warning text-dark',
            RESYNCING: 'bg-warning text-dark',
            WAITING: 'bg-secondary',
            REJECTED: 'bg-danger',
            DISCONNECTED: 'bg-dark'
        };

        function updateCard(c, s) {
            ensureRows(c, state.depth);
            c.el.classList.toggle('md-stale', s.state === 'DISCONNECTED' || s.state === 'REJECTED');
            setBadge(c.state, s.stateLabel, STATE_CSS[s.state] || 'bg-secondary');
            c.detail.hidden = !s.detail;
            setText(c, 'detail', c.detail, s.detail || '');

            var inst = s.inst;
            setText(c, 'secId', c.secId, inst && inst.id ? '#' + inst.id : '');
            var suspended = inst && inst.status && inst.status !== '1';
            c.secStatus.hidden = !suspended;
            if (suspended) c.secStatus.textContent = inst.statusLabel;

            // Last trade: flash the price green or red when a new trade arrives.
            var last = s.last;
            if (last) {
                if (c.lastTradeId !== null && last.id !== c.lastTradeId && c.lastPrice !== null) {
                    flash(c.lastPx, Number(last.p) >= Number(c.lastPrice) ? 'md-flash-up' : 'md-flash-down');
                }
                c.lastTradeId = last.id;
                c.lastPrice = last.p;
                setText(c, 'lastPx', c.lastPx, last.p);
                // Auction trades have no aggressor: everything trades at one price.
                var side = last.side === '1' ? ' ▲ buy' : last.side === '2' ? ' ▼ sell' : ' · auction';
                setText(c, 'lastInfo', c.lastInfo, fmtQty(last.q) + ' @ ' + last.p + side + (last.t ? ' · ' + last.t : ''));
            } else {
                setText(c, 'lastPx', c.lastPx, '—');
                setText(c, 'lastInfo', c.lastInfo, 'No trades today');
            }
            setText(c, 'chg', c.chg, s.chg ? s.chg + ' (' + s.chgPct + '%)' : '');
            c.chg.classList.toggle('md-up', !!s.chg && s.chg.charAt(0) === '+');
            c.chg.classList.toggle('md-down', !!s.chg && s.chg.charAt(0) === '-');

            drawPhase(c, s);
            drawAuction(c, s.auction);

            setStat(c, 'open', s.open);
            setStat(c, 'high', s.high);
            setStat(c, 'low', s.low);
            setStat(c, 'vwap', s.vwap);
            setStat(c, 'volume', s.volume !== null && s.volume !== undefined ? fmtQty(s.volume) : null);
            setStat(c, 'ref', s.ref);
            setStat(c, 'band', inst && inst.low && inst.high ? inst.low + ' – ' + inst.high : null);

            drawDepth(c, s);

            var shownBids = s.bids.length, shownOffers = s.offers.length;
            var more = [];
            if (s.bidLevels > shownBids) more.push((s.bidLevels - shownBids) + ' more bid');
            if (s.offerLevels > shownOffers) more.push((s.offerLevels - shownOffers) + ' more ask');
            setText(c, 'levelsNote', c.levelsNote, more.length ? '+ ' + more.join(', ') + ' level(s)' : '');

            var foot = (inst && inst.lot ? 'Lot ' + fmtQty(inst.lot) + (inst.currency ? ' ' + inst.currency : '') + ' · ' : '')
                + 'RptSeq ' + (s.rptSeq >= 0 ? s.rptSeq : '—')
                + (s.mdReqId ? ' · ' + s.mdReqId : '')
                + (s.gaps ? ' · gaps ' + s.gaps : '')
                + (s.resyncs ? ' · resyncs ' + s.resyncs : '')
                + (s.updated ? ' · ' + s.updated : '');
            setText(c, 'foot', c.foot, foot);
        }

        // Colour by SecurityTradingStatus: 17 trading, 21 call auction, 18 closed, 2 halted.
        var PHASE_CSS = { '17': 'bg-success', '21': 'bg-warning text-dark', '18': 'bg-secondary', '2': 'bg-danger' };

        function drawPhase(c, s) {
            var p = s.phase;
            var name = p ? (p.name || 'Phase unknown') : 'Phase unknown';
            var css = p && PHASE_CSS[p.code] ? PHASE_CSS[p.code] : 'bg-light text-muted';
            if (c.cache.phaseCss !== css) {
                c.cache.phaseCss = css;
                c.phaseBadge.className = 'badge md-phase-badge ' + css;
            }
            setText(c, 'phaseName', c.phaseBadge, name);
            c.phaseBadge.title = p && p.codeLabel ? p.codeLabel + (p.id ? ' (' + p.id + ')' : '') : '';
            var info = [];
            if (p && p.session) info.push(p.session);
            if (p && p.since) info.push('since ' + p.since);
            if (s.tradeDate) info.push('trade date ' + s.tradeDate);
            setText(c, 'phaseInfo', c.phaseInfo, info.join(' · '));
        }

        function drawAuction(c, a) {
            c.auction.hidden = !a;
            if (!a) return;
            setText(c, 'auctionPx', c.auctionPx, a.px
                ? 'Indicative ' + a.px + (a.vol !== null && a.vol !== undefined ? ' × ' + fmtQty(a.vol) : '')
                : 'No indicative price');
            setText(c, 'auctionImb', c.auctionImb, a.imb !== null && a.imb !== undefined
                ? 'Imbalance ' + fmtQty(a.imb) + (a.imbSide ? ' ' + a.imbSide.toLowerCase() : '')
                : 'Balanced');
        }

        function drawDepth(c, s) {
            var max = 1, i;
            for (i = 0; i < s.bids.length; i++) max = Math.max(max, s.bids[i][1]);
            for (i = 0; i < s.offers.length; i++) max = Math.max(max, s.offers[i][1]);
            for (i = 0; i < c.rows.length; i++) {
                var r = c.rows[i], b = s.bids[i], a = s.offers[i];
                setCell(r, 'bo', r.bo, b ? b[2] : '');
                setCell(r, 'bqt', r.bqText, b ? fmtQty(b[1]) : '');
                setCell(r, 'bp', r.bp, b ? b[0] : '');
                setCell(r, 'ap', r.ap, a ? a[0] : '');
                setCell(r, 'aqt', r.aqText, a ? fmtQty(a[1]) : '');
                setCell(r, 'ao', r.ao, a ? a[2] : '');
                setWidth(r, 'bw', r.bqBar, b ? (100 * b[1] / max) : 0);
                setWidth(r, 'aw', r.aqBar, a ? (100 * a[1] / max) : 0);
            }
        }

        // ── Small helpers; each skips the DOM write when nothing changed ────

        function setText(c, key, node, text) {
            if (c.cache[key] === text) return;
            c.cache[key] = text;
            node.textContent = text;
        }

        function setCell(r, key, node, text) {
            var t = text === undefined || text === null ? '' : String(text);
            if (r[key + '$'] === t) return;
            r[key + '$'] = t;
            node.textContent = t;
        }

        function setWidth(r, key, node, pct) {
            var w = Math.round(pct) + '%';
            if (r[key + '$'] === w) return;
            r[key + '$'] = w;
            node.style.width = w;
        }

        function setStat(c, key, value) {
            setText(c, 'stat.' + key, c.stat[key], value === null || value === undefined ? '—' : String(value));
        }

        function setBadge(node, text, css) {
            node.className = 'badge ' + css + (node.classList.contains('md-state') ? ' md-state' : '');
            node.textContent = text;
        }

        function flash(node, cls) {
            node.classList.remove('md-flash-up', 'md-flash-down');
            void node.offsetWidth;   // restart the animation
            node.classList.add(cls);
        }

        function setLink(kind, text) {
            linkEl.classList.toggle('md-link-live', kind === 'live');
            linkEl.classList.toggle('md-link-down', kind === 'down');
            if (linkLabel.textContent !== text) linkLabel.textContent = text;
        }

        function fmtQty(n) {
            return Number(n).toLocaleString();
        }

        function readDepth() {
            var v = 10;
            try { v = parseInt(window.localStorage.getItem(DEPTH_KEY), 10) || 10; } catch (e) { /* storage unavailable */ }
            return v === 5 || v === 10 || v === 20 ? v : 10;
        }

        poll();
    });
})();

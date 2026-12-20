/*
 * The map page: Leaflet (bundled, the desktop app's copy) with the configured tile provider,
 * the reports from /api/v1 as markers coloured by condition (as on the desktop map), and a
 * panel listing the reports in view: the keyboard and screen reader alternative to the
 * markers, which are left out of the tab order.
 *
 * Adapted from the desktop's web/map.js: the data comes from the API instead of the Java
 * bridge, and the attribution is built from text and links instead of HTML. Report data only
 * ever reaches the page as text; its condition only picks a class from a fixed list.
 */
import './layout.js';
import {api} from './api.js';
import {badge, dateTime, el, fieldList, reportFields, reportHref, reportTitle, say, status} from './dom.js';
import {locate, timeZoneLocation} from './location.js';

const PAGE_SIZE = 500;
const MAX_PER_KIND = 5000;
const PANEL_LIMIT = 50;

const mapNode = document.getElementById('map');
const panelStatus = document.getElementById('panel-status');
const cards = document.getElementById('report-cards');
const locationStatus = document.getElementById('location-status');
const locateButton = document.getElementById('locate');
const fitButton = document.getElementById('fit-all');

const withPurity = mapNode.dataset.withPurity === 'true';
const maxZoom = Number.parseInt(mapNode.dataset.tileMaxZoom ?? '19', 10) || 19;

function attributionParts() {
    try {
        const parts = JSON.parse(mapNode.dataset.tileAttribution ?? '[]');
        return Array.isArray(parts) ? parts : [];
    } catch {
        return [];
    }
}

if (typeof L === 'undefined') {
    say(panelStatus, 'The map could not be loaded. The report lists still work.');
} else {
    start();
}

function start() {
    const map = L.map(mapNode, {
        worldCopyJump: true,
        minZoom: 2,
        maxZoom,
        attributionControl: false
    }).setView([20, 0], 2);
    const tiles = L.tileLayer(mapNode.dataset.tileUrl, {maxZoom}).addTo(map);

    // The attribution, as text and links built with DOM APIs (Leaflet's own control sets HTML).
    const attribution = L.control({position: 'bottomright'});
    attribution.onAdd = () => {
        const box = L.DomUtil.create('div', 'leaflet-control-attribution leaflet-control');
        box.appendChild(el('a', {text: 'Leaflet', attrs: {href: 'https://leafletjs.com', rel: 'noopener'}}));
        box.appendChild(document.createTextNode(' | '));
        attributionParts().forEach((part) => {
            const text = typeof part.text === 'string' ? part.text : '';
            if (typeof part.href === 'string' && /^https?:\/\//.test(part.href)) {
                box.appendChild(el('a', {text, attrs: {href: part.href, rel: 'noopener'}}));
            } else {
                box.appendChild(document.createTextNode(text));
            }
        });
        return box;
    };
    attribution.addTo(map);

    // Without the tile server no tile ever loads: say so instead of a silent grey map.
    let tilesLoaded = 0;
    let offlineShown = false;
    const offline = L.control({position: 'bottomleft'});
    offline.onAdd = () => el('div', {className: 'cwc-offline', text: 'Map tiles unavailable – the reports are still listed beside the map'});
    tiles.on('tileload', () => {
        tilesLoaded++;
        if (offlineShown) {
            offline.remove();
            offlineShown = false;
        }
    });
    tiles.on('tileerror', () => {
        if (tilesLoaded === 0 && !offlineShown) {
            offline.addTo(map);
            offlineShown = true;
        }
    });

    const markerLayer = L.layerGroup().addTo(map);
    const userLayer = L.layerGroup().addTo(map);
    const reports = [];
    const markers = new Map();
    const popups = new Map();
    let openKey = null;

    const icons = {};

    function icon(kind, condition) {
        const className = (kind === 'purity' ? 'cwc-purity-icon' : 'cwc-source-icon') + ' cwc-status-' + status(condition);
        if (!icons[className]) {
            icons[className] = kind === 'purity'
                ? L.divIcon({className, iconSize: [16, 16], iconAnchor: [8, 8], popupAnchor: [0, -8]})
                : L.divIcon({className, iconSize: [24, 30], iconAnchor: [12, 28], popupAnchor: [0, -26]});
        }
        return icons[className];
    }

    function condition(report) {
        return report.kind === 'purity' ? report.data.overallCondition : report.data.waterCondition;
    }

    function popupContent(report) {
        const title = reportTitle(report.kind, report.data.number);
        return el('div', {className: 'cwc-popup'},
            el('h3', {text: title}),
            fieldList(reportFields(report.kind, report.data), 'fields fields-compact'),
            el('a', {className: 'btn btn-primary btn-small', text: 'Details',
                attrs: {href: reportHref(report.kind, report.data.number)}}));
    }

    function addReport(kind, data) {
        const report = {kind, data, key: kind + ':' + data.number};
        const marker = L.marker([data.latitude, data.longitude], {
            icon: icon(kind, condition(report)),
            title: reportTitle(kind, data.number),
            // The panel is the keyboard way to the reports (one tab stop, not one per marker).
            keyboard: false,
            // Keep the small purity dots above the larger source pins.
            zIndexOffset: kind === 'purity' ? 1000 : 0
        });
        const content = popupContent(report);
        marker.bindPopup(content);
        marker.on('popupopen', () => {
            openKey = report.key;
        });
        marker.addTo(markerLayer);
        markers.set(report.key, marker);
        popups.set(report.key, content);
        reports.push(report);
    }

    async function loadAll(kind) {
        const path = kind === 'purity' ? '/api/v1/purity-reports' : '/api/v1/source-reports';
        let after = 0;
        let count = 0;
        for (;;) {
            const page = await api(path + '?limit=' + PAGE_SIZE + '&after=' + after);
            page.items.forEach((item) => addReport(kind, item));
            count += page.items.length;
            if (page.nextAfter === null || page.nextAfter === undefined || count >= MAX_PER_KIND) {
                return page.nextAfter !== null && page.nextAfter !== undefined;
            }
            after = page.nextAfter;
        }
    }

    // Legend: the shapes, and what the colours mean.
    const legend = L.control({position: 'bottomleft'});
    legend.onAdd = () => {
        const box = el('div', {className: 'cwc-legend'});
        const row = (glyph, text) => box.appendChild(el('div', {className: 'cwc-legend-row'},
            el('span', {className: glyph, attrs: {'aria-hidden': 'true'}}), document.createTextNode(text)));
        row('cwc-legend-source', 'Water source report');
        if (withPurity) {
            row('cwc-legend-purity', 'Water purity report');
        }
        box.appendChild(el('div', {className: 'cwc-legend-heading', text: 'Condition'}));
        row('cwc-legend-swatch cwc-status-success', withPurity ? 'Potable / Safe' : 'Potable');
        row('cwc-legend-swatch cwc-status-info', 'Clear');
        row('cwc-legend-swatch cwc-status-warning', withPurity ? 'Muddy / Treatable' : 'Muddy');
        row('cwc-legend-swatch cwc-status-danger', withPurity ? 'Waste / Unsafe' : 'Waste');
        return box;
    };

    function inView(report, bounds) {
        const {latitude, longitude} = report.data;
        // The map repeats the world: a report is in view on any of its copies.
        return [-360, 0, 360].some((shift) => bounds.contains([latitude, longitude + shift]));
    }

    function renderPanel() {
        const bounds = map.getBounds();
        const visible = reports.filter((r) => inView(r, bounds))
            .sort((a, b) => String(b.data.reportedAt).localeCompare(String(a.data.reportedAt)));
        const focusedKey = document.activeElement?.closest?.('#report-cards [data-key]')?.dataset.key;
        cards.replaceChildren(...visible.slice(0, PANEL_LIMIT).map(card));
        if (reports.length === 0) {
            say(panelStatus, 'There are no reports yet.');
        } else if (visible.length === 0) {
            say(panelStatus, 'No reports in view. Zoom out or choose “Show all reports”.');
        } else if (visible.length > PANEL_LIMIT) {
            say(panelStatus, 'The newest ' + PANEL_LIMIT + ' of ' + visible.length
                + ' reports in view. Zoom in to see fewer, or use the report lists.');
        } else {
            say(panelStatus, visible.length === 1 ? '1 report in view.' : visible.length + ' reports in view.');
        }
        if (focusedKey) {
            cards.querySelector('[data-key="' + CSS.escape(focusedKey) + '"] button')?.focus();
        }
    }

    function card(report) {
        const {kind, data} = report;
        const title = reportTitle(kind, data.number);
        const what = kind === 'purity'
            ? 'Virus ' + data.virusPpm + ' PPM, contaminant ' + data.contaminantPpm + ' PPM'
            : String(data.waterType);
        const show = el('button', {className: 'btn btn-small', attrs: {type: 'button'}},
            document.createTextNode('Show on map'), el('span', {className: 'visually-hidden', text: ': ' + title}));
        show.addEventListener('click', () => focusMarker(report.key, true));
        return el('li', {className: 'report-card-item', attrs: {'data-key': report.key}},
            el('article', {className: 'report-summary'},
                el('h3', {}, el('a', {text: title, attrs: {href: reportHref(kind, data.number)}})),
                el('p', {className: 'report-meta'}, badge(condition(report)),
                    document.createTextNode(' ' + what + ' · ' + dateTime(data.reportedAt))),
                show));
    }

    let panelTimer = 0;
    map.on('moveend zoomend', () => {
        window.clearTimeout(panelTimer);
        panelTimer = window.setTimeout(renderPanel, 120);
    });

    function focusMarker(key, moveFocus) {
        const marker = markers.get(key);
        if (!marker) {
            return false;
        }
        map.setView(marker.getLatLng(), Math.max(map.getZoom(), 13), {animate: false});
        marker.openPopup();
        if (moveFocus) {
            popups.get(key)?.querySelector('a')?.focus();
        }
        return true;
    }

    // When a popup closes while it has the focus, the focus goes back to its card (or the map).
    map.on('popupclose', (event) => {
        const content = event.popup.getContent();
        const key = openKey;
        openKey = null;
        if (content instanceof HTMLElement && (content.contains(document.activeElement)
            || document.activeElement === document.body)) {
            window.setTimeout(() => {
                const button = key && cards.querySelector('[data-key="' + CSS.escape(key) + '"] button');
                (button || mapNode).focus();
            }, 150);
        }
    });

    function fitAll() {
        if (reports.length > 0) {
            map.fitBounds(reports.map((r) => [r.data.latitude, r.data.longitude]),
                {maxZoom: 12, padding: [30, 30], animate: false});
        }
    }

    function showWhere(where) {
        userLayer.clearLayers();
        const timeZone = where.kind === 'timezone';
        L.circle([where.lat, where.lon], {
            radius: where.accuracyM,
            className: 'cwc-user-accuracy',
            interactive: false,
            color: '#0e7490',
            weight: 1.5,
            opacity: 0.8,
            dashArray: timeZone ? '6 6' : null,
            fillColor: '#06b6d4',
            fillOpacity: 0.1
        }).addTo(userLayer);
        L.circleMarker([where.lat, where.lon], {
            radius: 7,
            className: 'cwc-user-dot',
            interactive: false,
            color: '#ffffff',
            weight: 3,
            fillColor: '#0e7490',
            fillOpacity: 1
        }).addTo(userLayer);
        map.setView([where.lat, where.lon], timeZone ? 5 : Math.min(13, maxZoom), {animate: false});
    }

    locateButton.addEventListener('click', async () => {
        locateButton.disabled = true;
        say(locationStatus, 'Finding your location…');
        const {where, message} = await locate();
        if (where) {
            showWhere(where);
        }
        say(locationStatus, message);
        locateButton.disabled = false;
    });
    fitButton.addEventListener('click', () => {
        fitAll();
        renderPanel();
    });

    (async () => {
        try {
            const kinds = withPurity ? ['source', 'purity'] : ['source'];
            const capped = [];
            for (const kind of kinds) {
                if (await loadAll(kind)) {
                    capped.push(kind);
                }
            }
            if (reports.length > 0) {
                legend.addTo(map);
            }
            const focus = /^(source|purity):([1-9][0-9]{0,8})$/.exec(new URLSearchParams(window.location.search).get('focus') ?? '');
            if (focus && markers.has(focus[1] + ':' + focus[2])) {
                focusMarker(focus[1] + ':' + focus[2], false);
            } else if (reports.length > 0) {
                fitAll();
            } else {
                const where = await timeZoneLocation();
                if (where) {
                    map.setView([where.lat, where.lon], 5, {animate: false});
                }
            }
            renderPanel();
            if (capped.length > 0) {
                say(locationStatus, 'The map shows the first ' + MAX_PER_KIND + ' reports of each kind; the report lists have all of them.');
            }
        } catch (e) {
            say(panelStatus, e.message);
        }
    })();
}

/*
 * The base map of the web client's map views (the map page, the location picker of the
 * report forms): Leaflet with the configured tile provider, its attribution as text and links
 * built with DOM APIs (Leaflet's own control sets HTML), and a notice when no tile loads.
 *
 * The settings come from the map element's data attributes, set by the server:
 * data-tile-url, data-tile-max-zoom and data-tile-attribution (JSON: [{text, href?}]).
 */
import {el} from './dom.js';

function attributionParts(node) {
    try {
        const parts = JSON.parse(node.dataset.tileAttribution ?? '[]');
        return Array.isArray(parts) ? parts : [];
    } catch {
        return [];
    }
}

/**
 * @param {HTMLElement} node the map element
 * @param {{offlineText: string}} options what the notice says when no tile loads
 * @returns {{map: object, maxZoom: number}} the Leaflet map (world view) and its highest zoom
 */
export function baseMap(node, {offlineText}) {
    const maxZoom = Number.parseInt(node.dataset.tileMaxZoom ?? '19', 10) || 19;
    const map = L.map(node, {
        worldCopyJump: true,
        minZoom: 2,
        maxZoom,
        attributionControl: false
    }).setView([20, 0], 2);
    const tiles = L.tileLayer(node.dataset.tileUrl, {maxZoom}).addTo(map);

    const attribution = L.control({position: 'bottomright'});
    attribution.onAdd = () => {
        const box = L.DomUtil.create('div', 'leaflet-control-attribution leaflet-control');
        box.appendChild(el('a', {text: 'Leaflet', attrs: {href: 'https://leafletjs.com', rel: 'noopener'}}));
        box.appendChild(document.createTextNode(' | '));
        attributionParts(node).forEach((part) => {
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
    offline.onAdd = () => el('div', {className: 'cwc-offline', text: offlineText});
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
    return {map, maxZoom};
}

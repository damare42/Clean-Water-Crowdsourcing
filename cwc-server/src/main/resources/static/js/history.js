/*
 * The purity history (Managers): monthly averages from GET /api/v1/purity-history, drawn as
 * an SVG bar chart (built with DOM APIs, styled by classes) with the same numbers in a table
 * for screen readers and keyboard users. The months are calendar months in the browser's
 * time zone.
 */
import './layout.js';
import {api} from './api.js';
import {el, say} from './dom.js';
import {browserTimeZone, locate} from './location.js';

const SVG = 'http://www.w3.org/2000/svg';
const MONTHS = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September',
    'October', 'November', 'December'];

const form = document.getElementById('history-form');
const error = document.getElementById('form-error');
const result = document.getElementById('result');
const summary = document.getElementById('result-summary');
const chart = document.getElementById('chart');
const tbody = document.querySelector('#history-table tbody');
const locationStatus = document.getElementById('location-status');
const locateButton = document.getElementById('locate');
const field = (id) => document.getElementById(id);

// Prefill from the address (e.g. "Purity history here" on a report) and this year.
const query = new URLSearchParams(window.location.search);
for (const name of ['lat', 'lon', 'radiusKm', 'year']) {
    const value = query.get(name);
    if (value && /^-?[0-9]{1,5}(\.[0-9]{1,8})?$/.test(value)) {
        field(name).value = value;
    }
}
if (['Virus', 'Contaminant'].includes(query.get('metric'))) {
    field('metric').value = query.get('metric');
}
if (!field('year').value) {
    field('year').value = String(new Date().getFullYear());
}

function svg(tag, attrs = {}, text) {
    const node = document.createElementNS(SVG, tag);
    for (const [name, value] of Object.entries(attrs)) {
        node.setAttribute(name, String(value));
    }
    if (text !== undefined) {
        node.textContent = text;
    }
    return node;
}

/**
 * The y axis: steps of 1, 2, 2.5 or 5 times a power of ten, about four of them, from 0 to
 * the first step at or above the highest average (e.g. 0, 20, 40, 60 for 47.3).
 *
 * @returns {{max: number, step: number, decimals: number}}
 */
export function axis(highest) {
    const top = highest > 0 && Number.isFinite(highest) ? highest : 1;
    const raw = top / 4;
    const power = 10 ** Math.floor(Math.log10(raw));
    const step = Number(([1, 2, 2.5, 5, 10].map((f) => f * power).find((s) => s >= raw * (1 - 1e-9))).toPrecision(6));
    const max = Number((Math.max(step, Math.ceil(top / step - 1e-9) * step)).toPrecision(12));
    const decimals = (String(step).split('.')[1] || '').length;
    return {max, step, decimals};
}

function format(value, decimals = 2) {
    return Number(value).toLocaleString(undefined, {maximumFractionDigits: decimals});
}

// Below this width the months are shown by their first letter (the table has the names).
const NARROW = 480;
let drawn = null;

/**
 * Draws the chart at the figure's own width, in CSS pixels (the viewBox matches it), so
 * labels keep their 12px size on a phone as on a desktop.
 */
function drawChart(history, label) {
    drawn = {history, label};
    const width = Math.max(260, Math.round(chart.clientWidth || 640));
    const narrow = width < NARROW;
    const {max, step, decimals} = axis(Math.max(...history.months.map((m) => m.average), 0));
    const tickLabels = [];
    for (let i = 0; i * step <= max + step / 2; i++) {
        const value = Number((i * step).toFixed(decimals));
        tickLabels.push({value, text: format(value, decimals)});
    }
    const longest = Math.max(...tickLabels.map((t) => t.text.length));
    const left = Math.min(96, 16 + longest * 7.5);
    const right = 8;
    const top = 12;
    const bottom = 32;
    const height = narrow ? 240 : 300;
    const plotW = width - left - right;
    const plotH = height - top - bottom;
    const y = (value) => top + plotH - (value / max) * plotH;
    const band = plotW / 12;

    const titleId = 'chart-title';
    const descId = 'chart-desc';
    const root = svg('svg', {viewBox: '0 0 ' + width + ' ' + height, role: 'img', 'aria-labelledby': titleId + ' ' + descId,
        class: 'chart-svg'});
    root.appendChild(svg('title', {id: titleId}, label + ' by month, ' + history.year));
    root.appendChild(svg('desc', {id: descId}, history.months.length === 0 ? 'No reports.'
        : history.months.map((m) => MONTHS[m.month - 1] + ' ' + format(m.average)).join(', ')
        + '. The table below has the same numbers.'));
    tickLabels.forEach(({value, text}) => {
        root.appendChild(svg('line', {x1: left, x2: width - right, y1: y(value), y2: y(value), class: 'chart-grid'}));
        root.appendChild(svg('text', {x: left - 6, y: y(value) + 4, class: 'chart-label chart-label-y'}, text));
    });
    MONTHS.forEach((name, index) => {
        root.appendChild(svg('text', {x: left + band * index + band / 2, y: height - 10, class: 'chart-label chart-label-x'},
            narrow ? name.slice(0, 1) : name.slice(0, 3)));
    });
    history.months.forEach((m) => {
        const barY = y(m.average);
        const bar = svg('rect', {x: left + band * (m.month - 1) + band * 0.2, y: barY, width: band * 0.6,
            height: Math.max(1, top + plotH - barY), class: 'chart-bar'});
        bar.appendChild(svg('title', {}, MONTHS[m.month - 1] + ': ' + format(m.average) + ' (' + m.reports
            + (m.reports === 1 ? ' report)' : ' reports)')));
        root.appendChild(bar);
    });
    root.appendChild(svg('line', {x1: left, x2: width - right, y1: top + plotH, y2: top + plotH, class: 'chart-axis'}));
    chart.replaceChildren(root, el('figcaption', {text: label + ' by month (average of the reports in each month)'}));
}

function fillTable(history, label) {
    document.getElementById('average-heading').textContent = 'Average ' + label;
    tbody.replaceChildren(...history.months.map((m) => el('tr', {},
        el('th', {text: MONTHS[m.month - 1], attrs: {scope: 'row'}}),
        el('td', {text: format(m.average)}),
        el('td', {text: String(m.reports)}))));
    if (history.months.length === 0) {
        tbody.appendChild(el('tr', {}, el('td', {text: 'No reports', attrs: {colspan: '3'}})));
    }
}

async function show(moveFocus) {
    say(error, '');
    const params = new URLSearchParams({
        lat: field('lat').value.trim(),
        lon: field('lon').value.trim(),
        radiusKm: field('radiusKm').value.trim(),
        year: field('year').value.trim(),
        metric: field('metric').value
    });
    const zone = browserTimeZone();
    if (zone) {
        params.set('zone', zone);
    }
    try {
        const history = await api('/api/v1/purity-history?' + params);
        const label = history.metric === 'Contaminant' ? 'Contaminant PPM' : 'Virus PPM';
        summary.textContent = history.count === 0
            ? 'No purity reports within ' + format(history.radiusKm) + ' km in ' + history.year + '.'
            : history.count + (history.count === 1 ? ' purity report' : ' purity reports') + ' within '
            + format(history.radiusKm) + ' km in ' + history.year + ' (months in the time zone ' + history.zone + ').';
        result.hidden = false;
        drawChart(history, label);
        fillTable(history, label);
        if (moveFocus) {
            document.getElementById('result-heading').focus();
        }
    } catch (e) {
        result.hidden = true;
        say(error, e.message);
    }
}

form.addEventListener('submit', (event) => {
    event.preventDefault();
    show(true);
});

locateButton.addEventListener('click', async () => {
    locateButton.disabled = true;
    say(locationStatus, 'Finding your location…');
    const {where, message} = await locate();
    if (where) {
        field('lat').value = where.lat.toFixed(5);
        field('lon').value = where.lon.toFixed(5);
    }
    say(locationStatus, message);
    locateButton.disabled = false;
});

// Redraw at the new width when the window is resized (or the phone turned).
let resizeTimer = 0;
window.addEventListener('resize', () => {
    window.clearTimeout(resizeTimer);
    resizeTimer = window.setTimeout(() => {
        if (drawn && !result.hidden) {
            drawChart(drawn.history, drawn.label);
        }
    }, 150);
});

if (field('lat').value && field('lon').value) {
    show(false);
}

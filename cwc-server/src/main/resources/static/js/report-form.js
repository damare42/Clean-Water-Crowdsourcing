/*
 * Filing a report: POST /api/v1/source-reports or /purity-reports (JSON, with the CSRF
 * token), then the new report's page, which says it was filed.
 *
 * The location is entered as latitude and longitude (the keyboard way), or picked on the map
 * (a click or tap sets both fields), or taken from "Use my location" (asked only on that
 * click). The page checks the fields with the core's rules and messages before sending; the
 * API checks them again and its refusals are shown at the field they are about.
 */
import './layout.js';
import {api} from './api.js';
import {reportHref, say} from './dom.js';
import {baseMap} from './basemap.js';
import {clearErrors, parseDecimal, setFieldError, showApiError, showErrors} from './forms.js';
import {deviceLocation} from './location.js';

const MAX_PPM = 1000000;

const form = document.getElementById('report-form');
const alertNode = document.getElementById('form-error');
const kind = form.dataset.kind === 'purity' ? 'purity' : 'source';
const field = (id) => document.getElementById(id);
const latitude = field('latitude');
const longitude = field('longitude');
const locationStatus = field('location-status');
const locateButton = field('locate');
const pickNode = field('pick-map');

// Prefilled from the address, e.g. from a report's page ("File a purity report here").
const query = new URLSearchParams(window.location.search);
for (const [name, input] of [['lat', latitude], ['lon', longitude]]) {
    const value = query.get(name);
    if (value && /^-?[0-9]{1,3}(\.[0-9]{1,8})?$/.test(value)) {
        input.value = value;
    }
}

// --- The location picker --------------------------------------------------------------

let picker = null;

function startPicker() {
    if (typeof L === 'undefined' || !pickNode) {
        if (pickNode) {
            pickNode.hidden = true;
        }
        return;
    }
    const {map, maxZoom} = baseMap(pickNode, {offlineText: 'Map tiles unavailable – enter the coordinates instead'});
    let marker = null;

    function place(lat, lon, recenter) {
        if (!marker) {
            marker = L.circleMarker([lat, lon], {
                radius: 8, className: 'cwc-pick-dot', interactive: false,
                color: '#ffffff', weight: 3, fillColor: '#0e7490', fillOpacity: 1
            }).addTo(map);
        } else {
            marker.setLatLng([lat, lon]);
        }
        if (recenter) {
            map.setView([lat, lon], Math.max(map.getZoom(), Math.min(13, maxZoom)), {animate: false});
        }
    }

    map.on('click', (event) => {
        // The map repeats the world: bring the longitude back into [-180, 180].
        const {lat} = event.latlng;
        const lon = event.latlng.wrap().lng;
        latitude.value = lat.toFixed(5);
        longitude.value = lon.toFixed(5);
        setFieldError(latitude, '');
        setFieldError(longitude, '');
        place(lat, lon, false);
        say(locationStatus, 'Location set from the map: ' + latitude.value + ', ' + longitude.value + '.');
    });

    picker = {
        // Follows the fields when both hold valid coordinates.
        sync(recenter) {
            const lat = parseDecimal(latitude.value, -90, 90);
            const lon = parseDecimal(longitude.value, -180, 180);
            if (lat !== null && lon !== null) {
                place(lat, lon, recenter);
            }
        }
    };
    picker.sync(true);
}

startPicker();
[latitude, longitude].forEach((input) => input.addEventListener('change', () => picker?.sync(true)));

locateButton.addEventListener('click', async () => {
    locateButton.disabled = true;
    say(locationStatus, 'Finding your location…');
    try {
        // Only the browser's own position: a time zone's area is far too rough for a report.
        const where = await deviceLocation();
        latitude.value = where.lat.toFixed(5);
        longitude.value = where.lon.toFixed(5);
        setFieldError(latitude, '');
        setFieldError(longitude, '');
        picker?.sync(true);
        say(locationStatus, 'Location set from your device: ' + latitude.value + ', ' + longitude.value + '.');
    } catch (e) {
        say(locationStatus, (e.message === 'denied' ? 'Your browser did not share your location.'
            : 'Your location is not available.') + ' Click the map or enter the coordinates.');
    }
    locateButton.disabled = false;
});

// --- Checking and sending -------------------------------------------------------------

/** @returns {{errors: Array, body: object}} the core's checks, in the form's order */
function check() {
    const errors = [];
    const body = {};
    const number = (input, name, min, max) => {
        const value = parseDecimal(input.value, min, max);
        if (value === null) {
            errors.push({input, message: input.dataset.invalid});
        } else {
            body[name] = value;
        }
    };
    const choice = (input, name) => {
        if (!input.value) {
            errors.push({input, message: input.dataset.invalid});
        } else {
            body[name] = input.value;
        }
    };
    number(latitude, 'latitude', -90, 90);
    number(longitude, 'longitude', -180, 180);
    if (kind === 'purity') {
        choice(field('overallCondition'), 'overallCondition');
        number(field('virusPpm'), 'virusPpm', 0, MAX_PPM);
        number(field('contaminantPpm'), 'contaminantPpm', 0, MAX_PPM);
    } else {
        choice(field('waterType'), 'waterType');
        choice(field('waterCondition'), 'waterCondition');
    }
    return {errors, body};
}

form.addEventListener('submit', async (event) => {
    event.preventDefault();
    clearErrors(form, alertNode);
    const {errors, body} = check();
    if (showErrors(errors)) {
        return;
    }
    const button = form.querySelector('button[type="submit"]');
    button.disabled = true;
    try {
        const report = await api(kind === 'purity' ? '/api/v1/purity-reports' : '/api/v1/source-reports',
            {method: 'POST', body});
        window.location.assign(reportHref(kind, report.number) + '?filed=1');
    } catch (e) {
        showApiError(form, alertNode, e.message);
        if (!form.querySelector('[aria-invalid="true"]')) {
            alertNode.focus();
        }
        button.disabled = false;
    }
});

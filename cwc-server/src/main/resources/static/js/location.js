/*
 * Where the user is, for the map and the purity history:
 * - the browser's geolocation, only after the user asks for it (a "Use my location" button);
 * - otherwise the approximate position of the browser's time zone, from the time zone table
 *   the desktop app uses (tzdata's principal city per zone, geo/zone-coordinates.tsv).
 *   The table is the same for everyone, so the server never learns the zone; there is no IP
 *   lookup.
 */

/** How far off a time zone position may be, as on the desktop (ApproximateLocation). */
export const TIME_ZONE_ACCURACY_M = 250000;

let zones = null;

async function zoneTable() {
    if (!zones) {
        // Next to this module, so under the same versioned (long-cached) path.
        zones = fetch(new URL('../geo/zone-coordinates.tsv', import.meta.url), {credentials: 'same-origin'})
            .then((response) => (response.ok ? response.text() : ''))
            .then((text) => {
                const table = new Map();
                text.split('\n').forEach((line) => {
                    if (!line || line.startsWith('#')) {
                        return;
                    }
                    const [zone, lat, lon] = line.split('\t');
                    const latitude = Number.parseFloat(lat);
                    const longitude = Number.parseFloat(lon);
                    if (zone && Number.isFinite(latitude) && Number.isFinite(longitude)) {
                        table.set(zone, {lat: latitude, lon: longitude});
                    }
                });
                return table;
            })
            .catch(() => new Map());
    }
    return zones;
}

/** @returns {string} the browser's IANA time zone, e.g. "Europe/Berlin", or "" */
export function browserTimeZone() {
    try {
        return Intl.DateTimeFormat().resolvedOptions().timeZone || '';
    } catch {
        return '';
    }
}

/**
 * @returns {Promise<{lat: number, lon: number, accuracyM: number, kind: 'timezone', zone: string}|null>}
 *          the approximate position of the browser's time zone, or null if it has none
 */
export async function timeZoneLocation() {
    const zone = browserTimeZone();
    const point = zone ? (await zoneTable()).get(zone) : undefined;
    return point ? {lat: point.lat, lon: point.lon, accuracyM: TIME_ZONE_ACCURACY_M, kind: 'timezone', zone} : null;
}

/**
 * Asks the browser for the position (call only after the user asked for it).
 *
 * @returns {Promise<{lat: number, lon: number, accuracyM: number, kind: 'device'}>}
 * @throws {Error} if the browser has no geolocation, or it was refused or failed
 */
export function deviceLocation() {
    return new Promise((resolve, reject) => {
        if (!('geolocation' in navigator)) {
            reject(new Error('unavailable'));
            return;
        }
        navigator.geolocation.getCurrentPosition(
            (where) => resolve({
                lat: where.coords.latitude,
                lon: where.coords.longitude,
                accuracyM: Math.max(1, Math.min(where.coords.accuracy || 1000, 20000000)),
                kind: 'device'
            }),
            (failure) => reject(new Error(failure && failure.code === 1 ? 'denied' : 'failed')),
            {enableHighAccuracy: false, timeout: 15000, maximumAge: 300000});
    });
}

/**
 * The device position, or the time zone position if the browser does not give one.
 *
 * @returns {Promise<{where: object|null, message: string}>} the position (null if none) and a
 *          message for a status line
 */
export async function locate() {
    try {
        const where = await deviceLocation();
        return {where, message: 'Showing your location (accurate to about ' + distance(where.accuracyM) + ').'};
    } catch (e) {
        const why = e.message === 'denied' ? 'Your browser did not share your location.'
            : 'Your location is not available.';
        const where = await timeZoneLocation();
        if (where) {
            return {where, message: why + ' Showing the approximate area of your time zone (' + where.zone + ').'};
        }
        return {where: null, message: why};
    }
}

function distance(metres) {
    return metres >= 1000 ? Math.round(metres / 1000) + ' km' : Math.round(metres) + ' m';
}

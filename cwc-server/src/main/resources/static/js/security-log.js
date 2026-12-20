/*
 * The security log, for administrators: pages of 50 from /api/v1/admin/security-log, newest
 * first; "Load older" asks for the next page with the previous page's nextBefore (keyset
 * paging: no event is skipped or shown twice while new ones are written), "Show the newest"
 * starts again. Names and details are text, the names in <bdi>, with invisible characters
 * spelled out (<U+202E>), as in the desktop app's security log.
 */
import './layout.js';
import {api} from './api.js';
import {el, revealInvisible, say} from './dom.js';

const PAGE_SIZE = 50;
const TIME = new Intl.DateTimeFormat(undefined, {dateStyle: 'medium', timeStyle: 'medium'});

// The colours of the desktop app's badges (controller.Badges).
const STYLES = {
    LOGIN_FAILURE: 'warning', LOGIN_LOCKED: 'warning', PERMISSION_DENIED: 'warning', RATE_LIMITED: 'warning',
    ACCOUNT_BANNED: 'danger', ACCOUNT_DELETED: 'danger', SESSION_REVOKED: 'danger',
    REGISTRATION: 'success', ADMIN_CREATED: 'success', ACCOUNT_UNBANNED: 'success',
    PASSWORD_CHANGED: 'info'
};

const table = document.getElementById('log-table');
const body = table.querySelector('tbody');
const statusLine = document.getElementById('log-status');
const older = document.getElementById('load-older');
const refresh = document.getElementById('refresh');

let labels = {};
try {
    labels = JSON.parse(table.dataset.labels ?? '{}');
} catch {
    labels = {};
}

let nextBefore = null;
let shown = 0;

function label(type) {
    const known = Object.hasOwn(labels, type) ? labels[type] : null;
    if (typeof known === 'string') {
        return known;
    }
    // An event type this page does not know yet: readable all the same.
    const words = String(type).toLowerCase().replaceAll('_', ' ');
    return words ? words[0].toUpperCase() + words.slice(1) : '?';
}

function time(instant) {
    const date = new Date(instant);
    return Number.isNaN(date.getTime()) ? String(instant) : TIME.format(date);
}

const name = (text) => el('bdi', {className: 'username', text: revealInvisible(text ?? '')});

function row(event) {
    const style = Object.hasOwn(STYLES, event.eventType) ? STYLES[event.eventType] : 'neutral';
    return el('tr', {},
        el('td', {className: 'numeric', text: String(event.id)}),
        el('td', {className: 'nowrap'}, el('time', {text: time(event.occurredAt), attrs: {datetime: String(event.occurredAt)}})),
        el('td', {}, el('span', {className: 'badge badge-' + style, text: label(event.eventType)})),
        el('td', {}, name(event.actorName)),
        el('td', {}, name(event.subjectName)),
        el('td', {className: 'nowrap', text: event.ip ?? ''}),
        el('td', {className: 'detail', text: revealInvisible(event.detail ?? '')}));
}

async function load(fresh) {
    older.disabled = true;
    refresh.disabled = true;
    say(statusLine, 'Loading the security log…');
    try {
        const query = '?limit=' + PAGE_SIZE + (fresh || nextBefore === null ? '' : '&before=' + nextBefore);
        const page = await api('/api/v1/admin/security-log' + query);
        const rows = page.items.map(row);
        if (fresh) {
            body.replaceChildren(...rows);
            shown = rows.length;
        } else {
            body.append(...rows);
            shown += rows.length;
        }
        nextBefore = Number.isSafeInteger(page.nextBefore) ? page.nextBefore : null;
        older.hidden = nextBefore === null;
        if (shown === 0) {
            say(statusLine, 'The security log is empty.');
        } else {
            say(statusLine, (fresh ? '' : rows.length + ' older events loaded. ') + 'Showing ' + shown
                + (shown === 1 ? ' event' : ' events') + (nextBefore === null ? '.' : '; older ones are available.'));
        }
    } catch (e) {
        say(statusLine, e.message);
    }
    older.disabled = false;
    refresh.disabled = false;
}

older.addEventListener('click', () => load(false));
refresh.addEventListener('click', () => load(true));
load(true);

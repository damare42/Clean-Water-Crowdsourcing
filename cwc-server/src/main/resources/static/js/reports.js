/*
 * The report lists: pages of 25 from /api/v1/source-reports or /purity-reports, oldest first;
 * "Load more" asks for the next page with the previous page's nextAfter (keyset paging) and
 * moves the focus to the first new report.
 */
import './layout.js';
import {api} from './api.js';
import {badge, dateTime, el, position, reportHref, reportTitle, say, username} from './dom.js';

const PAGE_SIZE = 25;

const list = document.getElementById('report-list');
const statusLine = document.getElementById('list-status');
const more = document.getElementById('load-more');
const kind = list.dataset.kind === 'purity' ? 'purity' : 'source';
const path = kind === 'purity' ? '/api/v1/purity-reports' : '/api/v1/source-reports';

let after = 0;
let shown = 0;

function item(report) {
    const title = reportTitle(kind, report.number);
    const details = kind === 'purity'
        ? 'Virus ' + report.virusPpm + ' PPM, contaminant ' + report.contaminantPpm + ' PPM'
        : String(report.waterType);
    return el('li', {className: 'report-list-item'},
        el('article', {className: 'report-summary'},
            el('h2', {}, el('a', {text: title, attrs: {href: reportHref(kind, report.number)}})),
            el('p', {className: 'report-meta'},
                badge(kind === 'purity' ? report.overallCondition : report.waterCondition),
                document.createTextNode(' ' + details)),
            el('p', {className: 'report-meta muted'},
                document.createTextNode(dateTime(report.reportedAt) + ' · '),
                username(report.reporter),
                document.createTextNode(' · ' + position(report.latitude, report.longitude)))));
}

async function load(first) {
    more.disabled = true;
    say(statusLine, 'Loading reports…');
    try {
        const page = await api(path + '?limit=' + PAGE_SIZE + '&after=' + after);
        const items = page.items.map(item);
        list.append(...items);
        shown += items.length;
        const hasMore = page.nextAfter !== null && page.nextAfter !== undefined;
        if (hasMore) {
            after = page.nextAfter;
        }
        more.hidden = !hasMore;
        more.disabled = false;
        if (shown === 0) {
            say(statusLine, 'There are no reports yet.');
        } else {
            say(statusLine, (first ? '' : items.length + ' more loaded. ') + 'Showing ' + shown
                + (shown === 1 ? ' report' : ' reports') + (hasMore ? '; more are available.' : '.'));
        }
        if (!first && items.length > 0) {
            items[0].querySelector('a').focus();
        }
    } catch (e) {
        say(statusLine, e.message);
        more.disabled = false;
    }
}

more.addEventListener('click', () => load(false));
load(true);

/*
 * A report's page: GET /api/v1/source-reports/{n} or /purity-reports/{n}, shown as a list of
 * fields (text only).
 */
import './layout.js';
import {api} from './api.js';
import {fieldList, reportFields, say} from './dom.js';

const box = document.getElementById('report');
const statusLine = document.getElementById('report-status');
const kind = box.dataset.kind === 'purity' ? 'purity' : 'source';
const number = Number.parseInt(box.dataset.number, 10);

(async () => {
    try {
        const report = await api('/api/v1/' + (kind === 'purity' ? 'purity-reports/' : 'source-reports/') + number);
        document.getElementById('report-fields').replaceWith(fieldList(reportFields(kind, report)));
        const history = document.getElementById('history-here');
        if (history) {
            history.href = '/history?lat=' + encodeURIComponent(report.latitude.toFixed(5))
                + '&lon=' + encodeURIComponent(report.longitude.toFixed(5));
        }
        box.hidden = false;
        say(statusLine, '');
        statusLine.hidden = true;
    } catch (e) {
        say(statusLine, e.status === 404 ? 'There is no such report.' : e.message);
    }
})();

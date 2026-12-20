/*
 * DOM helpers and report formatting for the web client. Data from the API only ever goes
 * into the page as text (textContent and attribute values set by DOM APIs), never as HTML;
 * class names are picked from fixed lists.
 */

/**
 * @param {string} tag the element name
 * @param {{className?: string, text?: string, attrs?: Object<string, string>}} options
 * @param {...Node} children
 * @returns {HTMLElement}
 */
export function el(tag, {className, text, attrs} = {}, ...children) {
    const node = document.createElement(tag);
    if (className) {
        node.className = className;
    }
    if (text !== undefined) {
        node.textContent = text;
    }
    if (attrs) {
        for (const [name, value] of Object.entries(attrs)) {
            node.setAttribute(name, value);
        }
    }
    children.forEach((child) => node.appendChild(child));
    return node;
}

/** Shows a message in an element (a status line or an error), or hides it when empty. */
export function say(node, message) {
    if (!node) {
        return;
    }
    node.textContent = message ?? '';
    if (node.hasAttribute('hidden') || node.classList.contains('form-error')) {
        node.hidden = !message;
    }
}

// How good the water is: the same statuses and colours as the desktop map (model.map.MapMarker).
const STATUS = {
    Potable: 'success', Safe: 'success',
    Clear: 'info',
    Muddy: 'warning', Treatable: 'warning',
    Waste: 'danger', Unsafe: 'danger'
};

/**
 * @param {string} condition a source or purity condition, e.g. "Potable"
 * @returns {string} "success", "info", "warning", "danger" or "unknown"
 */
export function status(condition) {
    return Object.prototype.hasOwnProperty.call(STATUS, condition) ? STATUS[condition] : 'unknown';
}

/** A condition as a coloured badge (the colour is a class from a fixed list). */
export function badge(condition) {
    return el('span', {className: 'badge badge-' + status(condition), text: String(condition)});
}

const DATE_TIME = new Intl.DateTimeFormat(undefined, {dateStyle: 'medium', timeStyle: 'short'});

/** @returns {string} an API instant as local date and time */
export function dateTime(instant) {
    const date = new Date(instant);
    return Number.isNaN(date.getTime()) ? String(instant) : DATE_TIME.format(date);
}

/** @returns {string} a position with 5 decimals and N/S, E/W */
export function position(latitude, longitude) {
    const lat = Number(latitude);
    const lon = Number(longitude);
    return Math.abs(lat).toFixed(5) + '° ' + (lat < 0 ? 'S' : 'N') + ', '
        + Math.abs(lon).toFixed(5) + '° ' + (lon < 0 ? 'W' : 'E');
}

/** @returns {string} a PPM value */
export function ppm(value) {
    return Number(value).toLocaleString(undefined, {maximumFractionDigits: 3});
}

/** The title of a report, e.g. "Water source report #12". */
export function reportTitle(kind, number) {
    return (kind === 'purity' ? 'Water purity report #' : 'Water source report #') + number;
}

/** The page of a report. */
export function reportHref(kind, number) {
    return '/reports/' + (kind === 'purity' ? 'purity' : 'source') + '/' + encodeURIComponent(String(number));
}

/**
 * @returns {Array<{label: string, value: string, condition?: boolean}>} the fields of a report
 */
export function reportFields(kind, report) {
    const common = [
        {label: 'Reported', value: dateTime(report.reportedAt)},
        {label: 'Reporter', value: String(report.reporter), username: true},
        {label: 'Location', value: position(report.latitude, report.longitude)}
    ];
    if (kind === 'purity') {
        return common.concat([
            {label: 'Condition', value: String(report.overallCondition), condition: true},
            {label: 'Virus PPM', value: ppm(report.virusPpm)},
            {label: 'Contaminant PPM', value: ppm(report.contaminantPpm)}
        ]);
    }
    return common.concat([
        {label: 'Water type', value: String(report.waterType)},
        {label: 'Condition', value: String(report.waterCondition), condition: true}
    ]);
}

/**
 * A username, isolated from the text around it (<bdi>): a name with right-to-left letters or
 * direction characters cannot reorder the rest of the line.
 */
export function username(name) {
    return el('bdi', {className: 'username', text: String(name)});
}

// The characters model.Validation.isInvisible names, as the desktop app's admin tables spell
// them out (controller.Tables.revealInvisible): categories Cf, Cc, Zl and Zp, Unicode's
// Default_Ignorable_Code_Point (Hangul fillers, variation selectors, the grapheme joiner ...)
// and U+2800 braille pattern blank.
const INVISIBLE = /[\p{Cf}\p{Cc}\p{Zl}\p{Zp}\p{Default_Ignorable_Code_Point}\u2800]/u;

/**
 * @returns {string} the text with invisible characters (see INVISIBLE) spelled out as
 *          <U+202E>, as the desktop app's admin tables show them
 */
export function revealInvisible(text) {
    let shown = '';
    for (const ch of String(text)) {
        shown += INVISIBLE.test(ch)
            ? '<U+' + ch.codePointAt(0).toString(16).toUpperCase().padStart(4, '0') + '>'
            : ch;
    }
    return shown;
}

/** The fields of a report as a description list. */
export function fieldList(fields, className = 'fields') {
    const list = el('dl', {className});
    fields.forEach((field) => {
        list.appendChild(el('dt', {text: field.label}));
        let value;
        if (field.condition) {
            value = badge(field.value);
        } else if (field.username) {
            value = username(field.value);
        } else {
            value = document.createTextNode(field.value);
        }
        list.appendChild(el('dd', {}, value));
    });
    return list;
}

/*
 * Calls to /api/v1 for the web client's pages.
 *
 * - The session is the HttpOnly cookie; scripts never see it.
 * - Every state-changing request carries the CSRF token in X-CSRF-TOKEN (never in a URL or
 *   form field). The page gets the token in <meta name="csrf-token">; if the server no longer
 *   accepts it, a fresh one comes from GET /api/v1/auth/csrf and the request is sent once more.
 * - A 401 ends the page: the browser goes to the sign-in page, which says why (e.g. the ban
 *   message) from the problem's "reason", or that the session has ended.
 */

const CSRF_HEADER = 'X-CSRF-TOKEN';
const CSRF_REFUSED = 'The CSRF token is missing or not valid';
// The reasons the sign-in page has a message for (server.web.pages.SignInNotice).
const REASONS = new Set(['banned', 'deleted', 'password_changed', 'signed_out']);

let csrfToken = document.querySelector('meta[name="csrf-token"]')?.getAttribute('content') ?? '';

/** An error answer of the API: its status, its message ("detail") and reason, if any. */
export class ApiError extends Error {
    constructor(status, message, reason) {
        super(message);
        this.name = 'ApiError';
        this.status = status;
        this.reason = reason;
    }
}

/**
 * @param {string|undefined} reason the problem's reason
 * @returns {string} the sign-in page for a request the server refused with 401
 */
export function signInUrl(reason) {
    const code = typeof reason === 'string' && REASONS.has(reason) ? reason : 'expired';
    return '/signin?reason=' + encodeURIComponent(code);
}

async function problem(response) {
    try {
        const body = await response.json();
        return {
            detail: typeof body.detail === 'string' ? body.detail : '',
            reason: typeof body.reason === 'string' ? body.reason : undefined
        };
    } catch {
        return {detail: '', reason: undefined};
    }
}

async function refreshCsrf() {
    const response = await fetch('/api/v1/auth/csrf', {
        credentials: 'same-origin',
        headers: {Accept: 'application/json'}
    });
    if (response.ok) {
        const body = await response.json();
        if (typeof body.token === 'string') {
            csrfToken = body.token;
        }
    }
}

function send(path, method, body) {
    const headers = {Accept: 'application/json, application/problem+json'};
    if (body !== undefined) {
        headers['Content-Type'] = 'application/json';
    }
    if (method !== 'GET' && method !== 'HEAD') {
        headers[CSRF_HEADER] = csrfToken;
    }
    return fetch(path, {
        method,
        headers,
        credentials: 'same-origin',
        cache: 'no-store',
        redirect: 'error',
        body: body === undefined ? undefined : JSON.stringify(body)
    });
}

/**
 * Calls the API.
 *
 * @param {string} path e.g. "/api/v1/source-reports?limit=25"
 * @param {{method?: string, body?: object, onUnauthorized?: 'signin' | 'throw'}} options
 *        onUnauthorized: "signin" (the default) goes to the sign-in page on 401
 * @returns {Promise<any>} the JSON body, or null for 204
 * @throws {ApiError} for an error answer
 */
export async function api(path, {method = 'GET', body, onUnauthorized = 'signin'} = {}) {
    let response = await send(path, method, body);
    if (response.status === 403 && method !== 'GET') {
        const refused = await problem(response.clone());
        if (refused.detail === CSRF_REFUSED) {
            await refreshCsrf();
            response = await send(path, method, body);
        }
    }
    if (response.ok) {
        return response.status === 204 ? null : response.json();
    }
    const {detail, reason} = await problem(response);
    if (response.status === 401 && onUnauthorized === 'signin') {
        window.location.assign(signInUrl(reason));
        // The page is going away: nothing more to show.
        return new Promise(() => {});
    }
    // The API's own message (e.g. the lockout or rate limit with its wait); never HTML.
    const message = detail || 'The server could not answer (' + response.status + '). Please try again.';
    throw new ApiError(response.status, message, reason);
}

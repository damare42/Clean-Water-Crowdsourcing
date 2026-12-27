'use strict';
/*
 * The Content-Security-Policy and the pages' markup: no inline scripts, styles or event
 * handlers, the tile origin exactly as configured, and the violation listener of the
 * fixtures really catches violations.
 */
const {test, expect, state, signIn, signOut} = require('../support/fixtures');

const TILES = 'http://127.0.0.1:' + (process.env.CWC_E2E_TILES_PORT || '8096');
const POLICY = "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data: " + TILES
    + "; connect-src 'self' " + TILES + "; frame-ancestors 'none'; base-uri 'none'; form-action 'self'; object-src 'none'";

function checkMarkup(url, html) {
    const scripts = [...html.matchAll(/<script\b([^>]*)>([\s\S]*?)<\/script>/gi)];
    expect(scripts.length, url + ' has scripts').toBeGreaterThan(0);
    for (const [, attributes, body] of scripts) {
        expect(attributes, url + ': scripts come from /assets/').toMatch(/\bsrc="\/assets\/[^"]+\.js"/);
        expect(body.trim(), url + ': no inline script').toBe('');
    }
    expect(html, url + ': no style elements').not.toMatch(/<style\b/i);
    expect(html, url + ': no style attributes').not.toMatch(/\sstyle\s*=/i);
    expect(html, url + ': no event handler attributes').not.toMatch(/\son[a-z]+\s*=/i);
    expect(html, url + ': no javascript: URLs').not.toMatch(/javascript:/i);
}

test('headers and markup of every page', async ({page}) => {
    const response = await page.goto('/signin');
    const headers = response.headers();
    expect(headers['content-security-policy']).toBe(POLICY);
    expect(headers['x-frame-options']).toBe('DENY');
    expect(headers['x-content-type-options']).toBe('nosniff');
    expect(headers['referrer-policy']).toBe('same-origin');
    expect(headers['permissions-policy']).toBe('geolocation=(self), camera=(), microphone=()');
    expect(headers['cache-control']).toContain('no-store');
    checkMarkup('/signin', await response.text());
    checkMarkup('/register', await (await page.goto('/register')).text());
    const privacy = await page.goto('/privacy');
    expect(privacy.headers()['content-security-policy'], '/privacy').toBe(POLICY);
    checkMarkup('/privacy', await privacy.text());

    await signIn(page, state().accounts.manager);
    for (const url of ['/map', '/reports/source', '/reports/purity', '/reports/source/1', '/reports/purity/1', '/history',
        '/reports/source/new', '/reports/purity/new', '/reports/source/1?filed=1', '/profile']) {
        const page2 = await page.goto(url);
        expect(page2.headers()['content-security-policy'], url).toBe(POLICY);
        checkMarkup(url, await page2.text());
    }
    await page.goto('/map');
    await page.getByRole('button', {name: 'Sign out'}).click();
    await expect(page).toHaveURL(/\/signin\?reason=logged_out$/);
    await signIn(page, state().accounts.admin);
    for (const url of ['/admin/accounts', '/admin/security-log']) {
        const page2 = await page.goto(url);
        expect(page2.headers()['content-security-policy'], url).toBe(POLICY);
        checkMarkup(url, await page2.text());
    }
    // The cookies: __Host- prefixed, HttpOnly, Secure; the session SameSite=Lax, the CSRF cookie Strict.
    const cookies = await page.context().cookies();
    const session = cookies.find((c) => c.name === '__Host-cwc_session');
    const csrf = cookies.find((c) => c.name === '__Host-cwc_csrf');
    expect(session).toMatchObject({httpOnly: true, secure: true, sameSite: 'Lax', path: '/'});
    expect(csrf).toMatchObject({httpOnly: true, secure: true, sameSite: 'Strict', path: '/'});
});

test('the map loads its tiles from the configured provider only', async ({page}) => {
    const hosts = new Set();
    page.on('request', (request) => hosts.add(new URL(request.url()).origin));
    await signIn(page, state().accounts.user);
    await expect(page.locator('.leaflet-tile-loaded').first()).toBeVisible();
    expect([...hosts].sort()).toEqual([TILES, 'http://localhost:' + (process.env.CWC_E2E_PORT || '8095')].sort());
    const stats = await (await fetch(TILES + '/stats')).json();
    expect(stats.tiles).toBeGreaterThan(0);
});

test.describe('the checks themselves', () => {
    // Chrome also reports the violations of this test in the console.
    test.use({expectedConsoleErrors: ['violates the following Content Security Policy directive']});

    test('the violation listener catches inline scripts and styles', async ({page}) => {
        await page.goto('/signin');
        await page.evaluate(() => {
            const script = document.createElement('script');
            script.textContent = 'window.__inlineRan = true;';
            document.body.appendChild(script);
            document.body.setAttribute('style', 'background: red');
        });
        await expect.poll(() => page.evaluate(() => window.__cspViolations.length)).toBeGreaterThanOrEqual(2);
        expect(await page.evaluate(() => window.__inlineRan === true)).toBe(false);
        // Caught: clear them, so this test's own violations do not fail it.
        await page.evaluate(() => {
            window.__cspViolations = [];
        });
    });
});

test('versioned files are cached for a year; pages and the API never; an old version is gone', async ({page, request}) => {
    await signIn(page, state().accounts.user);
    const response = await page.goto('/reports/source/new');
    expect(response.headers()['cache-control']).toContain('no-store');
    const script = await page.locator('script[type="module"]').getAttribute('src');
    expect(script).toMatch(/^\/assets\/[0-9a-f]{16}\/js\/report-form\.js$/);
    const file = await request.get(script);
    expect(file.status()).toBe(200);
    expect(file.headers()['cache-control']).toBe('max-age=31536000, public, immutable');
    const style = await page.locator('link[rel="stylesheet"][href$="/css/app.css"]').getAttribute('href');
    expect((await request.get(style)).headers()['cache-control']).toBe('max-age=31536000, public, immutable');
    // Another version (e.g. from before an upgrade) is not served: the pages name the current one.
    const old = script.replace(/\/assets\/[0-9a-f]{16}\//, '/assets/0000000000000000/');
    expect((await request.get(old)).status()).toBe(404);
    const api = await page.evaluate(async () => (await fetch('/api/v1/source-reports?limit=1')).headers.get('cache-control'));
    expect(api).toContain('no-store');
});

test.describe('CSRF', () => {
    test.use({expectedHttpErrors: [403]});

    test('every write of the new pages needs the header token', async ({page}) => {
        const refusedWrites = (writes) => page.evaluate(async (list) => {
            const answers = [];
            for (const [method, path, body] of list) {
                const response = await fetch(path, {method, headers: {'Content-Type': 'application/json'},
                    body: body === null ? undefined : JSON.stringify(body)});
                answers.push(method + ' ' + path + ' ' + response.status + ' ' + (await response.json()).detail);
            }
            return answers;
        }, writes);
        const refusal = (write) => write[0] + ' ' + write[1] + ' 403 The CSRF token is missing or not valid';

        await signIn(page, state().accounts.worker);
        const writes = [
            ['POST', '/api/v1/source-reports', {latitude: 1, longitude: 1, waterType: 'Lake', waterCondition: 'Clear'}],
            ['POST', '/api/v1/purity-reports', {latitude: 1, longitude: 1, overallCondition: 'Safe', virusPpm: 1,
                contaminantPpm: 1}],
            ['PATCH', '/api/v1/me', {firstName: 'Changed'}],
            ['POST', '/api/v1/auth/password', {currentPassword: state().accounts.worker.password, newPassword: 'Other123'}]];
        expect(await refusedWrites(writes)).toEqual(writes.map(refusal));
        await page.goto('/profile');
        await expect(page.getByLabel('First name')).toHaveValue('Test');
        await signOut(page);

        await signIn(page, state().accounts.admin);
        const id = state().accounts.user.id;
        const adminWrites = [['POST', '/api/v1/admin/accounts/' + id + '/ban', null],
            ['POST', '/api/v1/admin/accounts/' + id + '/unban', null],
            ['POST', '/api/v1/admin/accounts/' + id + '/sessions/revoke', null],
            ['DELETE', '/api/v1/admin/accounts/' + id, null]];
        expect(await refusedWrites(adminWrites)).toEqual(adminWrites.map(refusal));
        await page.goto('/admin/accounts');
        const row = page.locator('#account-list > li')
            .filter({has: page.getByRole('heading', {name: state().accounts.locked.username, exact: true})});
        await expect(row).toContainText('Active');
    });

    test('a write without the header token is refused', async ({page}) => {
        await signIn(page, state().accounts.user);
        const status = await page.evaluate(async () => (await fetch('/api/v1/auth/logout', {method: 'POST'})).status);
        expect(status).toBe(403);
        // Still signed in: the page works.
        await page.goto('/reports/source');
        await expect(page.locator('#report-list > li')).toHaveCount(25);
    });
});

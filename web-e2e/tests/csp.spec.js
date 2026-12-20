'use strict';
/*
 * The Content-Security-Policy and the pages' markup: no inline scripts, styles or event
 * handlers, the tile origin exactly as configured, and the violation listener of the
 * fixtures really catches violations.
 */
const {test, expect, state, signIn} = require('../support/fixtures');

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

test.describe('CSRF', () => {
    test.use({expectedHttpErrors: [403]});

    test('a write without the header token is refused', async ({page}) => {
        await signIn(page, state().accounts.user);
        const status = await page.evaluate(async () => (await fetch('/api/v1/auth/logout', {method: 'POST'})).status);
        expect(status).toBe(403);
        // Still signed in: the page works.
        await page.goto('/reports/source');
        await expect(page.locator('#report-list > li')).toHaveCount(25);
    });
});

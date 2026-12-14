'use strict';
/*
 * Shared test fixtures:
 * - every page is watched for Content-Security-Policy violations (a securitypolicyviolation
 *   listener added before any page script) and for console errors and uncaught exceptions;
 *   each test ends with none, apart from the HTTP errors it expects (e.g. a refused sign-in);
 * - helpers for signing in, axe checks, screenshots and the database.
 */
const fs = require('node:fs');
const path = require('node:path');
const {spawnSync} = require('node:child_process');
const base = require('@playwright/test');
const AxeBuilder = require('@axe-core/playwright').default;

const {expect} = base;

function state() {
    return JSON.parse(process.env.CWC_E2E_STATE);
}

const test = base.test.extend({
    // HTTP statuses this test expects to see refused in the console (e.g. 401 for a wrong password).
    expectedHttpErrors: [[], {option: true}],
    // Console errors this test causes on purpose (substrings).
    expectedConsoleErrors: [[], {option: true}],

    page: async ({page, expectedHttpErrors, expectedConsoleErrors}, use) => {
        const problems = [];
        await page.addInitScript(() => {
            window.__cspViolations = [];
            document.addEventListener('securitypolicyviolation', (event) => {
                window.__cspViolations.push(event.violatedDirective + ' ' + event.blockedURI);
            });
        });
        page.on('console', (message) => {
            if (message.type() !== 'error') {
                return;
            }
            const text = message.text();
            const expected = expectedHttpErrors.some((status) => text.includes('status of ' + status + ' '))
                || expectedConsoleErrors.some((part) => text.includes(part));
            if (!expected) {
                problems.push('console error: ' + text + ' (' + (message.location().url || page.url()) + ')');
            }
        });
        page.on('pageerror', (error) => problems.push('uncaught: ' + error.message + ' (' + page.url() + ')'));
        page.checkCsp = async () => {
            const violations = await page.evaluate(() => window.__cspViolations || []);
            expect(violations, 'CSP violations on ' + page.url()).toEqual([]);
        };
        await use(page);
        if (!page.isClosed()) {
            const violations = await page.evaluate(() => window.__cspViolations || []).catch(() => []);
            problems.push(...violations.map((v) => 'CSP violation: ' + v));
        }
        expect(problems, 'CSP violations and console errors').toEqual([]);
    }
});

/** Signs in through the sign-in page and waits for the map. */
async function signIn(page, account) {
    await page.goto('/signin');
    await page.getByLabel('Username').fill(account.username);
    await page.getByLabel('Password').fill(account.password);
    await page.getByRole('button', {name: 'Sign in'}).click();
    await expect(page).toHaveURL(/\/map$/);
}

/** Signs out with the header's button and waits for the sign-in page. */
async function signOut(page) {
    await page.getByRole('button', {name: 'Sign out'}).click();
    await expect(page).toHaveURL(/\/signin\?reason=logged_out$/);
    await expect(page.getByText('You have signed out.')).toBeVisible();
}

/** axe-core on the page: no serious or critical violations (WCAG 2.1 A and AA). */
async function checkAxe(page, name) {
    const results = await new AxeBuilder({page}).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'best-practice'])
        .analyze();
    const serious = results.violations.filter((v) => v.impact === 'serious' || v.impact === 'critical');
    const summary = serious.map((v) => v.id + ' (' + v.impact + '): ' + v.nodes.map((n) => n.target.join(' ')).join(', '));
    expect(summary, 'axe on ' + name).toEqual([]);
    return results;
}

const SCREENSHOTS = process.env.CWC_E2E_SCREENSHOTS || path.join(__dirname, '..', 'test-results', 'screenshots');

/** A full-page screenshot into CWC_E2E_SCREENSHOTS; also checks for horizontal overflow. */
async function screenshot(page, name) {
    fs.mkdirSync(SCREENSHOTS, {recursive: true});
    const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
    expect(overflow, name + ': the page must not scroll sideways').toBeLessThanOrEqual(0);
    await page.screenshot({path: path.join(SCREENSHOTS, name + '.png'), fullPage: true});
}

/** Runs SQL in the scratch database as the runtime role (psql, from CWC_E2E_DB_URL). */
function sql(statement, ...values) {
    const url = new URL(process.env.CWC_E2E_DB_URL.replace(/^jdbc:/, ''));
    const args = ['-X', '-q', '-v', 'ON_ERROR_STOP=1', '-h', url.hostname, '-p', url.port || '5432',
        '-U', process.env.CWC_E2E_DB_USER, '-d', url.pathname.slice(1), '-At'];
    values.forEach((value, i) => args.push('-v', 'p' + (i + 1) + '=' + value));
    const result = spawnSync('psql', args, {
        input: statement,
        env: {...process.env, PGPASSWORD: process.env.CWC_E2E_DB_PASSWORD},
        encoding: 'utf8'
    });
    if (result.status !== 0) {
        throw new Error('psql failed: ' + result.stderr);
    }
    return result.stdout.trim();
}

module.exports = {test, expect, state, signIn, signOut, checkAxe, screenshot, sql, SCREENSHOTS};

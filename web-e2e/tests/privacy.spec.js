'use strict';
/*
 * The privacy notice: reachable signed out from the sign-in page (and from there back), with
 * the operator's settings from playwright.config.js shown as text and the server's own
 * retention settings; the fixtures fail the test on any CSP violation or console error.
 */
const {test, expect} = require('../support/fixtures');

test('the privacy notice opens from the sign-in page', async ({page}) => {
    await page.goto('/signin');
    await page.locator('.auth-privacy').getByRole('link', {name: 'Privacy'}).click();
    await expect(page).toHaveURL(/\/privacy$/);
    await expect(page.getByRole('heading', {level: 1, name: 'Privacy'})).toBeVisible();
    await expect(page).toHaveTitle(/Privacy/);

    // The operator's values, as text: the name's markup is not rendered.
    await expect(page.locator('#operator-name')).toHaveText('Example <b>Water</b> Trust');
    await expect(page.locator('#operator b')).toHaveCount(0);
    await expect(page.locator('#operator-contact')).toHaveAttribute('href', 'mailto:privacy@example.org');
    await expect(page.locator('#backup-retention'))
        .toHaveText('Backups are kept for 14 days, and their off-site copies for 90 days.');
    await expect(page.locator('#access-log'))
        .toHaveText('The web server keeps at most 5 log files of 10 MB, oldest deleted first.');
    await expect(page.locator('#server-log')).toHaveText('The server keeps its log for <em>7</em> days.');
    await expect(page.locator('main em')).toHaveCount(0);

    // The server's own settings (defaults here) and the tile provider.
    await expect(page.locator('#security-log-days')).toHaveText('365');
    await expect(page.locator('#web-idle')).toHaveText('30 minutes');
    await expect(page.locator('#web-absolute')).toHaveText('12 hours');
    await expect(page.locator('#login-failures')).toHaveText('1 day');
    await expect(page.locator('#tile-host')).toHaveText('127.0.0.1:' + (process.env.CWC_E2E_TILES_PORT || '8096'));

    // Linked from the footer and the registration page too.
    await page.locator('.site-footer').getByRole('link', {name: 'Privacy'}).click();
    await expect(page).toHaveURL(/\/privacy$/);
    await page.goto('/register');
    await expect(page.locator('.auth-privacy').getByRole('link', {name: 'Privacy'})).toHaveAttribute('href', '/privacy');
});

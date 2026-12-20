'use strict';
/*
 * The main read-only flow for each role, and the role matrix through the UI: what the
 * navigation offers, and what a page answers when typed in directly.
 */
const {test, expect, state, signIn, signOut} = require('../support/fixtures');

const MATRIX = {
    user: {nav: ['Map', 'Water sources'], purity: false, history: false, fileSource: true, filePurity: false},
    worker: {nav: ['Map', 'Water sources', 'Purity reports'], purity: true, history: false, fileSource: true,
        filePurity: true},
    manager: {nav: ['Map', 'Water sources', 'Purity reports', 'Purity history'], purity: true, history: true,
        fileSource: true, filePurity: true},
    admin: {nav: ['Map', 'Water sources', 'Accounts', 'Security log'], purity: false, history: false, fileSource: false,
        filePurity: false, admin: true}
};

for (const [role, rights] of Object.entries(MATRIX)) {
    test(role + ': map, lists, details, load more, sign out', async ({page}) => {
        const account = state().accounts[role];
        await signIn(page, account);

        // Header: who is signed in, and the navigation of this role.
        await expect(page.locator('.account-name')).toContainText(account.username);
        await expect(page.locator('.account-name')).toContainText(account.type);
        const nav = page.getByRole('navigation', {name: 'Main'});
        await expect(nav.getByRole('link')).toHaveText(rights.nav);
        await expect(nav.getByRole('link', {name: 'Map'})).toHaveAttribute('aria-current', 'page');

        // Map: tiles from the configured (mock) provider, markers coloured by condition.
        await expect(page.locator('.leaflet-tile-loaded').first()).toBeVisible();
        await expect(page.locator('.cwc-source-icon')).toHaveCount(state().reports);
        await expect(page.locator('.cwc-source-icon.cwc-status-success').first()).toBeAttached();
        await expect(page.locator('.cwc-source-icon.cwc-status-danger').first()).toBeAttached();
        await expect(page.locator('.cwc-purity-icon')).toHaveCount(rights.purity ? state().reports : 0);
        await expect(page.locator('.cwc-legend')).toContainText('Condition');
        await expect(page.locator('.leaflet-control-attribution')).toContainText('Example tiles');
        // The forms this role may use are offered beside the map.
        await expect(page.getByRole('link', {name: 'File a water source report'})).toHaveCount(rights.fileSource ? 1 : 0);
        await expect(page.getByRole('link', {name: 'File a water purity report'})).toHaveCount(rights.filePurity ? 1 : 0);

        // Panel: the reports in view, newest first; "Show on map" opens the marker's popup.
        const cards = page.locator('#report-cards > li');
        await expect(cards).toHaveCount(rights.purity ? 50 : state().reports);
        await expect(page.locator('#panel-status')).toContainText(rights.purity
            ? 'The newest 50 of 60 reports in view' : '30 reports in view');
        await cards.first().getByRole('button', {name: /Show on map/}).click();
        const popup = page.locator('.leaflet-popup');
        await expect(popup).toBeVisible();
        await expect(popup.getByRole('link', {name: 'Details'})).toBeFocused();
        await page.checkCsp();

        // Water source list: 25, then "Load more" adds the other 5 and moves the focus to them.
        await nav.getByRole('link', {name: 'Water sources'}).click();
        await expect(page).toHaveURL(/\/reports\/source$/);
        await expect(page.getByRole('heading', {level: 1})).toHaveText('Water source reports');
        const items = page.locator('#report-list > li');
        await expect(items).toHaveCount(25);
        await expect(page.locator('#list-status')).toHaveText('Showing 25 reports; more are available.');
        await page.getByRole('button', {name: 'Load more'}).click();
        await expect(items).toHaveCount(30);
        await expect(page.getByRole('button', {name: 'Load more'})).toBeHidden();
        await expect(items.nth(25).getByRole('link')).toBeFocused();
        await expect(page.locator('#list-status')).toHaveText('5 more loaded. Showing 30 reports.');

        // Details of the last one.
        await items.nth(29).getByRole('link').click();
        await expect(page).toHaveURL(/\/reports\/source\/30$/);
        await expect(page.getByRole('heading', {level: 1})).toHaveText('Water source report #30');
        await expect(page.locator('.fields')).toContainText('Water type');
        await expect(page.locator('.fields')).toContainText('Condition');
        await expect(page.getByRole('link', {name: 'Purity history here'})).toHaveCount(rights.history ? 1 : 0);
        await page.getByRole('link', {name: 'Show on map'}).click();
        await expect(page).toHaveURL(/\/map\?focus=source:30$/);
        await expect(page.locator('.leaflet-popup')).toContainText('Water source report #30');

        if (rights.purity) {
            await nav.getByRole('link', {name: 'Purity reports'}).click();
            await expect(page.getByRole('heading', {level: 1})).toHaveText('Water purity reports');
            await expect(items).toHaveCount(25);
            await page.getByRole('button', {name: 'Load more'}).click();
            await expect(items).toHaveCount(30);
            await items.first().getByRole('link').click();
            await expect(page.getByRole('heading', {level: 1})).toHaveText('Water purity report #1');
            await expect(page.locator('.fields')).toContainText('Virus PPM');
        }

        if (rights.history) {
            await page.goto('/reports/purity/1');
            await page.getByRole('link', {name: 'Purity history here'}).click();
            await expect(page).toHaveURL(/\/history\?lat=/);
            await expect(page.locator('#result-summary')).toContainText('purity reports within 25 km');
            await expect(page.locator('#chart svg rect.chart-bar')).toHaveCount(1);
            await expect(page.locator('#history-table tbody tr')).toHaveCount(1);
        }

        await signOut(page);
        // Signed out: the pages send the browser to the sign-in page again.
        await page.goto('/reports/source');
        await expect(page).toHaveURL(/\/signin$/);
    });
}

test.describe('role matrix through the pages', () => {
    // The 403 pages are expected here (the browser logs their status).
    test.use({expectedHttpErrors: [403]});

    const PAGES = [['/map', () => true], ['/reports/source', () => true], ['/reports/source/1', () => true],
        ['/reports/source/new', (r) => r.fileSource], ['/reports/purity', (r) => r.purity],
        ['/reports/purity/1', (r) => r.purity], ['/reports/purity/new', (r) => r.filePurity],
        ['/history', (r) => r.history], ['/profile', () => true], ['/admin/accounts', (r) => r.admin === true],
        ['/admin/security-log', (r) => r.admin === true]];

    for (const [role, rights] of Object.entries(MATRIX)) {
        test(role + ' sees exactly the pages of its permissions', async ({page}) => {
            await signIn(page, state().accounts[role]);
            for (const [url, allowed] of PAGES) {
                const response = await page.goto(url);
                expect(response.status(), url).toBe(allowed(rights) ? 200 : 403);
                if (!allowed(rights)) {
                    await expect(page.getByRole('heading', {level: 1})).toHaveText('Forbidden');
                    await expect(page.getByText('Your account type may not see this page.')).toBeVisible();
                    // The navigation never offers what the role may not see.
                    await expect(page.getByRole('navigation', {name: 'Main'}).getByRole('link')).toHaveText(rights.nav);
                }
            }
            await page.goto('/map');
            await signOut(page);
        });
    }
});

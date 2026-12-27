'use strict';
/*
 * Layout at phone, tablet and desktop widths: screenshots of every page (in
 * CWC_E2E_SCREENSHOTS) and no page wider than the window.
 */
const {test, expect, state, signIn, signOut, screenshot} = require('../support/fixtures');

const SIZES = [[375, 812], [768, 1024], [1440, 900]];

for (const [width, height] of SIZES) {
    test.describe(width + 'px', () => {
        test.use({viewport: {width, height}});

        test('every page fits the width', async ({page}) => {
            const size = width + 'x' + height;
            await page.goto('/signin');
            await screenshot(page, size + '-01-signin');
            await page.goto('/signin?reason=banned');
            await screenshot(page, size + '-02-signin-banned');
            await page.goto('/register');
            await screenshot(page, size + '-03-register');
            await page.goto('/privacy');
            await screenshot(page, size + '-04-privacy');

            await signIn(page, state().accounts.manager);
            await expect(page.locator('.leaflet-tile-loaded').first()).toBeVisible();
            await expect(page.locator('#report-cards > li')).toHaveCount(50);
            await expect(page.locator('#map')).toBeInViewport();
            if (width >= 768) {
                // Side by side, the map and its panel fill the window: the panel scrolls, not the page.
                const extra = await page.evaluate(() => document.documentElement.scrollHeight - window.innerHeight);
                expect(extra, 'the map page must not scroll').toBeLessThanOrEqual(0);
            }
            await screenshot(page, size + '-10-map');
            await page.locator('#report-cards > li').first().getByRole('button').click();
            await expect(page.locator('.leaflet-popup')).toBeVisible();
            await page.locator('#map').scrollIntoViewIfNeeded();
            await screenshot(page, size + '-11-map-popup');

            await page.goto('/reports/source');
            await expect(page.locator('#report-list > li')).toHaveCount(25);
            await screenshot(page, size + '-20-source-list');
            await page.goto('/reports/purity');
            await expect(page.locator('#report-list > li')).toHaveCount(25);
            await page.getByRole('button', {name: 'Load more'}).click();
            await expect(page.locator('#report-list > li')).toHaveCount(30);
            await screenshot(page, size + '-21-purity-list-all');
            await page.goto('/reports/source/7');
            await expect(page.locator('.fields')).toBeVisible();
            await screenshot(page, size + '-30-source-report');
            await page.goto('/reports/purity/7');
            await expect(page.locator('.fields')).toBeVisible();
            await page.getByRole('link', {name: 'Purity history here'}).click();
            await expect(page.locator('#chart svg')).toBeVisible();
            // The chart is drawn at the width it has: its labels are 12px on the screen at every width.
            const labels = await page.locator('#chart .chart-label').evaluateAll((nodes) =>
                nodes.map((node) => node.getBoundingClientRect().height));
            expect(labels.length).toBeGreaterThan(3);
            expect(Math.min(...labels), 'chart label height').toBeGreaterThanOrEqual(11);
            await screenshot(page, size + '-40-history');

            await page.goto('/reports/source/new');
            await expect(page.locator('#pick-map .leaflet-tile-loaded').first()).toBeVisible();
            await screenshot(page, size + '-50-source-form');
            await page.goto('/reports/purity/new?lat=33.749&lon=-84.388');
            await expect(page.locator('#pick-map .cwc-pick-dot')).toBeAttached();
            await page.getByRole('button', {name: 'File report'}).click();
            await expect(page.locator('#overallCondition')).toBeFocused();
            await screenshot(page, size + '-51-purity-form-errors');

            await page.goto('/profile');
            await expect(page.getByLabel('First name')).toHaveValue('Test');
            await screenshot(page, size + '-60-profile');

            await signOut(page);
            await signIn(page, state().accounts.admin);
            await page.goto('/admin/accounts');
            await expect(page.locator('#account-list > li')).toHaveCount(50);
            const row = page.locator('#account-list > li')
                .filter({has: page.getByRole('heading', {name: state().accounts.locked.username, exact: true})});
            await row.getByRole('button', {name: 'Delete'}).click();
            await expect(row.getByRole('group')).toBeVisible();
            await screenshot(page, size + '-70-admin-accounts-question');
            await row.getByRole('button', {name: 'Cancel'}).click();
            await page.goto('/admin/security-log');
            await expect(page.locator('#log-table tbody tr')).toHaveCount(50);
            await screenshot(page, size + '-71-security-log');
        });
    });
}

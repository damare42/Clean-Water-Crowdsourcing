'use strict';
/*
 * Location: the browser is only asked after "Use my location"; without its answer the map
 * shows the approximate area of the browser's time zone (from the time zone table, with no
 * IP lookup and nothing sent to the server).
 */
const {test, expect, state, signIn} = require('../support/fixtures');

async function countGeolocationCalls(page) {
    await page.addInitScript(() => {
        window.__geolocationCalls = 0;
        const original = navigator.geolocation.getCurrentPosition.bind(navigator.geolocation);
        navigator.geolocation.getCurrentPosition = (...args) => {
            window.__geolocationCalls++;
            return original(...args);
        };
    });
}

test.describe('with the browser sharing its position', () => {
    test.use({permissions: ['geolocation'], geolocation: {latitude: 33.7701, longitude: -84.3901, accuracy: 30}});

    test('map and history ask only after the button', async ({page}) => {
        await countGeolocationCalls(page);
        const requests = [];
        page.on('request', (request) => requests.push(request.url()));
        await signIn(page, state().accounts.manager);
        await expect(page.locator('#report-cards > li')).toHaveCount(50);
        expect(await page.evaluate(() => window.__geolocationCalls)).toBe(0);

        await page.getByRole('button', {name: 'Use my location'}).click();
        await expect(page.locator('#location-status')).toHaveText('Showing your location (accurate to about 30 m).');
        await expect(page.locator('path.cwc-user-dot')).toHaveCount(1);
        expect(await page.evaluate(() => window.__geolocationCalls)).toBe(1);

        await page.goto('/history');
        await page.getByRole('button', {name: 'Use my location'}).click();
        await expect(page.getByLabel('Latitude')).toHaveValue('33.77010');
        await expect(page.getByLabel('Longitude')).toHaveValue('-84.39010');
        await page.getByRole('button', {name: 'Show history'}).click();
        await expect(page.locator('#result-summary')).toContainText('purity reports within 25 km');
        await expect(page.getByRole('heading', {name: 'Result'})).toBeFocused();
        // Only this server was asked: no location service.
        expect(requests.filter((url) => !url.startsWith('http://localhost:') && !url.startsWith('http://127.0.0.1:'))).toEqual([]);
    });
});

test.describe('without the browser position, in Berlin time', () => {
    test.use({timezoneId: 'Europe/Berlin'});

    test('the time zone area', async ({page, context}) => {
        await context.clearPermissions();
        await signIn(page, state().accounts.user);
        await expect(page.locator('#report-cards > li')).toHaveCount(30);
        await page.getByRole('button', {name: 'Use my location'}).click();
        await expect(page.locator('#location-status')).toHaveText('Your browser did not share your location. '
            + 'Showing the approximate area of your time zone (Europe/Berlin).');
        await expect(page.locator('path.cwc-user-accuracy')).toHaveAttribute('stroke-dasharray', '6 6');
        await expect(page.locator('#panel-status')).toHaveText('No reports in view. Zoom out or choose “Show all reports”.');
        await page.getByRole('button', {name: 'Show all reports'}).click();
        await expect(page.locator('#panel-status')).toHaveText('30 reports in view.');
    });
});

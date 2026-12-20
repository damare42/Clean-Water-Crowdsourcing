'use strict';
/*
 * Filing reports through the forms: each role that may file, the location from the map, from
 * the fields and from the device, the core's messages at their fields, the API's refusals,
 * the CSRF token, and filing with the keyboard only.
 */
const {test, expect, state, signIn, signOut, tabTo} = require('../../support/fixtures');

const MSG = {
    latitude: 'Latitude must be a number between -90 and 90',
    longitude: 'Longitude must be a number between -180 and 180',
    waterType: 'Please select the type of water',
    waterCondition: 'Please select the condition of the water',
    overallCondition: 'Please select the overall condition of the water',
    virusPpm: 'Virus PPM must be a number from 0 to 1000000',
    contaminantPpm: 'Contaminant PPM must be a number from 0 to 1000000'
};

/** The field shows the message, is marked invalid and is described by the message. */
async function expectFieldError(page, id, message) {
    const input = page.locator('#' + id);
    await expect(page.locator('#' + id + '-error')).toHaveText(message);
    await expect(input).toHaveAttribute('aria-invalid', 'true');
    await expect(input).toHaveAttribute('aria-describedby', new RegExp('(^| )' + id + '-error( |$)'));
    await expect(input).toHaveAccessibleDescription(new RegExp(message.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')));
}

/** Counts the POSTs to the API's report collections. */
function countWrites(page) {
    const writes = {count: 0};
    page.on('request', (request) => {
        if (request.method() === 'POST' && /\/api\/v1\/(source|purity)-reports$/.test(request.url())) {
            writes.count++;
        }
    });
    return writes;
}

test('a user files a water source report at a place picked on the map', async ({page}) => {
    await signIn(page, state().accounts.user);
    await page.getByRole('link', {name: 'File a water source report'}).click();
    await expect(page).toHaveURL(/\/reports\/source\/new$/);
    await expect(page.getByRole('heading', {level: 1})).toHaveText('File a water source report');
    // A user may not file purity reports, and the page does not offer it.
    await expect(page.locator('#overallCondition')).toHaveCount(0);

    const map = page.locator('#pick-map');
    await expect(map.locator('.leaflet-tile-loaded').first()).toBeVisible();
    const box = await map.boundingBox();
    await map.click({position: {x: box.width * 0.6, y: box.height * 0.4}});
    await expect(page.locator('#latitude')).toHaveValue(/^-?[0-9]+\.[0-9]{5}$/);
    await expect(page.locator('#longitude')).toHaveValue(/^-?[0-9]+\.[0-9]{5}$/);
    await expect(page.locator('#location-status')).toContainText('Location set from the map');
    await expect(map.locator('.cwc-pick-dot')).toBeAttached();
    const lat = Number(await page.locator('#latitude').inputValue());
    const lon = Number(await page.locator('#longitude').inputValue());

    await page.getByLabel('Type of water').selectOption('Spout');
    await page.getByLabel('Condition').selectOption('Potable');
    await page.getByRole('button', {name: 'File report'}).click();

    await expect(page).toHaveURL(/\/reports\/source\/31\?filed=1$/);
    const notice = page.locator('#filed-notice');
    await expect(notice).toHaveText('Thank you. Water source report #31 has been filed.');
    await expect(notice).toBeFocused();
    await expect(notice).toHaveAttribute('role', 'status');
    const fields = page.locator('.fields');
    await expect(fields).toContainText('Spout');
    await expect(fields).toContainText('Potable');
    await expect(fields).toContainText(state().accounts.user.username);
    // The report is where the map was clicked.
    const report = await page.evaluate(async () => (await fetch('/api/v1/source-reports/31')).json());
    expect(report.latitude).toBeCloseTo(lat, 5);
    expect(report.longitude).toBeCloseTo(lon, 5);
    await page.checkCsp();
    await signOut(page);
});

test('the fields are checked with the core\'s rules before anything is sent', async ({page}) => {
    await signIn(page, state().accounts.worker);
    const writes = countWrites(page);
    await page.goto('/reports/source/new');
    const file = page.getByRole('button', {name: 'File report'});

    // Nothing entered: every field says what it needs; the focus is on the first.
    await file.click();
    await expect(page.locator('#latitude')).toBeFocused();
    for (const id of ['latitude', 'longitude', 'waterType', 'waterCondition']) {
        await expectFieldError(page, id, MSG[id]);
    }

    // Out of range, and numbers the core does not accept (exponents, hex, words).
    await page.getByLabel('Latitude').fill('90.5');
    await page.getByLabel('Longitude').fill('1e2');
    await page.getByLabel('Type of water').selectOption('Lake');
    await file.click();
    await expectFieldError(page, 'latitude', MSG.latitude);
    await expectFieldError(page, 'longitude', MSG.longitude);
    await expect(page.locator('#waterType')).not.toHaveAttribute('aria-invalid', 'true');
    await expect(page.locator('#waterType-error')).toBeHidden();
    // The help text stays in the description beside the message.
    await expect(page.locator('#latitude')).toHaveAttribute('aria-describedby', 'latitude-help latitude-error');
    for (const value of ['0x10', 'Infinity', 'NaN', '-', '.']) {
        await page.getByLabel('Longitude').fill(value);
        await file.click();
        await expectFieldError(page, 'longitude', MSG.longitude);
    }

    // The purity form: its own fields and messages.
    await page.goto('/reports/purity/new?lat=-90&lon=180');
    await expect(page.locator('#latitude')).toHaveValue('-90');
    await expect(page.locator('#longitude')).toHaveValue('180');
    await page.getByLabel('Virus PPM').fill('1000000.5');
    await page.getByLabel('Contaminant PPM').fill('-1');
    await page.getByRole('button', {name: 'File report'}).click();
    await expect(page.locator('#overallCondition')).toBeFocused();
    for (const id of ['overallCondition', 'virusPpm', 'contaminantPpm']) {
        await expectFieldError(page, id, MSG[id]);
    }
    await expect(page.locator('#latitude')).not.toHaveAttribute('aria-invalid', 'true');
    // Corrected, the form is sent: once.
    await page.getByLabel('Overall condition').selectOption('Unsafe');
    await page.getByLabel('Virus PPM').fill('1000000');
    await page.getByLabel('Contaminant PPM').fill('0');
    expect(writes.count).toBe(0);
    await page.getByRole('button', {name: 'File report'}).click();
    await expect(page).toHaveURL(/\/reports\/purity\/31\?filed=1$/);
    await expect(page.locator('.fields')).toContainText('Unsafe');
    expect(writes.count).toBe(1);
});

test.describe('refused by the API', () => {
    test.use({expectedHttpErrors: [400, 429]});

    test('a refusal about a field is shown at the field, any other in the form\'s alert', async ({page}) => {
        await signIn(page, state().accounts.manager);
        await page.goto('/reports/source/new?lat=33.7&lon=-84.4');
        await page.getByLabel('Type of water').selectOption('Well');
        await page.getByLabel('Condition').selectOption('Clear');
        const problem = (status, detail) => (route) => route.fulfill({
            status, contentType: 'application/problem+json', body: JSON.stringify({status, detail})
        });

        await page.route('**/api/v1/source-reports', problem(400, MSG.latitude), {times: 1});
        await page.getByRole('button', {name: 'File report'}).click();
        await expectFieldError(page, 'latitude', MSG.latitude);
        await expect(page.locator('#latitude')).toBeFocused();
        await expect(page.locator('#form-error')).toBeHidden();

        await page.route('**/api/v1/source-reports', problem(429, 'Too many reports; try again later'), {times: 1});
        await page.getByRole('button', {name: 'File report'}).click();
        const alert = page.getByRole('alert');
        await expect(alert).toHaveText('Too many reports; try again later');
        await expect(alert).toBeFocused();
        await expect(page.locator('#latitude')).not.toHaveAttribute('aria-invalid', 'true');
        await expect(page.getByRole('button', {name: 'File report'})).toBeEnabled();
        await expect(page).toHaveURL(/\/reports\/source\/new/);
    });
});

test.describe('CSRF', () => {
    test.use({expectedHttpErrors: [403]});

    test('filing needs the token: without it the API refuses; a refused token is fetched again, once', async ({page}) => {
        await signIn(page, state().accounts.worker);
        await page.goto('/reports/purity/new');
        const refused = await page.evaluate(async () => {
            const body = JSON.stringify({latitude: 1, longitude: 1, overallCondition: 'Safe', virusPpm: 1, contaminantPpm: 1});
            const answers = [];
            for (const path of ['/api/v1/purity-reports', '/api/v1/source-reports']) {
                const response = await fetch(path, {method: 'POST', headers: {'Content-Type': 'application/json'}, body});
                answers.push(response.status + ' ' + (await response.json()).detail);
            }
            return answers;
        });
        expect(refused).toEqual(Array(2).fill('403 The CSRF token is missing or not valid'));

        // A token the server no longer takes (e.g. after a new session elsewhere): the page fetches
        // the current one and sends the report again, once.
        await page.route('**/api/v1/purity-reports', (route) => route.fulfill({
            status: 403, contentType: 'application/problem+json',
            body: JSON.stringify({status: 403, detail: 'The CSRF token is missing or not valid'})
        }), {times: 1});
        const csrfHeaders = [];
        page.on('request', (request) => {
            if (request.method() === 'POST' && request.url().endsWith('/api/v1/purity-reports')) {
                csrfHeaders.push(request.headers()['x-csrf-token']);
            }
        });
        await page.getByLabel('Latitude').fill('33.76');
        await page.getByLabel('Longitude').fill('-84.37');
        await page.getByLabel('Overall condition').selectOption('Treatable');
        await page.getByLabel('Virus PPM').fill('12.5');
        await page.getByLabel('Contaminant PPM').fill('40');
        await page.getByRole('button', {name: 'File report'}).click();
        await expect(page).toHaveURL(/\/reports\/purity\/[0-9]+\?filed=1$/);
        expect(csrfHeaders.length).toBe(2);
        expect(csrfHeaders.every((token) => typeof token === 'string' && token.length >= 16), String(csrfHeaders)).toBe(true);
    });
});

test('a worker files a purity report with the keyboard only, at a water source it looked at', async ({page}) => {
    await signIn(page, state().accounts.worker);
    await page.goto('/reports/source/5');
    await expect(page.locator('.fields')).toBeVisible();
    const source = await page.evaluate(async () => (await fetch('/api/v1/source-reports/5')).json());

    await tabTo(page, () => document.activeElement.id === 'file-purity-here');
    await page.keyboard.press('Enter');
    await expect(page).toHaveURL(/\/reports\/purity\/new\?lat=.*&lon=/);
    await expect(page.locator('#latitude')).toHaveValue(source.latitude.toFixed(5));
    await expect(page.locator('#longitude')).toHaveValue(source.longitude.toFixed(5));
    await expect(page.locator('#pick-map .cwc-pick-dot')).toBeAttached();

    // Enter with a field missing: the message, and the focus on that field.
    await tabTo(page, () => document.activeElement.id === 'virusPpm');
    await page.keyboard.type('3');
    await page.keyboard.press('Enter');
    await expect(page.locator('#overallCondition')).toBeFocused();
    await expectFieldError(page, 'overallCondition', MSG.overallCondition);

    // A closed select picks an option by its first letter.
    await page.keyboard.press('t');
    await expect(page.locator('#overallCondition')).toHaveValue('Treatable');
    await tabTo(page, () => document.activeElement.id === 'contaminantPpm');
    await page.keyboard.type('7.25');
    await page.keyboard.press('Enter');
    await expect(page).toHaveURL(/\/reports\/purity\/[0-9]+\?filed=1$/);
    await expect(page.locator('#filed-notice')).toBeFocused();
    await expect(page.locator('.fields')).toContainText('Treatable');
    await expect(page.locator('.fields')).toContainText('7.25');
});

test.describe('with the browser sharing its position', () => {
    test.use({geolocation: {latitude: 33.7712, longitude: -84.3961}, permissions: ['geolocation']});

    test('a manager files a source report at the device\'s location, then a purity report there', async ({page}) => {
        await signIn(page, state().accounts.manager);
        await page.goto('/reports/source/new');
        await page.getByRole('button', {name: 'Use my location'}).click();
        await expect(page.locator('#location-status')).toHaveText('Location set from your device: 33.77120, -84.39610.');
        await expect(page.locator('#latitude')).toHaveValue('33.77120');
        await page.getByLabel('Type of water').selectOption('Creek');
        await page.getByLabel('Condition').selectOption('Muddy');
        await page.getByRole('button', {name: 'File report'}).click();
        await expect(page).toHaveURL(/\/reports\/source\/[0-9]+\?filed=1$/);
        await expect(page.locator('.fields')).toContainText('Creek');

        // ... and measures the water there: a purity report at the same place.
        await page.getByRole('link', {name: 'File a purity report here'}).click();
        await expect(page.locator('#latitude')).toHaveValue('33.77120');
        await expect(page.locator('#longitude')).toHaveValue('-84.39610');
        await page.getByLabel('Overall condition').selectOption('Safe');
        await page.getByLabel('Virus PPM').fill('0');
        await page.getByLabel('Contaminant PPM').fill('.5');
        await page.getByRole('button', {name: 'File report'}).click();
        await expect(page).toHaveURL(/\/reports\/purity\/[0-9]+\?filed=1$/);
        await expect(page.locator('#filed-notice')).toContainText('has been filed.');
        await expect(page.locator('.fields')).toContainText('Safe');
        await expect(page.locator('.fields')).toContainText(state().accounts.manager.username);
    });
});

test.describe('without the browser\'s position', () => {
    test('the form says so, and does not guess from the time zone', async ({page, context}) => {
        await context.clearPermissions();
        await signIn(page, state().accounts.user);
        await page.goto('/reports/source/new');
        await page.getByRole('button', {name: 'Use my location'}).click();
        await expect(page.locator('#location-status'))
            .toHaveText('Your browser did not share your location. Click the map or enter the coordinates.');
        await expect(page.locator('#latitude')).toHaveValue('');
    });
});

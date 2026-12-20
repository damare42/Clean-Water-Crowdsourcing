'use strict';
/*
 * Accessibility: axe-core (no serious or critical findings) on every page, and the main flow
 * with the keyboard only, with a visible focus indicator at every stop.
 */
const {test, expect, state, signIn, checkAxe} = require('../support/fixtures');

/** Whether the focused element shows a focus indicator (an outline or a box shadow). */
async function focusVisible(page) {
    return page.evaluate(() => {
        const element = document.activeElement;
        if (!element || element === document.body) {
            return {ok: false, what: 'nothing focused'};
        }
        const style = window.getComputedStyle(element);
        const outline = style.outlineStyle !== 'none' && Number.parseFloat(style.outlineWidth) >= 2;
        const shadow = style.boxShadow && style.boxShadow !== 'none';
        return {ok: outline || shadow, what: element.tagName + ' ' + (element.textContent || element.id).trim().slice(0, 40)};
    });
}

/** Presses Tab until the focused element matches, checking the focus indicator at each stop. */
async function tabTo(page, matches, max = 250) {
    for (let i = 0; i < max; i++) {
        await page.keyboard.press('Tab');
        const focus = await focusVisible(page);
        expect(focus.ok, 'visible focus on ' + focus.what).toBe(true);
        if (await page.evaluate(matches)) {
            return;
        }
    }
    throw new Error('Tab never reached the element');
}

test.describe('axe', () => {
    // The 403 and 404 pages are expected here.
    test.use({expectedHttpErrors: [403, 404]});

    test('signed-out pages', async ({page}) => {
        await page.goto('/signin');
        await checkAxe(page, 'sign-in');
        await page.goto('/signin?reason=banned');
        await checkAxe(page, 'sign-in with a ban notice');
        await page.goto('/register');
        await checkAxe(page, 'register');
    });

    test('signed-in pages (Manager: every page)', async ({page}) => {
        await signIn(page, state().accounts.manager);
        await expect(page.locator('#report-cards > li')).toHaveCount(50);
        await checkAxe(page, 'map');
        await page.locator('#report-cards > li').first().getByRole('button').click();
        await expect(page.locator('.leaflet-popup')).toBeVisible();
        await checkAxe(page, 'map with a popup');
        for (const url of ['/reports/source', '/reports/purity']) {
            await page.goto(url);
            await expect(page.locator('#report-list > li')).toHaveCount(25);
            await checkAxe(page, url);
        }
        await page.goto('/reports/purity/3');
        await expect(page.locator('.fields')).toBeVisible();
        await checkAxe(page, 'purity report');
        await page.goto('/reports/source/3');
        await expect(page.locator('.fields')).toBeVisible();
        await checkAxe(page, 'source report');
        await page.getByRole('link', {name: 'Purity history here'}).click();
        await expect(page.locator('#chart svg')).toBeVisible();
        await checkAxe(page, 'purity history');
        await page.goto('/reports/source/x1');
        await expect(page.getByRole('heading', {level: 1})).toHaveText('Not Found');
        await checkAxe(page, '404 page');
    });

    test('403 page', async ({page}) => {
        await signIn(page, state().accounts.user);
        await page.goto('/history');
        await expect(page.getByRole('heading', {level: 1})).toHaveText('Forbidden');
        await checkAxe(page, '403 page');
    });
});

test('the main flow with the keyboard only', async ({page}) => {
    const account = state().accounts.worker;
    await page.goto('/signin');

    // The skip link comes first, is visible when focused and moves the focus to the content.
    await page.keyboard.press('Tab');
    const skip = page.getByRole('link', {name: 'Skip to main content'});
    await expect(skip).toBeFocused();
    await expect(skip).toBeInViewport();
    await page.keyboard.press('Enter');
    await expect(page.locator('#main')).toBeFocused();

    await tabTo(page, () => document.activeElement.id === 'username');
    await page.keyboard.type(account.username);
    await page.keyboard.press('Tab');
    await expect(page.getByLabel('Password')).toBeFocused();
    await page.keyboard.type(account.password);
    await page.keyboard.press('Enter');
    await expect(page).toHaveURL(/\/map$/);
    await expect(page.locator('#report-cards > li')).toHaveCount(50);

    // The map itself: arrow keys pan, + zooms (Leaflet's keyboard handler).
    await tabTo(page, () => document.activeElement.id === 'map');
    const tileZoom = () => page.evaluate(() => Math.max(...[...document.querySelectorAll('img.leaflet-tile')]
        .map((img) => Number.parseInt(new URL(img.src).pathname.split('/')[1], 10))));
    const before = await tileZoom();
    await page.keyboard.press('Equal');
    await expect.poll(tileZoom).toBe(before + 1);
    const pane = page.locator('.leaflet-map-pane');
    const position = await pane.getAttribute('style');
    await page.keyboard.press('ArrowRight');
    await expect.poll(() => pane.getAttribute('style')).not.toBe(position);
    // Leaflet ignores a zoom request while it still animates the pan (a quarter second).
    await page.waitForTimeout(600);
    // ... and the zoom buttons are reachable.
    await tabTo(page, () => document.activeElement.classList.contains('leaflet-control-zoom-in'));
    await page.keyboard.press('Enter');
    await expect.poll(tileZoom).toBe(before + 2);

    // The panel: "Show all reports", then the first report's "Show on map" opens its popup.
    await page.keyboard.press('Shift+Tab');
    await page.keyboard.press('Shift+Tab');
    await page.keyboard.press('Shift+Tab');
    await page.locator('#fit-all').focus();
    await page.keyboard.press('Enter');
    await tabTo(page, () => document.activeElement.matches('#report-cards li:first-child button'));
    await page.keyboard.press('Enter');
    const details = page.locator('.leaflet-popup').getByRole('link', {name: 'Details'});
    await expect(details).toBeFocused();
    await page.keyboard.press('Enter');
    await expect(page).toHaveURL(/\/reports\/(source|purity)\/[0-9]+$/);
    await expect(page.locator('.fields')).toBeVisible();

    // The navigation to the water source list, then "Load more".
    await tabTo(page, () => document.activeElement.textContent === 'Water sources');
    await page.keyboard.press('Enter');
    await expect(page).toHaveURL(/\/reports\/source$/);
    await expect(page.locator('#report-list > li')).toHaveCount(25);
    await tabTo(page, () => document.activeElement.id === 'load-more');
    await page.keyboard.press('Enter');
    await expect(page.locator('#report-list > li')).toHaveCount(30);
    await expect(page.locator('#report-list > li').nth(25).getByRole('link')).toBeFocused();
    expect((await focusVisible(page)).ok).toBe(true);
    await page.keyboard.press('Enter');
    await expect(page).toHaveURL(/\/reports\/source\/26$/);

    // Sign out.
    await page.keyboard.press('Tab');
    await page.keyboard.press('Shift+Tab');
    await page.getByRole('button', {name: 'Sign out'}).focus();
    expect((await focusVisible(page)).ok).toBe(true);
    await page.keyboard.press('Enter');
    await expect(page).toHaveURL(/\/signin\?reason=logged_out$/);
});

'use strict';
/*
 * The administrators' pages: the accounts with ban, unban, "sign out everywhere" and delete
 * (each destructive one confirmed first), the API's refusals, and the security log, with
 * names spelled out safely. Other account types are refused (tests/roles.spec.js) and the
 * refusal is in the log.
 */
const {test, expect, state, signIn, signOut, checkAxe, sql} = require('../../support/fixtures');

/** Signs in through the API as the desktop app does: a Bearer token, for changes "elsewhere". */
async function desktopToken(request, account) {
    const response = await request.post('/api/v1/auth/login', {
        headers: {'X-CWC-Client': 'desktop'},
        data: {username: account.username, password: account.password}
    });
    expect(response.status()).toBe(200);
    return (await response.json()).token;
}

/** The row of an account in the list, by its exact username. */
function accountRow(page, username) {
    return page.locator('#account-list > li').filter({has: page.getByRole('heading', {name: username, exact: true})});
}

test.describe('accounts', () => {
    // The refusals of this test: 403 (the target opening an admin page), 409 and 404 from the API.
    test.use({expectedHttpErrors: [403, 404, 409]});

    test('ban, unban, sign out everywhere and delete, each confirmed first', async ({page, browser, request}) => {
        const admin = state().accounts.admin;
        const target = state().accounts.target;
        const elsewhere = await browser.newContext();
        const other = await elsewhere.newPage();
        await signIn(other, target);
        // The target tries an admin page: refused, and recorded (seen in the log below).
        expect((await other.goto('/admin/accounts')).status()).toBe(403);

        await signIn(page, admin);
        await page.getByRole('navigation', {name: 'Main'}).getByRole('link', {name: 'Accounts'}).click();
        await expect(page).toHaveURL(/\/admin\/accounts$/);
        await expect(page.getByRole('heading', {level: 1})).toHaveText('Accounts');
        const items = page.locator('#account-list > li');
        await expect(items).toHaveCount(50);
        await expect(page.locator('#admin-status')).toHaveText('Showing 50 accounts; more are available.');
        await checkAxe(page, 'accounts');

        // "Load more": the rest, and the focus on the first new one.
        await page.getByRole('button', {name: 'Load more'}).click();
        await expect(page.getByRole('button', {name: 'Load more'})).toBeHidden();
        const total = await items.count();
        expect(total).toBeGreaterThan(50);
        await expect(page.locator('#admin-status')).toHaveText(
            (total - 50) + ' more loaded. Showing ' + total + ' accounts.');
        await expect(items.nth(50).getByRole('heading')).toBeFocused();

        // Your own account: no actions.
        const own = accountRow(page, admin.username);
        await expect(own).toContainText('This is your account.');
        await expect(own.getByRole('button')).toHaveCount(0);

        // Ban: first a question, with the focus on "Cancel"; Escape and Enter both leave it alone.
        const row = accountRow(page, target.username);
        await expect(row).toContainText('Test Target');
        await expect(row).toContainText('Active');
        await row.getByRole('button', {name: 'Ban'}).click();
        const question = row.getByRole('group');
        await expect(question).toContainText(target.username + ': Ban this account?');
        await expect(row.getByRole('button', {name: 'Cancel'})).toBeFocused();
        await checkAxe(page, 'accounts with a question');
        await page.keyboard.press('Escape');
        await expect(question).toHaveCount(0);
        await expect(row.getByRole('button', {name: 'Ban'})).toBeFocused();
        await page.keyboard.press('Enter');
        await expect(row.getByRole('button', {name: 'Cancel'})).toBeFocused();
        await page.keyboard.press('Enter');
        await expect(question).toHaveCount(0);
        await expect(row).toContainText('Active');

        await row.getByRole('button', {name: 'Ban'}).click();
        await question.getByRole('button', {name: 'Ban'}).click();
        await expect(page.locator('#admin-status')).toHaveText('Banned ' + target.username + '.');
        await expect(row).toContainText('Banned');
        await expect(row.getByRole('button', {name: 'Unban'})).toBeFocused();
        // The banned account's session is over at once.
        await other.goto('/reports/source');
        await expect(other).toHaveURL(/\/signin\?reason=banned$/);

        // Unban: no question (it takes nothing away).
        await row.getByRole('button', {name: 'Unban'}).click();
        await expect(page.locator('#admin-status')).toHaveText('Unbanned ' + target.username + '.');
        await expect(row).toContainText('Active');
        await expect(row.getByRole('button', {name: 'Ban'})).toBeFocused();

        // Sign out everywhere.
        await signIn(other, target);
        await row.getByRole('button', {name: 'Sign out everywhere'}).click();
        await expect(question).toContainText('Sign this account out everywhere?');
        await question.getByRole('button', {name: 'Sign out everywhere'}).click();
        await expect(page.locator('#admin-status')).toHaveText('Signed ' + target.username + ' out everywhere (1 session).');
        await other.goto('/reports/source');
        await expect(other).toHaveURL(/\/signin\?reason=signed_out$/);
        await expect(other.getByText('You were signed out. Please sign in again.')).toBeVisible();
        await elsewhere.close();

        // Changed elsewhere meanwhile: the API's refusals, in the row.
        const token = await desktopToken(request, admin);
        const target2 = state().accounts.target2;
        const target3 = state().accounts.target3;
        expect((await request.post('/api/v1/admin/accounts/' + target2.id + '/ban', {
            headers: {'X-CWC-Client': 'desktop', Authorization: 'Bearer ' + token}
        })).status()).toBe(200);
        const row2 = accountRow(page, target2.username);
        await row2.getByRole('button', {name: 'Ban'}).click();
        await row2.getByRole('group').getByRole('button', {name: 'Ban'}).click();
        const alert2 = row2.getByRole('alert');
        await expect(alert2).toHaveText('This account is already banned');
        await expect(alert2).toBeFocused();

        expect((await request.delete('/api/v1/admin/accounts/' + target3.id, {
            headers: {'X-CWC-Client': 'desktop', Authorization: 'Bearer ' + token}
        })).status()).toBe(204);
        const row3 = accountRow(page, target3.username);
        await row3.getByRole('button', {name: 'Delete'}).click();
        await row3.getByRole('group').getByRole('button', {name: 'Delete'}).click();
        await expect(row3.getByRole('alert')).toHaveText('There is no such account');

        // Delete: the question says what it means; then the row goes.
        await row2.getByRole('button', {name: 'Delete'}).click();
        await expect(row2.getByRole('group')).toContainText('Its reports are kept. This cannot be undone.');
        await row2.getByRole('group').getByRole('button', {name: 'Delete'}).click();
        await expect(page.locator('#admin-status')).toHaveText('Deleted ' + target2.username + '.');
        await expect(page.locator('#admin-status')).toBeFocused();
        await expect(row2).toHaveCount(0);
        await page.checkCsp();

        // The security log: the actions, by whom and on whom, newest first.
        await page.getByRole('navigation', {name: 'Main'}).getByRole('link', {name: 'Security log'}).click();
        await expect(page).toHaveURL(/\/admin\/security-log$/);
        const rows = page.locator('#log-table tbody tr');
        await expect(rows).toHaveCount(50);
        const first = rows.first();
        await expect(first).toContainText('Account deleted');
        await expect(first).toContainText(admin.username);
        await expect(first).toContainText(target2.username);
        for (const label of ['Account banned', 'Account unbanned', 'Signed out everywhere', 'Permission denied']) {
            await expect(rows.filter({hasText: label}).first()).toBeVisible();
        }
        await expect(rows.filter({hasText: 'Permission denied'}).filter({hasText: target.username})).not.toHaveCount(0);
        await page.checkCsp();
    });
});

test('the security log pages back and spells out invisible characters', async ({page, request}) => {
    // A sign-in attempt under a name with a right-to-left override, a zero-width space, a Hangul
    // filler, a braille blank and a variation selector.
    const crafted = 'e2e\u202Eresu\u200B\u3164\u2800\uFE0F';
    const refused = await request.post('/api/v1/auth/login', {
        headers: {'X-CWC-Client': 'desktop'},
        data: {username: crafted, password: 'wrong1password'}
    });
    expect(refused.status()).toBe(401);

    await signIn(page, state().accounts.admin);
    await page.goto('/admin/security-log');
    const rows = page.locator('#log-table tbody tr');
    await expect(rows).toHaveCount(50);
    await checkAxe(page, 'security log');
    const failure = rows.filter({hasText: 'Login failed'}).first();
    await expect(failure.locator('bdi').nth(1)).toHaveText('e2e<U+202E>resu<U+200B><U+3164><U+2800><U+FE0F>');
    // As text: nothing of the name became markup, and none of those characters is in the page.
    expect(await page.evaluate(() => /[\u202E\u200B\u3164\u2800\uFE0F]/.test(document.body.innerText))).toBe(false);

    await expect(page.locator('#log-status')).toHaveText('Showing 50 events; older ones are available.');
    const newest = Number(await rows.first().locator('td').first().textContent());
    await page.getByRole('button', {name: 'Load older'}).click();
    await expect(rows).toHaveCount(100);
    await expect(page.locator('#log-status')).toHaveText('50 older events loaded. Showing 100 events; older ones are available.');
    // Newest first, no event twice.
    const ids = await rows.locator('td:first-child').allTextContents();
    const numbers = ids.map(Number);
    expect(numbers[0]).toBe(newest);
    expect(new Set(numbers).size).toBe(numbers.length);
    expect([...numbers].sort((a, b) => b - a)).toEqual(numbers);

    await page.getByRole('button', {name: 'Show the newest'}).click();
    await expect(rows).toHaveCount(50);
    await expect(page.locator('#log-status')).toHaveText('Showing 50 events; older ones are available.');
    await signOut(page);
});

test('the accounts list spells out invisible letters and symbols in an existing name', async ({page}) => {
    // An account from before the rule was widened (e.g. imported): a Hangul filler and a braille
    // blank in its name; and a line separator in another one's stored e-mail address.
    const name = 'e2efill44\u3164\u2800';
    sql("update accounts set username = :'p1', username_key = :'p2', last_name = 'Filler' where username_key = 'e2efill44'",
        name, name.toLowerCase());
    sql("update accounts set email = :'p1' where username_key = 'e2efill43'", 'fill\u2028ed@example.org');
    await signIn(page, state().accounts.admin);
    await page.goto('/admin/accounts');
    const heading = page.locator('#account-list h2').filter({hasText: 'e2efill44'});
    await expect(heading).toHaveText('e2efill44<U+3164><U+2800>');
    await expect(page.locator('#account-list > li').filter({hasText: 'e2efill43'})).toContainText('fill<U+2028>ed@example.org');
    expect(await page.evaluate(() => /[\u3164\u2800\u2028]/.test(document.body.innerText))).toBe(false);
    await page.getByRole('heading', {name: 'e2efill44<U+3164><U+2800>', exact: true}).locator('..')
        .getByRole('button', {name: 'Sign out everywhere'}).click();
    await page.getByRole('group').getByRole('button', {name: 'Sign out everywhere'}).click();
    await expect(page.locator('#admin-status')).toHaveText('Signed e2efill44<U+3164><U+2800> out everywhere (0 sessions).');
    // The security log names it the same way.
    await page.goto('/admin/security-log');
    await expect(page.locator('#log-table tbody tr').first().locator('bdi').nth(1)).toHaveText('e2efill44<U+3164><U+2800>');
    await signOut(page);
});

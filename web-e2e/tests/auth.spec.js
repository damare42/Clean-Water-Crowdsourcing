'use strict';
/*
 * Signing in, registering and the reasons the sign-in page gives: the API's messages for a
 * wrong password, the lockout, a banned account; and why a session ended (banned while
 * signed in, expired), both on a page load and on an API call from a page.
 */
const {test, expect, state, signIn, signOut, sql} = require('../support/fixtures');

async function attempt(page, username, password) {
    await page.getByLabel('Username').fill(username);
    await page.getByLabel('Password').fill(password);
    await page.getByRole('button', {name: 'Sign in'}).click();
}

async function api(method, path, token) {
    const response = await fetch('http://localhost:' + (process.env.CWC_E2E_PORT || '8095') + path, {
        method, headers: {'X-CWC-Client': 'desktop', Authorization: 'Bearer ' + token, Accept: 'application/json'}
    });
    expect(response.status, method + ' ' + path).toBeLessThan(300);
}

test.describe('refused sign-ins', () => {
    // The refused logins answer 401 (the browser logs their status).
    test.use({expectedHttpErrors: [401]});

    test('a wrong password, then the lockout after five failures', async ({page}) => {
        const account = state().accounts.locked;
        await page.goto('/signin');
        await attempt(page, account.username, 'wrong1password');
        const error = page.getByRole('alert');
        await expect(error).toHaveText('Invalid log in. Please try again');
        await expect(page.getByLabel('Password')).toBeFocused();
        await expect(page.getByLabel('Password')).toHaveValue('');
        await attempt(page, 'nobody' + Date.now(), 'wrong1password');
        await expect(error).toHaveText('Invalid log in. Please try again', {timeout: 5000});
        for (let i = 0; i < 4; i++) {
            await attempt(page, account.username, 'wrong1password');
            await expect(page.getByRole('button', {name: 'Sign in'})).toBeEnabled();
        }
        // Five failures lock the username for 15 minutes; even the right password is refused.
        await attempt(page, account.username, account.password);
        await expect(error).toHaveText(/^Too many failed log-ins\. Please try again in 1[45] minutes\.$/);
        await expect(page).toHaveURL(/\/signin$/);
    });

    test('a banned account: signed out at once, and refused at sign-in', async ({page}) => {
        const account = state().accounts.banned;
        await signIn(page, account);
        await page.goto('/reports/source');
        await expect(page.locator('#report-list > li')).toHaveCount(25);

        await api('POST', '/api/v1/admin/accounts/' + account.id + '/ban', state().adminToken);
        // The next request of the page (Load more) gets 401 with the reason: to the sign-in page.
        await page.getByRole('button', {name: 'Load more'}).click();
        await expect(page).toHaveURL(/\/signin\?reason=banned$/);
        await expect(page.getByRole('alert')).toHaveText('This account is banned. Please contact an administrator.');

        await attempt(page, account.username, account.password);
        await expect(page.locator('#form-error')).toHaveText('This account is banned. Please contact an administrator.');
        await expect(page).toHaveURL(/\/signin\?reason=banned$/);
    });
});

test.describe('an ended session', () => {
    // The page's API call with the expired session answers 401.
    test.use({expectedHttpErrors: [401]});

    test('an expired session: the page says so', async ({page}) => {
        const account = state().accounts.expiring;
        await signIn(page, account);
        await expect(page.locator('#report-cards > li')).toHaveCount(50);
        // 31 minutes without a request: past the web idle limit of 30 minutes.
        const ended = sql(`update sessions set created_at = now() - interval '31 minutes',
            last_seen_at = now() - interval '31 minutes'
            where account_id = (select id from accounts where username = :'p1' and deleted_at is null)
            returning id`, account.username);
        expect(ended.split('\n').filter(Boolean).length).toBeGreaterThan(0);
        await page.goto('/reports/purity');
        await expect(page).toHaveURL(/\/signin\?reason=expired$/);
        await expect(page.getByRole('status')).toHaveText('Your session has ended. Please sign in again.');

        // The same from an API call of an open page.
        await signIn(page, account);
        await page.goto('/reports/source');
        await expect(page.locator('#report-list > li')).toHaveCount(25);
        sql(`update sessions set created_at = now() - interval '31 minutes', last_seen_at = now() - interval '31 minutes'
            where account_id = (select id from accounts where username = :'p1' and deleted_at is null)`, account.username);
        await page.getByRole('button', {name: 'Load more'}).click();
        await expect(page).toHaveURL(/\/signin\?reason=expired$/);
    });
});

test('registration signs the new account in', async ({page}) => {
    const username = 'e2enew' + Date.now().toString(36);
    await page.goto('/signin');
    await page.getByRole('link', {name: 'Register'}).click();
    await expect(page).toHaveURL(/\/register$/);
    await page.getByLabel('Username').fill(username);
    await page.getByLabel('Account type').selectOption('Worker');
    await page.getByLabel('First name').fill('Wanda');
    await page.getByLabel('Last name').fill('Worker');
    await page.getByLabel('Email').fill(username + '@example.org');
    await page.getByLabel('Password', {exact: true}).fill('secret123');
    await page.getByLabel('Confirm password').fill('secret124');
    await page.getByRole('button', {name: 'Register'}).click();
    await expect(page.getByRole('alert')).toHaveText('Password confirmation does not match your password');
    await expect(page.getByLabel('Confirm password')).toBeFocused();
    await page.getByLabel('Confirm password').fill('secret123');
    await page.getByRole('button', {name: 'Register'}).click();
    await expect(page).toHaveURL(/\/map$/);
    await expect(page.locator('.account-name')).toContainText(username);
    await expect(page.getByRole('navigation', {name: 'Main'}).getByRole('link', {name: 'Purity reports'})).toBeVisible();
    // Signed in: the sign-in and registration pages lead to the map.
    await page.goto('/signin');
    await expect(page).toHaveURL(/\/map$/);
    await signOut(page);
});

test.describe('registration refused by the API', () => {
    test.use({expectedHttpErrors: [400, 409]});

    test('shows the API message', async ({page}) => {
        await page.goto('/register');
        await page.getByLabel('Username').fill(state().accounts.user.username);
        await page.getByLabel('First name').fill('Some');
        await page.getByLabel('Last name').fill('One');
        await page.getByLabel('Email').fill('some@example.org');
        await page.getByLabel('Password', {exact: true}).fill('secret123');
        await page.getByLabel('Confirm password').fill('secret123');
        await page.getByRole('button', {name: 'Register'}).click();
        await expect(page.getByRole('alert')).toHaveText('Username is already taken');
        await page.getByLabel('Username').fill('someone' + Date.now().toString(36));
        await page.getByLabel('First name').fill('S0me');
        await page.getByRole('button', {name: 'Register'}).click();
        await expect(page.getByRole('alert')).toHaveText('Name fields are required and are restricted to letters only');
        await expect(page).toHaveURL(/\/register$/);
    });
});

test('the sign-in page only shows known reasons', async ({page}) => {
    await page.goto('/signin?reason=%3Cscript%3Ealert(1)%3C/script%3E');
    await expect(page.locator('#notice')).toHaveCount(0);
    await expect(page.locator('body')).not.toContainText('<script>');
    await page.goto('/signin?reason=password_changed');
    await expect(page.getByRole('status')).toHaveText('The password was changed. Please sign in again with the new password.');
});

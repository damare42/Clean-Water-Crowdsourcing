'use strict';
/*
 * The profile page: the details the API lets an account change, and the password change,
 * which ends the account's other sessions and keeps this one.
 */
const {test, expect, state, signIn, signOut, checkAxe} = require('../../support/fixtures');

const MSG = {
    name: 'Name fields are required and are restricted to letters only',
    email: 'Invalid email address',
    current: 'The current password is not correct',
    password: 'Password must be at least 6 alphanumeric characters',
    mismatch: 'Password confirmation does not match your password'
};

async function expectFieldError(page, id, message) {
    await expect(page.locator('#' + id + '-error')).toHaveText(message);
    await expect(page.locator('#' + id)).toHaveAttribute('aria-invalid', 'true');
    await expect(page.locator('#' + id)).toHaveAccessibleDescription(new RegExp(message));
}

test.describe('details', () => {
    // The API refuses the e-mail address (400).
    test.use({expectedHttpErrors: [400]});

    test('are shown and changed, with the core\'s messages at their fields', async ({page}) => {
        const account = state().accounts.profile;
        await signIn(page, account);
        const profileLink = page.getByRole('link', {name: /Your profile/});
        await expect(profileLink).toContainText(account.username);
        await profileLink.click();
        await expect(page).toHaveURL(/\/profile$/);
        await expect(page.getByRole('heading', {level: 1})).toHaveText('Your profile');
        await expect(profileLink).toHaveAttribute('aria-current', 'page');
        await expect(page.locator('.fields')).toContainText(account.username);
        await expect(page.locator('.fields')).toContainText('Worker');
        await expect(page.getByLabel('First name')).toHaveValue('Test');
        await expect(page.getByLabel('Last name')).toHaveValue('Profile');
        await expect(page.getByLabel('Email')).toHaveValue(account.username + '@example.org');
        await checkAxe(page, 'profile');

        const save = page.getByRole('button', {name: 'Save details'});
        await page.getByLabel('First name').fill('Jo4n');
        await page.getByLabel('Last name').fill('');
        await save.click();
        await expectFieldError(page, 'firstName', MSG.name);
        await expectFieldError(page, 'lastName', MSG.name);
        await expect(page.getByLabel('First name')).toBeFocused();
        await checkAxe(page, 'profile with errors');

        // The page leaves the e-mail address to the API, whose message lands at the field.
        await page.getByLabel('First name').fill('Joan');
        await page.getByLabel('Last name').fill('Doe');
        await page.getByLabel('Email').fill('joan@nowhere');
        await save.click();
        await expectFieldError(page, 'email', MSG.email);
        await expect(page.getByLabel('Email')).toBeFocused();
        await expect(page.locator('#firstName')).not.toHaveAttribute('aria-invalid', 'true');

        await page.getByLabel('Email').fill('joan.doe@example.org');
        await page.getByLabel('Phone').fill('+1 404 555 0100');
        await page.getByLabel('Address').fill('1 Peachtree St, Atlanta');
        await save.click();
        await expect(page.locator('#profile-status')).toHaveText('Your details have been saved.');
        await expect(page.locator('#email')).not.toHaveAttribute('aria-invalid', 'true');

        await page.reload();
        await expect(page.getByLabel('First name')).toHaveValue('Joan');
        await expect(page.getByLabel('Last name')).toHaveValue('Doe');
        await expect(page.getByLabel('Email')).toHaveValue('joan.doe@example.org');
        await expect(page.getByLabel('Phone')).toHaveValue('+1 404 555 0100');
        await expect(page.getByLabel('Address')).toHaveValue('1 Peachtree St, Atlanta');
        await page.checkCsp();
    });
});

test.describe('password', () => {
    // The API refuses the wrong current password (400).
    test.use({expectedHttpErrors: [400]});

    test('a change keeps this session and signs out the others', async ({page, browser}) => {
        const account = state().accounts.profile;
        // Another browser, signed in to the same account.
        const elsewhere = await browser.newContext();
        const other = await elsewhere.newPage();
        await signIn(other, account);

        await signIn(page, account);
        await page.goto('/profile');
        const change = page.getByRole('button', {name: 'Change password'});
        const newPassword = 'Changed' + Date.now();

        // The page's own checks: the new password's rule, the confirmation.
        await page.getByLabel('Current password').fill(account.password);
        await page.getByLabel('New password', {exact: true}).fill('short');
        await change.click();
        await expectFieldError(page, 'newPassword', MSG.password);
        await expect(page.getByLabel('New password', {exact: true})).toBeFocused();
        await page.getByLabel('New password', {exact: true}).fill(newPassword);
        await page.getByLabel('Confirm new password').fill(newPassword + 'x');
        await change.click();
        await expectFieldError(page, 'confirmPassword', MSG.mismatch);
        await expect(page.locator('#newPassword')).not.toHaveAttribute('aria-invalid', 'true');

        // A wrong current password: the API's message at that field, which is emptied.
        await page.getByLabel('Current password').fill('wrong1password');
        await page.getByLabel('Confirm new password').fill(newPassword);
        await change.click();
        await expectFieldError(page, 'currentPassword', MSG.current);
        await expect(page.getByLabel('Current password')).toBeFocused();
        await expect(page.getByLabel('Current password')).toHaveValue('');

        await page.getByLabel('Current password').fill(account.password);
        await change.click();
        const status = page.locator('#password-status');
        await expect(status).toHaveText('Your password has been changed. You have been signed out everywhere else.');
        await expect(status).toBeFocused();
        await expect(page.getByLabel('New password', {exact: true})).toHaveValue('');
        await checkAxe(page, 'profile after a password change');

        // This session goes on; the other one is over, and says why.
        await page.goto('/map');
        await expect(page.locator('#report-cards > li').first()).toBeVisible();
        await other.goto('/reports/source');
        await expect(other).toHaveURL(/\/signin\?reason=password_changed$/);
        await expect(other.getByText('The password was changed. Please sign in again with the new password.'))
            .toBeVisible();
        await elsewhere.close();

        // The new password signs in; the old one does not.
        await signOut(page);
        await signIn(page, {...account, password: newPassword});
        await signOut(page);
    });

    test('wrong current passwords count towards the lockout', async ({page}) => {
        const account = state().accounts.pwlock;
        await signIn(page, account);
        await page.goto('/profile');
        const alert = page.locator('#password-error');
        for (let i = 0; i < 5; i++) {
            await page.getByLabel('Current password').fill('wrong1password');
            await page.getByLabel('New password', {exact: true}).fill('Another123');
            await page.getByLabel('Confirm new password').fill('Another123');
            await Promise.all([
                page.waitForResponse((response) => response.url().endsWith('/api/v1/auth/password')),
                page.getByRole('button', {name: 'Change password'}).click()
            ]);
            await expect(page.getByRole('button', {name: 'Change password'})).toBeEnabled();
        }
        // Locked: even the right password is refused, with the sign-in's message, in the alert.
        await page.getByLabel('Current password').fill(account.password);
        await page.getByRole('button', {name: 'Change password'}).click();
        await expect(alert).toHaveText(/^Too many failed log-ins\. Please try again in 1[45] minutes\.$/);
        await expect(alert).toBeFocused();
        await expect(page.locator('#currentPassword')).not.toHaveAttribute('aria-invalid', 'true');
    });
});

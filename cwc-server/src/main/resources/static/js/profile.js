/*
 * The profile page: the account's details (GET /api/v1/auth/me, PATCH /api/v1/me) and its password
 * (POST /api/v1/auth/password, which signs out the account's other sessions).
 *
 * The page checks what it can with the core's rules and messages (names: letters only; the
 * new password: at least 6 letters and digits; the confirmation); the API checks everything
 * again (the e-mail address, the current password, the lockout, the rate limit) and its
 * refusals are shown at the field they are about, any other in the form's alert.
 */
import './layout.js';
import {api} from './api.js';
import {say} from './dom.js';
import {clearErrors, showApiError, showErrors} from './forms.js';

const NAME = /^[A-Za-z]+$/;
const PASSWORD = /^[A-Za-z0-9]{6,}$/;
const DETAILS = ['firstName', 'lastName', 'email', 'phone', 'address'];

const field = (id) => document.getElementById(id);

// --- Details ----------------------------------------------------------------------------

const profileForm = field('profile-form');
const profileStatus = field('profile-status');
const profileError = field('profile-error');

function fill(account) {
    DETAILS.forEach((name) => {
        field(name).value = typeof account[name] === 'string' ? account[name] : '';
    });
}

(async () => {
    try {
        fill(await api('/api/v1/auth/me'));
        profileForm.hidden = false;
        say(profileStatus, '');
    } catch (e) {
        say(profileStatus, e.message);
    }
})();

profileForm.addEventListener('submit', async (event) => {
    event.preventDefault();
    clearErrors(profileForm, profileError);
    say(profileStatus, '');
    const body = {};
    DETAILS.forEach((name) => {
        body[name] = field(name).value.trim();
    });
    const errors = ['firstName', 'lastName']
        .filter((name) => !NAME.test(body[name]))
        .map((name) => ({input: field(name), message: field(name).dataset.invalid}));
    if (showErrors(errors)) {
        return;
    }
    const button = profileForm.querySelector('button[type="submit"]');
    button.disabled = true;
    try {
        fill(await api('/api/v1/me', {method: 'PATCH', body}));
        say(profileStatus, 'Your details have been saved.');
    } catch (e) {
        showApiError(profileForm, profileError, e.message);
        if (!profileForm.querySelector('[aria-invalid="true"]')) {
            profileError.focus();
        }
    }
    button.disabled = false;
});

// --- Password ---------------------------------------------------------------------------

const passwordForm = field('password-form');
const passwordError = field('password-error');
const passwordStatus = field('password-status');
const current = field('currentPassword');
const fresh = field('newPassword');
const confirm = field('confirmPassword');

passwordForm.addEventListener('submit', async (event) => {
    event.preventDefault();
    clearErrors(passwordForm, passwordError);
    say(passwordStatus, '');
    passwordStatus.hidden = true;
    const errors = [];
    if (!current.value) {
        errors.push({input: current, message: current.dataset.invalid});
    }
    if (!PASSWORD.test(fresh.value)) {
        errors.push({input: fresh, message: fresh.dataset.invalid});
    } else if (confirm.value !== fresh.value) {
        errors.push({input: confirm, message: confirm.dataset.invalid});
    }
    if (showErrors(errors)) {
        return;
    }
    const button = passwordForm.querySelector('button[type="submit"]');
    button.disabled = true;
    try {
        await api('/api/v1/auth/password', {
            method: 'POST',
            body: {currentPassword: current.value, newPassword: fresh.value}
        });
        passwordForm.reset();
        say(passwordStatus, 'Your password has been changed. You have been signed out everywhere else.');
        passwordStatus.hidden = false;
        passwordStatus.focus();
    } catch (e) {
        showApiError(passwordForm, passwordError, e.message);
        if (passwordForm.querySelector('[aria-invalid="true"]')) {
            // A wrong current password: type it again.
            current.value = '';
        } else {
            passwordError.focus();
        }
    }
    button.disabled = false;
});

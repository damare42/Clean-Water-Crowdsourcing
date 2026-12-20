/*
 * The registration page: POST /api/v1/auth/register (JSON, with the CSRF token); the new
 * account is signed in at once. The API checks everything; the page only compares the two
 * passwords (the API takes one) and shows the API's message as text.
 */
import {api} from './api.js';
import {say} from './dom.js';

const form = document.getElementById('register-form');
const error = document.getElementById('form-error');
const field = (id) => document.getElementById(id);

form.addEventListener('submit', async (event) => {
    event.preventDefault();
    say(error, '');
    if (field('password').value !== field('confirm').value) {
        // The core's message (model.Validation.MSG_PASSWORD_MISMATCH).
        say(error, 'Password confirmation does not match your password');
        field('confirm').focus();
        return;
    }
    const button = form.querySelector('button[type="submit"]');
    button.disabled = true;
    try {
        await api('/api/v1/auth/register', {
            method: 'POST',
            body: {
                username: field('username').value.trim(),
                accountType: field('accountType').value,
                firstName: field('firstName').value.trim(),
                lastName: field('lastName').value.trim(),
                email: field('email').value.trim(),
                password: field('password').value
            },
            onUnauthorized: 'throw'
        });
        window.location.assign('/map');
    } catch (e) {
        say(error, e.message);
        button.disabled = false;
    }
});

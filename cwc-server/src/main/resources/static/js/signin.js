/*
 * The sign-in page: POST /api/v1/auth/login (JSON, with the CSRF token), then to the map.
 * Refusals show the API's message as text: wrong username or password, the lockout after
 * repeated failures, a banned account, the rate limit.
 */
import {api} from './api.js';
import {say} from './dom.js';

const form = document.getElementById('signin-form');
const error = document.getElementById('form-error');
const username = document.getElementById('username');
const password = document.getElementById('password');

form.addEventListener('submit', async (event) => {
    event.preventDefault();
    say(error, '');
    if (!username.value.trim() || !password.value) {
        say(error, 'Please enter your username and password.');
        (username.value.trim() ? password : username).focus();
        return;
    }
    const button = form.querySelector('button[type="submit"]');
    button.disabled = true;
    try {
        await api('/api/v1/auth/login', {
            method: 'POST',
            body: {username: username.value.trim(), password: password.value},
            onUnauthorized: 'throw'
        });
        window.location.assign('/map');
    } catch (e) {
        password.value = '';
        say(error, e.message);
        password.focus();
        button.disabled = false;
    }
});

/*
 * The header of every signed-in page: signing out (POST /api/v1/auth/logout with the CSRF
 * token), then to the sign-in page.
 */
import {api} from './api.js';

const signOut = document.getElementById('sign-out');
if (signOut) {
    signOut.addEventListener('click', async () => {
        signOut.disabled = true;
        try {
            await api('/api/v1/auth/logout', {method: 'POST', onUnauthorized: 'throw'});
        } catch {
            // Signed out already (e.g. the session expired): the sign-in page is right anyway.
        }
        window.location.assign('/signin?reason=logged_out');
    });
}

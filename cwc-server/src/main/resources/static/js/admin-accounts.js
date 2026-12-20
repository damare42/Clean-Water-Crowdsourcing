/*
 * The accounts, for administrators: pages of 50 from /api/v1/admin/accounts (keyset paging,
 * "Load more"), and per account the API's actions: ban or unban (POST .../ban, .../unban),
 * "sign out everywhere" (POST .../sessions/revoke) and delete (DELETE, a soft delete).
 *
 * - Ban, "sign out everywhere" and delete ask first, in the account's own row: the question
 *   gets the focus on its "Cancel" button, so Enter alone does nothing harmful; Escape cancels.
 * - The API's refusals (409: banned already, not banned; 404: no such account, e.g. deleted
 *   meanwhile) are shown in the row. Your own account has no actions (the API refuses them).
 * - Usernames and names are text in <bdi>, with invisible characters spelled out (<U+202E>),
 *   as in the desktop app's admin tables.
 */
import './layout.js';
import {api} from './api.js';
import {el, revealInvisible, say} from './dom.js';

const PAGE_SIZE = 50;

const list = document.getElementById('account-list');
const statusLine = document.getElementById('admin-status');
const more = document.getElementById('load-more');
const selfId = list.dataset.self;

let nextAfter = null;
let shown = 0;
let rowCount = 0;

const shownName = (name) => revealInvisible(name ?? '');
const nameNode = (name) => el('bdi', {className: 'username', text: shownName(name)});

/** A message in the status line, with the username isolated from the sentence around it. */
function announce(before, name, after) {
    statusLine.replaceChildren(document.createTextNode(before), nameNode(name), document.createTextNode(after));
}

function typeBadge(type) {
    return el('span', {className: 'badge badge-role', text: String(type)});
}

function statusBadge(banned) {
    return el('span', {className: 'badge ' + (banned ? 'badge-danger' : 'badge-success'), text: banned ? 'Banned' : 'Active'});
}

/** A button of the row. */
function button(text, className, onClick) {
    const node = el('button', {className: 'btn ' + className, text, attrs: {type: 'button'}});
    node.addEventListener('click', onClick);
    return node;
}

/** One account's row: its name, type, status, details, actions and messages. */
function row(account) {
    const n = ++rowCount;
    const headingId = 'account-' + n;
    const item = el('li', {className: 'card admin-item'});
    const heading = el('h2', {className: 'admin-item-name', attrs: {id: headingId, tabindex: '-1'}},
        nameNode(account.username));
    const badges = el('p', {className: 'admin-badges'});
    const details = el('dl', {className: 'fields fields-compact'},
        el('dt', {text: 'Name'}),
        el('dd', {}, el('bdi', {text: shownName(account.firstName) + ' ' + shownName(account.lastName)})),
        el('dt', {text: 'Email'}),
        el('dd', {}, el('bdi', {text: shownName(account.email)})));
    const actions = el('div', {className: 'actions admin-actions'});
    const alert = el('p', {className: 'form-error', attrs: {role: 'alert', tabindex: '-1'}});
    alert.hidden = true;
    item.append(heading, badges, details, actions, alert);

    let current = account;

    function render(focusName) {
        badges.replaceChildren(typeBadge(current.accountType), document.createTextNode(' '), statusBadge(current.banned));
        if (current.id === selfId) {
            badges.append(document.createTextNode(' '), el('span', {className: 'badge', text: 'You'}));
            actions.replaceChildren(el('p', {className: 'muted', text: 'This is your account.'}));
            return;
        }
        const ban = current.banned
            ? button('Unban', '', () => act('unban'))
            : button('Ban', '', () => ask('ban'));
        const revoke = button('Sign out everywhere', '', () => ask('revoke'));
        const remove = button('Delete', 'btn-danger', () => ask('delete'));
        actions.replaceChildren(ban, revoke, remove);
        const focus = {ban, unban: ban, revoke, delete: remove}[focusName];
        focus?.focus();
    }

    const QUESTIONS = {
        ban: {text: 'Ban this account? Its sessions end at once, and it cannot sign in until the ban is lifted.', yes: 'Ban'},
        revoke: {text: 'Sign this account out everywhere? Every session ends; it can sign in again.', yes: 'Sign out everywhere'},
        delete: {text: 'Delete this account? Its personal details and password are erased and the username becomes free. '
            + 'Its reports are kept. This cannot be undone.', yes: 'Delete'}
    };

    /** The confirmation step, in place of the actions. */
    function ask(action) {
        say(alert, '');
        const question = QUESTIONS[action];
        const questionId = headingId + '-question';
        const cancel = button('Cancel', '', () => render(action));
        const yes = button(question.yes, 'btn-danger', () => act(action));
        const panel = el('div', {className: 'confirm', attrs: {role: 'group', 'aria-labelledby': questionId}},
            el('p', {attrs: {id: questionId}}, nameNode(current.username), document.createTextNode(': ' + question.text)),
            el('div', {className: 'actions'}, yes, cancel));
        panel.addEventListener('keydown', (event) => {
            if (event.key === 'Escape') {
                event.preventDefault();
                render(action);
            }
        });
        actions.replaceChildren(panel);
        cancel.focus();
    }

    async function act(action) {
        actions.querySelectorAll('button').forEach((b) => {
            b.disabled = true;
        });
        say(alert, '');
        const base = '/api/v1/admin/accounts/' + encodeURIComponent(current.id);
        const name = current.username;
        try {
            if (action === 'ban' || action === 'unban') {
                current = await api(base + '/' + action, {method: 'POST'});
                render(action === 'ban' ? 'unban' : 'ban');
                announce(action === 'ban' ? 'Banned ' : 'Unbanned ', name, '.');
            } else if (action === 'revoke') {
                const result = await api(base + '/sessions/revoke', {method: 'POST'});
                render('revoke');
                announce('Signed ', name, ' out everywhere (' + result.revoked
                    + (result.revoked === 1 ? ' session).' : ' sessions).'));
            } else {
                await api(base, {method: 'DELETE'});
                item.remove();
                shown--;
                announce('Deleted ', name, '.');
                statusLine.focus();
            }
        } catch (e) {
            render(action);
            say(alert, e.message);
            alert.focus();
        }
    }

    render(null);
    return item;
}

async function load(first) {
    more.disabled = true;
    say(statusLine, 'Loading accounts…');
    try {
        const query = '?limit=' + PAGE_SIZE + (nextAfter === null ? '' : '&after=' + encodeURIComponent(nextAfter));
        const page = await api('/api/v1/admin/accounts' + query);
        const items = page.items.map(row);
        list.append(...items);
        shown += items.length;
        nextAfter = typeof page.nextAfter === 'string' ? page.nextAfter : null;
        more.hidden = nextAfter === null;
        more.disabled = false;
        say(statusLine, (first ? '' : items.length + ' more loaded. ') + 'Showing ' + shown
            + (shown === 1 ? ' account' : ' accounts') + (nextAfter === null ? '.' : '; more are available.'));
        if (!first && items.length > 0) {
            items[0].querySelector('h2').focus();
        }
    } catch (e) {
        say(statusLine, e.message);
        more.disabled = false;
    }
}

more.addEventListener('click', () => load(false));
load(true);

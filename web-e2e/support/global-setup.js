'use strict';
/*
 * Seeds the scratch database through the server, as real clients would:
 * - the administrator with the server's create-admin command (password on stdin);
 * - one account per role and a few for the sign-in tests, registered through the API as the
 *   desktop app does (Bearer tokens, so no browser session is involved);
 * - 30 water source and 30 purity reports around Atlanta, so the lists need "Load more";
 * - enough accounts that the administrators' list needs "Load more" too.
 * The passwords are random for each run and reach the tests through CWC_E2E_STATE.
 */
const crypto = require('node:crypto');
const {spawnSync} = require('node:child_process');

const SOURCE_CONDITIONS = ['Potable', 'Clear', 'Muddy', 'Waste'];
const SOURCE_TYPES = ['Lake', 'River', 'Creek', 'Well', 'Stream', 'Pond', 'Oasis', 'Spout'];
const PURITY_CONDITIONS = ['Safe', 'Treatable', 'Unsafe'];
const REPORTS = 30;
const FILLER_ACCOUNTS = 45;

function password() {
    return 'Pw' + crypto.randomBytes(12).toString('hex');
}

async function call(baseURL, method, path, body, token) {
    const headers = {'Content-Type': 'application/json', Accept: 'application/json', 'X-CWC-Client': 'desktop'};
    if (token) {
        headers.Authorization = 'Bearer ' + token;
    }
    const response = await fetch(baseURL + path, {method, headers, body: body ? JSON.stringify(body) : undefined});
    const text = await response.text();
    if (!response.ok) {
        throw new Error(method + ' ' + path + ' answered ' + response.status + ': ' + text);
    }
    return text ? JSON.parse(text) : null;
}

module.exports = async (config) => {
    const {jar, baseURL, serverEnv} = config.metadata;
    const accounts = {
        admin: {username: 'e2eadmin', type: 'Admin', password: password()},
        user: {username: 'e2euser', type: 'User', password: password()},
        worker: {username: 'e2eworker', type: 'Worker', password: password()},
        manager: {username: 'e2emanager', type: 'Manager', password: password()},
        banned: {username: 'e2ebanned', type: 'User', password: password()},
        locked: {username: 'e2elocked', type: 'User', password: password()},
        expiring: {username: 'e2eexpiring', type: 'Worker', password: password()},
        // Changed by the writing tests (tests/writes): their own accounts.
        profile: {username: 'e2eprofile', type: 'Worker', password: password()},
        pwlock: {username: 'e2epwlock', type: 'User', password: password()},
        target: {username: 'e2etarget', type: 'User', password: password()},
        target2: {username: 'e2etarget2', type: 'Worker', password: password()},
        target3: {username: 'e2etarget3', type: 'User', password: password()}
    };
    // More accounts than one page of the administrators' list (50): "Load more".
    for (let i = 1; i <= FILLER_ACCOUNTS; i++) {
        accounts['filler' + i] = {username: 'e2efill' + String(i).padStart(2, '0'), type: 'User', password: password()};
    }

    const admin = spawnSync('java', ['-jar', jar, 'create-admin', '--id', accounts.admin.username,
        '--email', 'admin@example.org', '--first-name', 'Ada', '--last-name', 'Admin'], {
        input: accounts.admin.password + '\n',
        env: {...process.env, ...serverEnv, CWC_PORT: '0'},
        encoding: 'utf8',
        timeout: 120000
    });
    if (admin.status !== 0) {
        throw new Error('create-admin failed (exit ' + admin.status + '); the database must be empty:\n'
            + admin.stdout + admin.stderr);
    }

    const tokens = {};
    for (const [role, account] of Object.entries(accounts)) {
        if (role === 'admin') {
            const session = await call(baseURL, 'POST', '/api/v1/auth/login',
                {username: account.username, password: account.password});
            tokens[role] = session.token;
            account.id = session.account.id;
            continue;
        }
        // Names are letters only: "filler12" registers as Test Filler.
        const name = role.replace(/[^a-z]/g, '');
        const session = await call(baseURL, 'POST', '/api/v1/auth/register', {
            username: account.username, accountType: account.type, firstName: 'Test',
            lastName: name[0].toUpperCase() + name.slice(1), email: account.username + '@example.org',
            password: account.password
        });
        tokens[role] = session.token;
        account.id = session.account.id;
    }

    for (let i = 0; i < REPORTS; i++) {
        const latitude = 33.75 + ((i % 6) - 2.5) * 0.02;
        const longitude = -84.39 + (Math.floor(i / 6) - 2) * 0.025;
        await call(baseURL, 'POST', '/api/v1/source-reports', {
            latitude, longitude, waterType: SOURCE_TYPES[i % SOURCE_TYPES.length],
            waterCondition: SOURCE_CONDITIONS[i % SOURCE_CONDITIONS.length]
        }, tokens[i % 2 === 0 ? 'user' : 'worker']);
        await call(baseURL, 'POST', '/api/v1/purity-reports', {
            latitude: latitude + 0.01, longitude: longitude + 0.01,
            overallCondition: PURITY_CONDITIONS[i % PURITY_CONDITIONS.length],
            virusPpm: 10 + i, contaminantPpm: 50 + 2 * i
        }, tokens[i % 2 === 0 ? 'worker' : 'manager']);
    }
    // The seeding sessions are not needed any more (the admin's is kept for the ban test).
    for (const role of Object.keys(tokens)) {
        if (role !== 'admin') {
            await call(baseURL, 'POST', '/api/v1/auth/logout', null, tokens[role]);
        }
    }

    process.env.CWC_E2E_STATE = JSON.stringify({accounts, adminToken: tokens.admin, reports: REPORTS});
};

// @ts-check
'use strict';
/*
 * Browser tests of the web client (README, "Web client"): the server jar against a scratch
 * PostgreSQL 16 database, with a local mock tile server instead of a tile provider.
 *
 * Environment:
 *   CWC_E2E_DB_URL                    jdbc:postgresql://host:port/database (an empty database)
 *   CWC_E2E_DB_USER, _PASSWORD        the runtime role the server connects as
 *   CWC_E2E_DB_MIGRATION_USER, _PASSWORD  the schema owner (optional: one role does both)
 *   CWC_E2E_JAR                       the server jar (default: ../cwc-server/target/cwc-server-*.jar)
 *   CWC_E2E_PORT, CWC_E2E_TILES_PORT  ports of the server and the mock tiles (8095, 8096)
 *   CWC_E2E_SCREENSHOTS               where the screenshots go (default: test-results/screenshots)
 *   CWC_E2E_CHROMIUM                  a Chromium binary to use instead of Playwright's own (optional)
 */
const fs = require('node:fs');
const path = require('node:path');
const {defineConfig} = require('@playwright/test');

const port = Number.parseInt(process.env.CWC_E2E_PORT || '8095', 10);
const tilesPort = Number.parseInt(process.env.CWC_E2E_TILES_PORT || '8096', 10);
const baseURL = 'http://localhost:' + port;

function serverJar() {
    if (process.env.CWC_E2E_JAR) {
        return path.resolve(process.env.CWC_E2E_JAR);
    }
    const target = path.resolve(__dirname, '..', 'cwc-server', 'target');
    const jars = fs.existsSync(target)
        ? fs.readdirSync(target).filter((name) => /^cwc-server-.*\.jar$/.test(name) && !name.endsWith('.original'))
        : [];
    if (jars.length !== 1) {
        throw new Error('Build the server jar first (./mvnw -pl cwc-server -am package -DskipTests) or set CWC_E2E_JAR');
    }
    return path.join(target, jars[0]);
}

function required(name) {
    const value = process.env[name];
    if (!value) {
        throw new Error(name + ' is not set (see playwright.config.js)');
    }
    return value;
}

const jar = serverJar();
// The server's log (Playwright empties test-results/ before it starts the servers).
fs.mkdirSync(path.join(__dirname, 'logs'), {recursive: true});

/** The server's settings: the scratch database, the mock tiles, generous limits for the tests. */
const serverEnv = {
    CWC_PORT: String(port),
    CWC_DB_URL: required('CWC_E2E_DB_URL'),
    CWC_DB_USER: required('CWC_E2E_DB_USER'),
    CWC_DB_PASSWORD: required('CWC_E2E_DB_PASSWORD'),
    CWC_DB_MIGRATION_USER: process.env.CWC_E2E_DB_MIGRATION_USER || '',
    CWC_DB_MIGRATION_PASSWORD: process.env.CWC_E2E_DB_MIGRATION_PASSWORD || '',
    CWC_SECRETS_DIR: path.join(__dirname, 'no-secrets'),
    // Production cookie settings: __Host- cookies; browsers accept Secure cookies from localhost.
    CWC_SECURE_COOKIES: 'true',
    CWC_TILE_URL: 'http://127.0.0.1:' + tilesPort + '/{z}/{x}/{y}.png',
    CWC_TILE_ATTRIBUTION: 'Test tiles &copy; <a href="https://example.org/tiles">Example tiles</a>',
    CWC_TILE_MAX_ZOOM: '18',
    // The privacy notice (tests/privacy.spec.js); the name carries markup that must stay text.
    CWC_OPERATOR_NAME: 'Example <b>Water</b> Trust',
    CWC_OPERATOR_CONTACT: 'privacy@example.org',
    CWC_PRIVACY_BACKUP_RETENTION: 'Backups are kept for 14 days, and their off-site copies for 90 days.',
    CWC_PRIVACY_ACCESS_LOG: 'The web server keeps at most 5 log files of 10 MB, oldest deleted first.',
    CWC_PRIVACY_SERVER_LOG: 'The server keeps its log for <em>7</em> days.',
    // Many sign-ins and registrations from one address in a few minutes.
    CWC_RATELIMITS_LOGINPERMINUTE: '1000',
    CWC_RATELIMITS_REGISTERPERHOUR: '1000',
    CWC_RATELIMITS_REPORTSPERMINUTE: '1000'
};

module.exports = defineConfig({
    testDir: './tests',
    // One server and one database: the tests run one after the other.
    workers: 1,
    fullyParallel: false,
    retries: 0,
    timeout: 60000,
    expect: {timeout: 10000},
    forbidOnly: !!process.env.CI,
    reporter: [['list'], ['html', {open: 'never'}]],
    globalSetup: require.resolve('./support/global-setup.js'),
    // The reading tests count the seeded reports; the writing ones (filing, profile, admin
    // actions) change the data, so they run afterwards.
    projects: [
        {name: 'reading', testIgnore: /writes[\\/]/},
        {name: 'writing', testMatch: /writes[\\/].*\.spec\.js$/, dependencies: ['reading']}
    ],
    metadata: {jar, baseURL, serverEnv},
    use: {
        baseURL,
        browserName: 'chromium',
        locale: 'en-US',
        timezoneId: 'America/New_York',
        trace: 'retain-on-failure',
        screenshot: 'only-on-failure',
        launchOptions: process.env.CWC_E2E_CHROMIUM ? {executablePath: process.env.CWC_E2E_CHROMIUM} : {}
    },
    webServer: [
        {
            command: 'node support/tiles-server.js ' + tilesPort,
            url: 'http://127.0.0.1:' + tilesPort + '/stats',
            reuseExistingServer: false,
            timeout: 20000
        },
        {
            command: 'java -jar "' + jar + '" >> logs/server.log 2>&1',
            url: baseURL + '/actuator/health/readiness',
            env: {...process.env, ...serverEnv},
            reuseExistingServer: false,
            timeout: 180000
        }
    ]
});


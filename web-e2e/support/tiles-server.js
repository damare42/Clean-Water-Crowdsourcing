'use strict';
/*
 * A local stand-in for a map tile provider (the tests never reach a real one): every
 * /{z}/{x}/{y}.png is the same 256x256 PNG, a light "land" tile with a lake and a road.
 * GET /stats answers how many tiles were served.
 *
 * Usage: node support/tiles-server.js <port>
 */
const http = require('node:http');
const zlib = require('node:zlib');

const SIZE = 256;

const CRC_TABLE = Array.from({length: 256}, (_, n) => {
    let c = n;
    for (let k = 0; k < 8; k++) {
        c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    }
    return c >>> 0;
});

function crc32(bytes) {
    let c = 0xffffffff;
    for (const b of bytes) {
        c = CRC_TABLE[(c ^ b) & 0xff] ^ (c >>> 8);
    }
    return (c ^ 0xffffffff) >>> 0;
}

function chunk(type, data) {
    const length = Buffer.alloc(4);
    length.writeUInt32BE(data.length);
    const body = Buffer.concat([Buffer.from(type, 'ascii'), data]);
    const crc = Buffer.alloc(4);
    crc.writeUInt32BE(crc32(body));
    return Buffer.concat([length, body, crc]);
}

function tile() {
    const raw = Buffer.alloc((SIZE * 3 + 1) * SIZE);
    for (let y = 0; y < SIZE; y++) {
        const row = y * (SIZE * 3 + 1);
        raw[row] = 0; // filter: none
        for (let x = 0; x < SIZE; x++) {
            let rgb = [0xe8, 0xf0, 0xe0];
            const dx = (x - 180) / 45;
            const dy = (y - 185) / 35;
            if (dx * dx + dy * dy <= 1) {
                rgb = [0xa8, 0xd0, 0xf0];
            }
            if (Math.abs(y - (90 + x * 30 / SIZE)) < 3 || Math.abs(x - (80 + y * 30 / SIZE)) < 3) {
                rgb = [0xff, 0xff, 0xff];
            }
            if (x === 0 || y === 0) {
                rgb = [0xc8, 0xd0, 0xc0];
            }
            raw.set(rgb, row + 1 + x * 3);
        }
    }
    const header = Buffer.alloc(13);
    header.writeUInt32BE(SIZE, 0);
    header.writeUInt32BE(SIZE, 4);
    header[8] = 8; // bit depth
    header[9] = 2; // colour type: RGB
    return Buffer.concat([
        Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
        chunk('IHDR', header),
        chunk('IDAT', zlib.deflateSync(raw)),
        chunk('IEND', Buffer.alloc(0))
    ]);
}

const PNG = tile();
let served = 0;

const server = http.createServer((request, response) => {
    if (request.url === '/stats') {
        response.writeHead(200, {'Content-Type': 'application/json'});
        response.end(JSON.stringify({tiles: served}));
        return;
    }
    if (/^\/[0-9]+\/-?[0-9]+\/-?[0-9]+\.png$/.test(request.url)) {
        served++;
        response.writeHead(200, {'Content-Type': 'image/png', 'Content-Length': PNG.length, 'Cache-Control': 'max-age=3600'});
        response.end(PNG);
        return;
    }
    response.writeHead(404, {'Content-Type': 'text/plain'});
    response.end('not a tile');
});

const port = Number.parseInt(process.argv[2] || '8091', 10);
server.listen(port, '127.0.0.1', () => {
    process.stdout.write('mock tiles on http://127.0.0.1:' + port + '/\n');
});

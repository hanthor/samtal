// The other side of a test call: Element's own web app (compose.yaml's `element-call`) in headless Chrome, signed in to
// the disposable Synapse as CALLER, with Chrome's made-up microphone (a beep each second) and camera (a moving picture).
// The emulator tests steer it over HTTP (BrowserCaller in SynapseTestSupport.kt) and read what the browser really
// receives: Element Call drops what it can't decrypt before the decoder, so sound energy and decoded pictures mean that
// the encryption worked as well.
//
//   POST /join {"room"}   accept an invitation
//   POST /call {"room", "video"?, "ring"?}   join the call in a room; ring the others
//   POST /microphone {"on"}   POST /camera {"on"}   POST /hangup   GET /state
//
// Only for the test backend: it signs in with the fixture's password and listens on this machine alone.
import { generateKeyPairSync, sign } from 'node:crypto';
import { createServer } from 'node:http';
import { chromium } from 'playwright-core';

const PORT = Number(process.env.PORT ?? 8092);
const CALLER = process.env.CALLER ?? 'frank';
const HOMESERVER = 'http://127.0.0.1:8008';
const APP = 'http://127.0.0.1:8091';
const PASSWORD = 'local-dev-password';

async function matrix(method, path, body, token) {
  const response = await fetch(`${HOMESERVER}/_matrix/client/v3/${path}`, {
    method,
    headers: { 'Content-Type': 'application/json', ...(token && { Authorization: `Bearer ${token}` }) },
    body: JSON.stringify(body),
  });
  if (!response.ok) throw new Error(`${method} ${path}: ${response.status} ${await response.text()}`);
  return response.json();
}

const login = { type: 'm.login.password', identifier: { type: 'm.id.user', user: CALLER }, password: PASSWORD };
const session = await matrix('POST', 'login', { ...login, initial_device_display_name: 'Element Call in a browser' });
const { user_id: user, device_id: device, access_token: token } = session;

const browser = await chromium.launch({
  ...(process.env.CHROME ? { executablePath: process.env.CHROME } : { channel: 'chrome' }),
  args: [
    '--use-fake-device-for-media-stream',
    '--use-fake-ui-for-media-stream',
    '--autoplay-policy=no-user-gesture-required',
    // The media server is a private address, asked for by a page on this machine.
    '--disable-features=LocalNetworkAccessChecks,WebRtcHideLocalIpsWithMdns',
    '--no-proxy-server',
  ],
});
// One browser profile, and with it one Matrix device, for all calls.
const context = await browser.newContext({ permissions: ['microphone', 'camera'], viewport: { width: 1280, height: 800 } });
await context.addInitScript((stored) => {
  localStorage.setItem('matrix-auth-store', stored);
  // Element Call's connections, for the statistics.
  window.testConnections = [];
  const Original = window.RTCPeerConnection;
  window.RTCPeerConnection = class extends Original {
    constructor(...options) {
      super(...options);
      window.testConnections.push(this);
    }
  };
}, JSON.stringify({ user_id: user, device_id: device, access_token: token, passwordlessUser: false }));

/** Canonical JSON, which is what Matrix signs: sorted keys, no spaces, without the signatures themselves. */
function canonical(value) {
  if (Array.isArray(value)) return `[${value.map(canonical).join(',')}]`;
  if (value === null || typeof value !== 'object') return JSON.stringify(value);
  return `{${Object.keys(value).sort().map((key) => `${JSON.stringify(key)}:${canonical(value[key])}`).join(',')}}`;
}

/**
 * Verifies the browser's device, as somebody setting up Element would: gives the account a fresh identity
 * (cross-signing keys) and signs the device with it. Send takes no media keys from a device its owner hasn't verified,
 * and Element Call alone can't verify itself.
 */
async function verifyDevice() {
  // Opening the app once makes it upload the device's keys.
  const page = await context.newPage();
  await page.goto(APP);
  let keys;
  for (let attempt = 0; !keys && attempt < 60; attempt++) {
    await new Promise((next) => setTimeout(next, 500));
    keys = (await matrix('POST', 'keys/query', { device_keys: { [user]: [device] } }, token)).device_keys?.[user]?.[device];
  }
  if (!keys) throw new Error('Element Call uploaded no device keys');
  await page.close();

  const unpadded = (bytes) => Buffer.from(bytes).toString('base64').replace(/=+$/, '');
  const [master, selfSigning, userSigning] = ['master', 'self_signing', 'user_signing'].map((usage) => {
    const { publicKey, privateKey } = generateKeyPairSync('ed25519');
    const id = unpadded(Buffer.from(publicKey.export({ format: 'jwk' }).x, 'base64url'));
    return { id, privateKey, json: { user_id: user, usage: [usage], keys: { [`ed25519:${id}`]: id } } };
  });
  const signed = ({ signatures, unsigned, ...json }, by) => ({
    ...json,
    signatures: { [user]: { ...signatures?.[user], [`ed25519:${by.id}`]: unpadded(sign(null, Buffer.from(canonical(json)), by.privateKey)) } },
  });
  await matrix('POST', 'keys/device_signing/upload', {
    master_key: master.json,
    self_signing_key: signed(selfSigning.json, master),
    user_signing_key: signed(userSigning.json, master),
    auth: login,
  }, token);
  const { failures } = await matrix('POST', 'keys/signatures/upload', { [user]: { [device]: signed(keys, selfSigning) } }, token);
  if (Object.keys(failures ?? {}).length) throw new Error(`The device could not be signed: ${JSON.stringify(failures)}`);
}

/** The one call going on: its page and recent console lines. */
let call = null;

async function join({ room }) {
  await matrix('POST', `join/${encodeURIComponent(room)}`, {}, token);
}

async function start({ room, video = false, ring = true }) {
  await hangUp();
  const page = await context.newPage();
  const log = [];
  call = { page, log };
  page.on('console', (message) => {
    log.push(`${message.type()}: ${message.text().slice(0, 300)}`);
    if (log.length > 400) log.shift();
  });
  page.on('pageerror', (error) => log.push(`pageerror: ${error.message}`));
  const options = new URLSearchParams({ roomId: room, ...(ring && { sendNotificationType: 'ring' }) });
  await page.goto(`${APP}/room/#?${options}`);
  const button = page.getByTestId('lobby_joinCall');
  await button.waitFor({ timeout: 45_000 });
  await set('incall_videomute', video);
  await set('incall_mute', true);
  await button.click();
  await page.getByTestId('incall_leave').waitFor({ timeout: 30_000 });
}

/** Turns a microphone or camera button on or off, whichever it is now. */
async function set(button, on) {
  const target = call.page.getByTestId(button);
  await target.waitFor({ timeout: 15_000 });
  // A switch: checked while the device is on.
  if ((await target.getAttribute('aria-checked')) !== String(on)) await target.click();
}

async function hangUp() {
  if (!call) return;
  const { page } = call;
  call = null;
  const leave = page.getByTestId('incall_leave');
  if (await leave.isVisible().catch(() => false)) {
    await leave.click().catch(() => {});
    await leave.waitFor({ state: 'hidden', timeout: 10_000 }).catch(() => {});
  }
  // Gives the last requests (the membership's end) their moment.
  await page.waitForLoadState('networkidle', { timeout: 3_000 }).catch(() => {});
  await page.close();
}

async function state() {
  if (!call) return { inCall: false };
  const { page, log } = call;
  const inCall = await page.getByTestId('incall_leave').isVisible();
  const media = await page.evaluate(async () => {
    const got = { soundEnergy: 0, soundPackets: 0, pictures: 0, width: 0, height: 0, sentSoundPackets: 0, sentPictures: 0 };
    for (const connection of window.testConnections) {
      for (const report of (await connection.getStats()).values()) {
        if (report.type === 'inbound-rtp' && report.kind === 'audio') {
          got.soundEnergy += report.totalAudioEnergy ?? 0;
          got.soundPackets += report.packetsReceived ?? 0;
        } else if (report.type === 'inbound-rtp' && report.kind === 'video') {
          got.pictures += report.framesDecoded ?? 0;
          got.width = Math.max(got.width, report.frameWidth ?? 0);
          got.height = Math.max(got.height, report.frameHeight ?? 0);
        } else if (report.type === 'outbound-rtp' && report.kind === 'audio') {
          got.sentSoundPackets += report.packetsSent ?? 0;
        } else if (report.type === 'outbound-rtp' && report.kind === 'video') {
          got.sentPictures += report.framesEncoded ?? 0;
        }
      }
    }
    return got;
  });
  const tiles = await page.getByTestId('videoTile').count();
  const problems = log.filter((line) => /^(error|pageerror)|MissingKey|InvalidKey/.test(line)).slice(-8);
  return { inCall, device, tiles, ...media, problems };
}

const routes = {
  'POST /join': join,
  'POST /call': start,
  'POST /microphone': ({ on }) => set('incall_mute', on),
  'POST /camera': ({ on }) => set('incall_videomute', on),
  'POST /hangup': hangUp,
  'GET /state': state,
};

// One request at a time: a hang-up must not overtake the call it ends.
let queue = Promise.resolve();

await verifyDevice();

createServer(async (request, response) => {
  let text = '';
  for await (const chunk of request) text += chunk;
  const answer = (status, body) => {
    response.writeHead(status, { 'Content-Type': 'application/json' });
    response.end(JSON.stringify(body));
  };
  const route = routes[`${request.method} ${request.url}`];
  if (!route) return answer(404, { error: 'no such command' });
  queue = queue.then(async () => {
    try {
      answer(200, (await route(text ? JSON.parse(text) : {})) ?? {});
    } catch (error) {
      const screen = await call?.page.locator('body').innerText().catch(() => '');
      console.error(request.method, request.url, error);
      answer(500, { error: String(error).slice(0, 600), screen: screen?.slice(0, 600), log: call?.log.slice(-15) });
    }
  });
}).listen(PORT, '127.0.0.1', () => console.log(`${user} on device ${device} is ready on http://127.0.0.1:${PORT}`));

for (const signal of ['SIGINT', 'SIGTERM']) {
  process.on(signal, async () => {
    await browser.close();
    process.exit(0);
  });
}

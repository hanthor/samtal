// The other side of a test call: Element's own web app (compose.yaml's `element-call`) in headless Chrome, signed in to
// the disposable Synapse, with Chrome's made-up microphone (a beep each second) and camera (a moving picture). The
// emulator tests steer it over HTTP (BrowserCaller in SynapseTestSupport.kt) and read what the browser really receives:
// Element Call drops what it can't decrypt before the decoder, so sound energy and decoded pictures mean that the
// encryption worked as well.
//
//   POST /call {"room", "user"?, "video"?, "ring"?}   join the call in a room the user is in; ring the others
//   POST /microphone {"on"}   POST /camera {"on"}   POST /hangup   GET /state
//
// Only for the test backend: it signs in with the fixture's password and listens on this machine alone.
import { createServer } from 'node:http';
import { chromium } from 'playwright-core';

const PORT = Number(process.env.PORT ?? 8092);
const HOMESERVER = 'http://127.0.0.1:8008';
const APP = 'http://127.0.0.1:8091';
const PASSWORD = 'local-dev-password';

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

/** The one call going on: its browser context (a new device each time), page and recent console lines. */
let call = null;

async function signIn(user) {
  const response = await fetch(`${HOMESERVER}/_matrix/client/v3/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({
      type: 'm.login.password',
      identifier: { type: 'm.id.user', user },
      password: PASSWORD,
      initial_device_display_name: 'Element Call in a browser',
    }),
  });
  if (!response.ok) throw new Error(`${user} could not sign in: ${response.status} ${await response.text()}`);
  const { user_id, device_id, access_token } = await response.json();
  return { user_id, device_id, access_token, passwordlessUser: false };
}

async function start({ room, user = 'bob', video = false, ring = true }) {
  await hangUp();
  const session = await signIn(user);
  const context = await browser.newContext({ permissions: ['microphone', 'camera'], viewport: { width: 1280, height: 800 } });
  call = { context, session, page: null, log: [], room };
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
  }, JSON.stringify(session));
  const page = await context.newPage();
  call.page = page;
  const { log } = call;
  page.on('console', (message) => {
    log.push(`${message.type()}: ${message.text().slice(0, 300)}`);
    if (log.length > 400) log.shift();
  });
  page.on('pageerror', (error) => log.push(`pageerror: ${error.message}`));
  const options = new URLSearchParams({ roomId: room, ...(ring && { sendNotificationType: 'ring' }) });
  await page.goto(`${APP}/room/#?${options}`);
  const join = page.getByTestId('lobby_joinCall');
  await join.waitFor({ timeout: 45_000 });
  await set('incall_videomute', video);
  await set('incall_mute', true);
  await join.click();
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
  const { context, page, session } = call;
  call = null;
  const leave = page?.getByTestId('incall_leave');
  if (leave && (await leave.isVisible().catch(() => false))) {
    await leave.click().catch(() => {});
    await leave.waitFor({ state: 'hidden', timeout: 10_000 }).catch(() => {});
  }
  // Gives the last requests (the membership's end) their moment.
  await page?.waitForLoadState('networkidle', { timeout: 3_000 }).catch(() => {});
  await context.close();
  await fetch(`${HOMESERVER}/_matrix/client/v3/logout`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${session.access_token}` },
  }).catch(() => {});
}

async function state() {
  if (!call?.page) return { inCall: false };
  const { page, log, session } = call;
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
  return { inCall, device: session.device_id, tiles, ...media, problems };
}

const routes = {
  'POST /call': start,
  'POST /microphone': ({ on }) => set('incall_mute', on),
  'POST /camera': ({ on }) => set('incall_videomute', on),
  'POST /hangup': hangUp,
  'GET /state': state,
};

// One request at a time: a hang-up must not overtake the call it ends.
let queue = Promise.resolve();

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
      const screen = await call?.page?.locator('body').innerText().catch(() => '');
      console.error(request.method, request.url, error);
      answer(500, { error: String(error).slice(0, 600), screen: screen?.slice(0, 600), log: call?.log.slice(-15) });
    }
  });
}).listen(PORT, '127.0.0.1', () => console.log(`Caller ready on http://127.0.0.1:${PORT}`));

for (const signal of ['SIGINT', 'SIGTERM']) {
  process.on(signal, async () => {
    await browser.close();
    process.exit(0);
  });
}

// Checks the call backend with a whole call before the emulator needs it: Frank and Grace, both in Element Call, in an
// encrypted conversation. Each has to hear and see the other. ../start-caller.sh runs it while both callers listen.
const HOMESERVER = 'http://127.0.0.1:8008';
const [frank, grace] = [8092, 8093].map((port) => async (command, body) => {
  const response = await fetch(`http://127.0.0.1:${port}/${command}`, body ? { method: 'POST', body: JSON.stringify(body) } : {});
  const answer = await response.json();
  if (!response.ok) throw new Error(`${command} on ${port}: ${JSON.stringify(answer, null, 1)}`);
  return answer;
});

async function matrix(token, path, body) {
  const response = await fetch(`${HOMESERVER}/_matrix/client/v3/${path}`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', ...(token && { Authorization: `Bearer ${token}` }) },
    body: JSON.stringify(body),
  });
  if (!response.ok) throw new Error(`${path}: ${response.status} ${await response.text()}`);
  return response.json();
}

async function until(what, condition) {
  let last;
  for (let attempt = 0; attempt < 40; attempt++) {
    last = await Promise.all([frank('state'), grace('state')]);
    if (condition(...last)) return last;
    await new Promise((next) => setTimeout(next, 500));
  }
  throw new Error(`Waiting for ${what}: ${JSON.stringify(last, null, 1)}`);
}

const { access_token: token } = await matrix(null, 'login', { type: 'm.login.password', user: 'grace', password: 'local-dev-password' });
const { room_id: room } = await matrix(token, 'createRoom', {
  preset: 'trusted_private_chat',
  is_direct: true,
  invite: ['@frank:send.test'],
  initial_state: [{ type: 'm.room.encryption', state_key: '', content: { algorithm: 'm.megolm.v1.aes-sha2' } }],
});
await matrix(token, 'logout', {});
await frank('join', { room });

await frank('call', { room, video: true });
await grace('call', { room, video: true, ring: false });
const [toFrank, toGrace] = await until('sound and pictures both ways', (...sides) => sides.every((side) => side.soundEnergy > 0.001 && side.pictures > 10));
await grace('hangup', {});
await until('Frank to be alone', (side) => side.tiles === 1);
await frank('hangup', {});
const got = ({ soundEnergy, pictures, width, height }) => `sound ${soundEnergy.toFixed(3)}, ${pictures} pictures of ${width}x${height}`;
console.log(`A call between two browsers works. Frank got ${got(toFrank)}; Grace got ${got(toGrace)}.`);

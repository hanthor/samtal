// Checks the call backend with a whole call before the emulator needs it: Bob and Alice, both in Element Call, in an
// encrypted conversation. Each has to hear and see the other. ../start-caller.sh runs it.
const HOMESERVER = 'http://127.0.0.1:8008';
const [bob, alice] = [8092, 8093].map((port) => async (command, body) => {
  const response = await fetch(`http://127.0.0.1:${port}/${command}`, body ? { method: 'POST', body: JSON.stringify(body) } : {});
  const answer = await response.json();
  if (!response.ok) throw new Error(`${command} on ${port}: ${JSON.stringify(answer, null, 1)}`);
  return answer;
});

async function matrix(token, method, path, body) {
  const response = await fetch(`${HOMESERVER}/_matrix/client/v3/${path}`, {
    method,
    headers: { 'Content-Type': 'application/json', ...(token && { Authorization: `Bearer ${token}` }) },
    body: JSON.stringify(body),
  });
  if (!response.ok) throw new Error(`${path}: ${response.status} ${await response.text()}`);
  return response.json();
}

const signIn = async (user) =>
  (await matrix(null, 'POST', 'login', { type: 'm.login.password', user, password: 'local-dev-password' })).access_token;

async function until(what, condition) {
  let last;
  for (let attempt = 0; attempt < 40; attempt++) {
    last = await Promise.all([bob('state'), alice('state')]);
    if (condition(...last)) return last;
    await new Promise((next) => setTimeout(next, 500));
  }
  throw new Error(`Waiting for ${what}: ${JSON.stringify(last, null, 1)}`);
}

const [aliceToken, bobToken] = [await signIn('alice'), await signIn('bob')];
const { room_id: room } = await matrix(aliceToken, 'POST', 'createRoom', {
  preset: 'trusted_private_chat',
  is_direct: true,
  invite: ['@bob:send.test'],
  power_level_content_override: { events: { 'org.matrix.msc3401.call.member': 0 } },
  initial_state: [{ type: 'm.room.encryption', state_key: '', content: { algorithm: 'm.megolm.v1.aes-sha2' } }],
});
await matrix(bobToken, 'POST', `join/${encodeURIComponent(room)}`, {});

await bob('call', { room, user: 'bob', video: true });
await alice('call', { room, user: 'alice', video: true, ring: false });
const heard = (now, before) => now.soundEnergy > (before?.soundEnergy ?? 0) + 0.001;
const seen = (now, before) => now.pictures > (before?.pictures ?? 0) + 10;
const first = await until('sound and pictures both ways', (b, a) => [b, a].every((side) => heard(side) && seen(side)));
await alice('hangup', {});
await until('Bob to be alone', (b) => b.tiles === 1);
await bob('hangup', {});
// Whoever is in the test accounts' list later finds no leftover conversation.
for (const token of [aliceToken, bobToken]) {
  await matrix(token, 'POST', `rooms/${encodeURIComponent(room)}/leave`, {});
  await matrix(token, 'POST', 'logout', {});
}
console.log(`A call between two browsers works: ${JSON.stringify(first.map(({ soundEnergy, pictures, width, height }) => ({ soundEnergy, pictures, width, height })))}`);

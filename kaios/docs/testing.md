# Building and testing

Node 22. All commands run in `kaios/`.

```sh
npm ci
npm run build     # type check, then dist/
npm test          # the service worker's push handling, the contact names, the outbox and the saved chats
npm run spec      # the shared vectors of ../spec against src/rules/
```

## What the tests are

| Test | Runs |
| --- | --- |
| `e2e/run.mjs` (`npm run e2e`) | The built app in Firefox 123 at 240×320 against a throwaway Synapse or [Spindle](https://github.com/tuna-os/spindle) |
| `e2e/push.mjs` | Homeserver, gateway, a made-up push service and the closed app. `AESGCM=1` for KaiOS's older encryption |
| `e2e/calls.sh` | Synapse, LiveKit and its token service in a podman pod, then the call test and calls between two browsers |

`e2e/perf.mjs` times cold starts. It is not run in CI: it takes a while. Against a fresh throwaway Synapse, `node
e2e/perf.mjs seed` makes 2400 chats, most of the newer ones archived, hidden or trashed; `node e2e/perf.mjs measure <dir with dist/>` signs that build in and restarts it.
After each restart it counts the listed chats that the inbox should have left out. To stand in for a phone, give its container less processor when it says `settled`
(`podman update --cpus=0.15 <container>`).

CI (`.github/workflows/kaios.yml`) runs the build, `npm test`, `npm run spec`, the first against both servers and the
second with both encryptions.

The app test has an "iMessage" person, so `server.sh` names its server `beeper.local`.

The throwaway servers have open registration and no rate limits. Never make one reachable by anyone else.

## With Docker

Playwright 1.42.1's Firefox 123 installs on Ubuntu 22.04 or older.

```sh
npx playwright-core install --with-deps firefox   # once
npm run build

e2e/server.sh synapse && npm run e2e; e2e/server.sh stop        # or: server.sh spindle

SERVER_NETWORK=host e2e/server.sh synapse && node e2e/push.mjs; e2e/server.sh stop
```

## With podman

On any Linux distribution, run the tests inside Playwright's image. `e2e/server.sh` calls `docker`, so give it podman
under that name, and turn SELinux labelling off for these throwaway containers:

```sh
shim=$(mktemp -d)
ln -s "$(command -v podman)" "$shim/docker"
printf '[containers]\nlabel = false\n' > "$shim/containers.conf"
export PATH="$shim:$PATH" CONTAINERS_CONF_OVERRIDE="$shim/containers.conf"
podman pull docker.io/matrixdotorg/synapse:v1.162.0     # so that server.sh's short name resolves

# In the repository root: the tests import ../spec and ../push-gateway too.
inbox() {
  podman run --rm --network host -v "$PWD:/src" -w /src/kaios \
    -e HOMESERVER -e APP_PORT -e PUSH_PORT -e GATEWAY_PORT -e AESGCM \
    mcr.microsoft.com/playwright:v1.42.1-jammy "$@"
}
(cd kaios && npm ci && npm run build)
```

The app test (`server.sh spindle` for Spindle):

```sh
kaios/e2e/server.sh synapse && inbox npx -y node@22 e2e/run.mjs
kaios/e2e/server.sh stop
```

The push test, then the same with the older encryption:

```sh
SERVER_NETWORK=host kaios/e2e/server.sh synapse && inbox npx -y node@22 e2e/push.mjs
AESGCM=1 SERVER_NETWORK=host kaios/e2e/server.sh synapse && AESGCM=1 inbox npx -y node@22 e2e/push.mjs
kaios/e2e/server.sh stop
```

If port 8008, 4317, 18036 or 18037 is taken, move it: `SERVER_PORT` with `HOMESERVER=http://127.0.0.1:<port>`,
`APP_PORT`, `PUSH_PORT`, `GATEWAY_PORT`, all exported. `SERVER_NAME` renames the server's container.

## Calls

`calls.sh` uses podman itself. Everything runs in one pod, so no port of the computer is taken.

```sh
cd kaios
npm run build && e2e/calls.sh
```

`KEEP=1` leaves the servers up. With `PEER=<checkout>` it also calls with
[matrix-rust-rtc](https://github.com/element-hq/matrix-rust-rtc), the core that Samtal for Android runs, at the version
`../dev/rtc-core/source.sh` names. The checkout needs its wasm bindings built (`web/pkg/browser`) and `npm install` in
`web/demo`.

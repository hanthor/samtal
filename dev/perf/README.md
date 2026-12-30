# Push latency

`push_latency.py` times a message from send to notification on a real phone, so that a change to the push path can be
measured rather than guessed at.

Each sample closes Samtal with `am kill` (never force-stop, which would stop pushes; nothing is uninstalled or
cleared), sends a test message, and reads the stages from logcat. Times are on the phone's clock.

## Set up, once

1. Make a room that the phone's account shares with a test account. Use a room kept for this: every sample leaves a
   message in it. It mustn't be muted, and quiet hours should be off.
2. Put the test account's details in `~/.config/samtal-perf.env` (mode 600), never in the repository:

       HOMESERVER=https://matrix.example.org
       TOKEN=<the test account's access token>
       ROOM=!abc:example.org

The built-in sender writes unencrypted messages, so use an unencrypted room. To measure decryption too, set
`SEND_COMMAND=` to any command that sends the text given as its last argument from a client that encrypts.

## Run

Leave the phone in the same state for the runs you compare: screen off and locked is how most messages arrive, and each
sample records which it was. The harness sends the app to the background itself.

    dev/perf/push_latency.py -n 9 --name before --out before.json
    # install the build to measure with `adb install -r`, open it once, then
    dev/perf/push_latency.py -n 9 --name after --out after.json
    dev/perf/push_latency.py --compare before.json after.json

To install over a released Samtal without losing its data, the APK has to be signed with the release key: dispatch
`release.yml` on the branch (a dispatch publishes nothing) and take the `Send-release` artifact.

The app stages (`push handed to the app`, `session restored`, `event fetched`) need a build that logs `SamtalPerf`
lines; with an older one their time counts towards the next stage that is seen.

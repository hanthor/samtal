# On a phone

These notes come from a TCL Flip 4 (T440W, build 7AC9). Other phones and builds may differ. Rooting can lose data or
leave a phone unusable; it is at your own risk.

## Root

[flip4-ota-patches](https://github.com/Smoked-Fish/flip4-ota-patches) has a patch per build number (for example
`7AC0UM00`, `7AC9UM90`).

1. Take a full EDL backup first.
2. Check the phone's build number, and take the patch for exactly that build.
3. `adb reboot sideload`, then sideload the patch.

A phone can install an official update when it reboots, which changes the build and so the patch needed. Check the build
again just before flashing, and take a new backup after any update.

## Install

Build first, with the push gateway if wanted:

```sh
npm ci
VITE_PUSH_GATEWAY=https://<gateway>/_matrix/push/v1/notify npm run build
```

Then install `dist/` as a packaged app with [appscmd](https://github.com/kaiostech/appscmd), over root adb (see its README
for setting it up):

```sh
adb root
appscmd install dist
```

The same command installs over an existing copy, to update it.

## What has been tried

| On the phone | State |
| --- | --- |
| Installing the packaged app; WebAssembly in it | Works |
| Beeper account with about 2400 rooms | Works. First launch with no saved list about 70 s; second launch not timed |
| Reading and writing before the account has loaded; the outbox; how soon keys respond | **Untested** |
| Back on the chat list going home with the app running; the first End held with its notice | **Untested** here. Both follow what [signal4kaios](https://github.com/ambercaravalho/signal4kaios) reports measuring on this phone model |
| How long a launch takes with only the recent chats loaded | **Untested** |
| A non-extractable key surviving in IndexedDB across restarts, and in the push worker | **Untested** on a phone |
| Recovery-key verification, encryption | Works |
| Push subscription | Works, at KaiOS's service or, with Flipfull, Mozilla's ([push.md](push.md)) |
| Push delivery, and a call ringing a closed app | **Untested** |
| Calls: microphone, camera, frame transform, earpiece, ringer | **Untested.** Run the call test first ([calls.md](calls.md)) |
| Emoji verification | **Untested** |
| Message actions (react, reply, edit, copy, forward, delete) | **Untested** on a phone and against Beeper |
| Contact names, from the phone's contacts or shared by Android | **Untested** on a phone and against Beeper |
| Photos, voice messages (which audio formats play) | **Untested** |
| Recording a voice message: whether the phone records Ogg Opus, the microphone's level, the waveform | **Untested** |
| Playing at 1.5× and 2×, and going back | **Untested** |
| Opening a link in the phone's browser | **Untested** |
| Sharing into Samtal from the gallery and the browser: whether it is offered, and opens or raises the app | **Untested** |
| Sending a photo: the camera and gallery picker, its time and memory on a large picture | **Untested** |
| A second message within 30 s replacing the notification without a sound | **Untested** |
| A push making a hidden, living app catch up | **Untested** |
| Notifications while the app is hidden: whether KaiOS keeps it syncing, how they look, whether a tap brings it forward | **Untested** |

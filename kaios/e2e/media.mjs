// Photos and voice messages, sent with the keys alone and read back by someone else. Called from run.mjs.

import { decryptFile } from "../src/rules/files.ts";

/** A JPEG as a camera writes one: stored on its side, with EXIF data that says so and says where. */
async function cameraPhoto(page) {
  const plain = Buffer.from(
    await page.evaluate(async () => {
      const canvas = Object.assign(document.createElement("canvas"), { width: 2400, height: 1200 });
      const context = canvas.getContext("2d");
      context.fillStyle = "#36c";
      context.fillRect(0, 0, 2400, 1200);
      const blob = await new Promise((resolve) => canvas.toBlob(resolve, "image/jpeg", 0.9));
      return [...new Uint8Array(await blob.arrayBuffer())];
    }),
  );
  // One tag: orientation 6, a quarter turn; then words standing in for the place it was taken.
  const tiff = Buffer.from("4d4d002a00000008000101120003000000010006000000000000", "hex");
  const exif = Buffer.concat([Buffer.from("Exif\0\0"), tiff, Buffer.from("SECRET-PLACE 52.1,4.3")]);
  const head = Buffer.from([0xff, 0xe1, (exif.length + 2) >> 8, (exif.length + 2) & 255]);
  return Buffer.concat([plain.subarray(0, 2), head, exif, plain.subarray(2)]);
}

/** The picture's size as its JPEG header has it. */
function jpegSize(bytes) {
  for (let at = 2; at < bytes.length; ) {
    const marker = bytes[at + 1];
    const length = (bytes[at + 2] << 8) | bytes[at + 3];
    if (marker >= 0xc0 && marker <= 0xc3) return [(bytes[at + 7] << 8) | bytes[at + 8], (bytes[at + 5] << 8) | bytes[at + 6]];
    at += 2 + length;
  }
}

async function download(client, mxc) {
  const url = client.mxcUrlToHttp(mxc, undefined, undefined, undefined, false, true, true);
  const response = await fetch(url, { headers: { Authorization: `Bearer ${client.getAccessToken()}` } });
  if (!response.ok) throw new Error(`Download: ${response.status}`);
  return new Uint8Array(await response.arrayBuffer());
}

const UPLOAD = "**/_matrix/media/*/upload**";

export async function media({ page, alice, bob, press, phone, see, title, message, shot, got, room, step, pause, encrypted }) {
  const roomId = await room(bob, alice, { name: "Media room", initial_state: [encrypted] });
  await bob.client.sendTextMessage(roomId, "send me a picture");
  await page.getByText("send me a picture").click();
  await title("Media room");
  const box = page.getByLabel("Message");
  const picture = await cameraPhoto(page);
  const images = () => (bob.client.getRoom(roomId)?.getLiveTimeline().getEvents() ?? []).filter((e) => e.getContent().msgtype === "m.image");

  const choose = async () => {
    await box.focus();
    await phone("SoftLeft");
    await title("Add");
    const chooser = page.waitForEvent("filechooser");
    await press("1");
    await (await chooser).setFiles({ name: "IMG_1.jpg", mimeType: "image/jpeg", buffer: picture });
    await title("Send photo");
    await page.locator("#sk-ok", { hasText: "Send" }).waitFor();
  };

  // Cancelled while it is on its way up: nothing is sent.
  await page.route(UPLOAD, () => {});
  await choose();
  await shot("photo-confirm");
  await phone("MicrophoneToggle");
  const waiting = page.locator("#screen .msg.queued");
  await waiting.locator("small", { hasText: /sending \d+%/ }).waitFor();
  await waiting.focus();
  await page.locator("#sk-left", { hasText: "Cancel send" }).waitFor();
  await shot("photo-sending");
  await phone("SoftLeft");
  await waiting.waitFor({ state: "detached" });
  await page.unroute(UPLOAD);
  step("a photo shows that it is on its way, and can be cancelled");

  // The app is closed before it could be uploaded: it goes at the next launch, once.
  await page.route(UPLOAD, (route) => route.abort());
  await choose();
  await phone("MicrophoneToggle");
  await waiting.waitFor();
  await pause(1000);
  if (images().length) throw new Error("A cancelled photo arrived");
  await page.reload();
  await title(/^Chats/);
  await page.unroute(UPLOAD);
  const sent = await got(bob.client, roomId, (e) => e.getContent().msgtype === "m.image", "the photo").catch(async (error) => {
    await page.locator(".row", { hasText: "Media room" }).click();
    throw new Error(`${error.message}; the app says: ${await page.locator("#screen .chat").innerText()}`);
  });
  await pause(3000);
  if (images().length !== 1) throw new Error(`The photo arrived ${images().length} times`);
  const content = sent.getContent();
  if (!sent.isEncrypted() || !content.file || content.url) throw new Error("The photo isn't encrypted");
  const bytes = await decryptFile(await download(bob.client, content.file.url), content.file);
  const text = Buffer.from(bytes).toString("latin1");
  if (text.includes("Exif") || text.includes("SECRET-PLACE")) throw new Error("The EXIF data went along");
  // Downscaled, and turned the way the camera meant.
  const size = jpegSize(bytes);
  if (size?.join() !== "800,1600" || content.info.w !== 800 || content.info.h !== 1600 || content.info.size !== bytes.length) {
    throw new Error(`Sent as ${size} (${JSON.stringify(content.info)})`);
  }
  step("a photo survives a restart and arrives once: encrypted, smaller, upright and without EXIF data");

  await title(/^Chats/);
  await page.locator(".row", { hasText: "Media room" }).click();
  await title("Media room");

  // A link is shown whole before it is opened.
  await bob.client.sendTextMessage(roomId, "the plan is at https://example.org/plan?day=2.");
  const linked = page.locator("#screen .msg", { hasText: "the plan is at" });
  await linked.focus();
  await page.locator("#sk-left", { hasText: "Actions" }).waitFor();
  await press("Enter");
  await title("Message");
  const rows = await page.locator("#screen .row b").allInnerTexts();
  await press(String(rows.findIndex((row) => row.endsWith("Open link")) + 1));
  await title("Open link?");
  await see("Site: example.org");
  await see("https://example.org/plan?day=2", { exact: true });
  await shot("link");
  await page.context().route("https://example.org/**", (route) => route.fulfill({ body: "the plan" }));
  const opened = page.context().waitForEvent("page");
  await phone("MicrophoneToggle");
  const tab = await opened;
  await tab.waitForURL("https://example.org/plan?day=2");
  await tab.close();
  await title("Media room");
  step("a link is shown with its whole address, then opened");

  // What another app shares arrives through the worker, which this browser can't be made to call as KaiOS does
  // (test/share.test.mjs): what it leaves for the page is put there, and the app launched.
  await phone("GoBack");
  await title(/^Chats$/);
  await page.evaluate(async (jpeg) => {
    const cache = await caches.open("samtal.share");
    const at = (name) => new URL(name, location.href).href;
    await cache.put(at("__share/0"), new Response(new Uint8Array(jpeg), { headers: { "Content-Type": "image/jpeg" } }));
    await cache.put(at("__share"), new Response(JSON.stringify({ at: Date.now(), count: 1, text: "" })));
  }, [...picture]);
  const before = images().length;
  await page.reload();
  await title("Share to");
  await see("1 photo");
  await shot("share");
  await page.getByLabel("Name of a chat").fill("media");
  // The list narrows a moment later, and moves the rows from under the pointer.
  await page.locator("#screen .row", { hasNotText: /media/i }).first().waitFor({ state: "detached" });
  await page.locator("#screen .row", { hasText: "Media room" }).click();
  await title("Send photo");
  await page.locator("#sk-ok", { hasText: "Send" }).waitFor();
  await pause(1000);
  if (images().length !== before) throw new Error("A shared photo went without being asked");
  await phone("MicrophoneToggle");
  await title("Media room");
  for (let i = 0; i < 100 && images().length === before; i++) await pause(200);
  if (images().length !== before + 1) throw new Error("The shared photo didn't arrive");
  if (await page.evaluate(() => caches.has("samtal.share"))) throw new Error("The shared photo was left in the cache");
  step("something shared from another app is sent where it is chosen, after a look at it");

  // A draft is on the chat's row, and still there after a restart.
  await box.focus();
  await box.fill("half a thought");
  await phone("GoBack");
  await title(/^Chats$/);
  const row = page.locator("#screen .row", { hasText: "Media room" });
  await row.locator("span", { hasText: "Draft: half a thought" }).waitFor();
  if (!(await row.locator("time").innerText())) throw new Error("The row has no time");
  await shot("draft");
  await pause(1000);
  await page.reload();
  await title(/^Chats$/);
  await row.locator("span", { hasText: "Draft: half a thought" }).waitFor();
  const clear = await page.evaluate(
    () =>
      new Promise((resolve) => {
        const open = indexedDB.open("samtal.instant");
        open.onsuccess = () => {
          const get = open.result.transaction("sealed").objectStore("sealed").get("drafts");
          get.onsuccess = () => (open.result.close(), resolve(new TextDecoder().decode(get.result.data)));
        };
      }),
  );
  if (clear.includes("half a thought")) throw new Error("The draft is kept in the clear");
  await row.click();
  await title("Media room");
  if ((await box.inputValue()) !== "half a thought") throw new Error(`The draft came back as ${await box.inputValue()}`);
  await box.fill("");
  step("a draft shows on its chat's row with the time, and outlives a restart, sealed");

  // A bridged chat's limits: the size of a photo, and no photos at all.
  const features = (file) => bob.client.sendStateEvent(roomId, "com.beeper.room_features", { reply: 2, file }, "test");
  await features({ "m.image": { mime_types: { "image/jpeg": 2 }, max_width: 400, max_height: 400, max_size: 100_000 } });
  await pause(2000);
  const earlier = new Set(images().map((e) => e.getId()));
  await choose();
  await phone("MicrophoneToggle");
  const small = await got(bob.client, roomId, (e) => e.getContent().msgtype === "m.image" && !earlier.has(e.getId()), "the small photo");
  if (small.getContent().info.h !== 400 || small.getContent().info.w !== 200) throw new Error(`Sent as ${JSON.stringify(small.getContent().info)}`);
  await features({ "m.file": { mime_types: { "*/*": 2 } } });
  await pause(2000);
  await box.focus();
  await phone("SoftLeft");
  await press("1");
  await see("doesn't take photos");
  await phone("SoftLeft");
  await title("Add");
  await phone("SoftLeft");
  await title("Media room");
  step("a bridge's limits on photos hold");
  // No limits at all again: an empty list of files would mean that no file is taken.
  await bob.client.sendStateEvent(roomId, "com.beeper.room_features", {}, "test");
  await pause(1000);

  // A voice message, recorded from a made-up microphone.
  const record = async () => {
    await box.focus();
    await phone("SoftLeft");
    await press("2");
    await title("Voice message");
    await page.locator("#screen", { hasText: /Recording 0:0[12]/ }).waitFor();
  };
  await record();
  await shot("recording");
  await phone("SoftLeft");
  await title("Media room");
  await record();
  await phone("SoftRight");
  await page.locator("#screen", { hasText: /Recorded 0:0\d/ }).waitFor();
  await shot("recorded");
  // Pressed twice before the recorder has stopped.
  await page.evaluate(() => {
    for (let i = 0; i < 2; i++) {
      document.activeElement.dispatchEvent(new KeyboardEvent("keydown", { key: "MicrophoneToggle", bubbles: true, cancelable: true }));
    }
  });
  await title("Media room");
  const voice = await got(bob.client, roomId, (e) => e.getContent().msgtype === "m.audio", "the voice message");
  const spoken = voice.getContent();
  const audio = spoken["org.matrix.msc1767.audio"];
  if (!voice.isEncrypted() || !spoken.file || !spoken["org.matrix.msc3245.voice"]) throw new Error("Not an encrypted voice message");
  if (spoken.info.mimetype !== "audio/ogg" || !(spoken.info.duration > 700) || audio.duration !== spoken.info.duration) {
    throw new Error(`Sent as ${JSON.stringify(spoken.info)}`);
  }
  if (!audio.waveform.length || audio.waveform.length > 100 || !audio.waveform.every((level) => level >= 0 && level <= 1024)) {
    throw new Error(`Waveform ${audio.waveform}`);
  }
  const clip = await decryptFile(await download(bob.client, spoken.file.url), spoken.file);
  if (Buffer.from(clip.subarray(0, 4)).toString() !== "OggS") throw new Error("Not an Ogg file");
  await pause(3000);
  const voices = bob.client.getRoom(roomId).getLiveTimeline().getEvents().filter((e) => e.getContent().msgtype === "m.audio");
  if (voices.length !== 1) throw new Error(`The voice message arrived ${voices.length} times`);
  step("a voice message is recorded, listened to, and arrives as an encrypted Ogg Opus file with length and waveform");

  const bubble = page.locator('#screen .msg[data-media="audio"]').last();
  await bubble.focus();
  await page.locator("#sk-ok", { hasText: "Play" }).waitFor();
  await press("ArrowRight");
  await phone("MicrophoneToggle");
  await bubble.locator(".player", { hasText: "1.5× ▶" }).waitFor();
  await press("ArrowRight");
  await bubble.locator(".player", { hasText: "2× ▶" }).waitFor();
  await press("ArrowLeft");
  await bubble.locator(".player", { hasText: "0:00" }).waitFor();
  await shot("playing");
  await press("ArrowRight");
  await bubble.locator(".player", { hasText: "1× ▶" }).waitFor();
  step("a recording plays faster and goes back with the arrow keys");

  await box.focus();
  await press("Backspace");
  await title(/^Chats$/);
}

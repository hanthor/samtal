// Adding to a chat what isn't typed: the menu, and sending a photo. Both go through the outbox.

import type { MatrixClient, Room } from "matrix-js-sdk";

import { featuresOf } from "./actions.ts";
import { encrypted, nameOf } from "./chats.ts";
import { list } from "./message-ui.ts";
import type { Outbox } from "./outbox.ts";
import { featureKind } from "./outgoing.ts";
import { preparePhoto } from "./photo.ts";
import { record } from "./record.ts";
import { el, isShowing, type Screen, show } from "./ui.ts";

export interface Attaching {
  client: MatrixClient;
  room: Room;
  queue: Outbox;
  flush: () => void;
  /** Back to the chat. */
  back: () => void;
}

const reason = (error: unknown) => (error instanceof Error ? error.message : String(error));

/** Why the chat's network takes no file of this kind at all, or nothing. */
export function refused(room: Room, kind: "image" | "voice", mimetype: string): string {
  return featuresOf(room)?.checkFile(featureKind(kind), mimetype, 0) === "unsupported"
    ? `This chat's network doesn't take ${kind === "image" ? "photos" : "voice messages"}.`
    : "";
}

let picker: HTMLInputElement | undefined;

/** The phone's own camera and gallery picker. It opens only from a key press, so nothing may be awaited first. */
function pick(chosen: (file: File) => void): void {
  picker?.remove();
  picker = el("input", { type: "file", accept: "image/*", hidden: true });
  picker.onchange = () => {
    const file = picker?.files?.[0];
    picker?.remove();
    if (file) chosen(file);
  };
  document.body.append(picker);
  picker.click();
}

export function attachMenu(to: Attaching, older: () => void): void {
  const why = refused(to.room, "image", "image/jpeg");
  const menu = () =>
    list("Add", to.back, [
      ["Photo", () => (why ? complain(why, menu) : pick((file) => void confirmPhoto(to, file)))],
      ["Voice message", () => void record(to)],
      ["Older messages", () => (to.back(), older())],
    ]);
  menu();
}

function complain(why: string, back: () => void): void {
  show({
    title: "Can't send",
    back,
    left: { label: "Back", run: back },
    render: (root) => root.append(el("p", { className: "note error" }, why)),
  });
}

/** The picture as it will be sent, to look at before it goes. `sent` is where to go after that. */
export async function confirmPhoto(to: Attaching, file: Blob, sent: () => void = to.back, title = "Send photo"): Promise<void> {
  const { room, queue, flush, back } = to;
  const why = refused(room, "image", "image/jpeg");
  if (why) return complain(why, back);
  let url: string | undefined;
  const status = el("p", { className: "note" }, "Preparing the photo…");
  const screen: Screen = {
    title,
    back,
    left: { label: "Cancel", run: back },
    leave: () => url && URL.revokeObjectURL(url),
    render: (root) => root.append(status),
  };
  show(screen);
  try {
    const photo = await preparePhoto(file, featuresOf(room)?.fileLimits(featureKind("image")));
    const bytes = new Uint8Array(await photo.blob.arrayBuffer());
    if (!isShowing(screen)) return;
    url = URL.createObjectURL(photo.blob);
    let busy = false;
    const send = () => {
      if (busy) return;
      busy = true;
      const media = { kind: "image" as const, mimetype: "image/jpeg", size: bytes.length, width: photo.width, height: photo.height };
      queue.add({ roomId: room.roomId, text: "📷 Photo", encrypted: encrypted(room), media }, bytes).then(
        () => (flush(), sent()),
        (error) => complain(`The photo couldn't be kept: ${reason(error)}`, back),
      );
    };
    const to_ = el("p", { className: "note about" }, `To ${nameOf(to.client, room)}${encrypted(room) ? "" : " · 🔓 Not encrypted"}`);
    screen.ok = { label: "Send", run: send };
    screen.render = (root) => root.append(to_, el("img", { className: "photo preview", alt: "Photo to send", src: url! }));
    show(screen);
  } catch (error) {
    if (isShowing(screen)) status.textContent = reason(error);
    status.className = "note error";
  }
}

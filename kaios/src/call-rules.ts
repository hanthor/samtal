// What a call needs to know of MatrixRTC, apart from the media (call.ts) so that it loads without livekit-client.
// The formats are the ones Samtal for Android uses (Element Call's "room state" generation, which matrix-js-sdk
// speaks by default): membership in `org.matrix.msc3401.call.member` state, media keys in encrypted to-device
// messages, tokens from the LiveKit JWT service's `/sfu/get`.

import { type MatrixClient, type MatrixEvent, type Room } from "matrix-js-sdk";
import { MatrixRTCSession } from "matrix-js-sdk/lib/matrixrtc";

import { bridgeOf } from "./chats.ts";

export const RING_TYPES = ["org.matrix.msc4075.rtc.notification", "m.rtc.notification"];
export const DECLINE_TYPES = ["org.matrix.msc4310.rtc.decline", "m.rtc.decline"];
export const DECLINE_TYPE = "org.matrix.msc4310.rtc.decline";

/** The room's one call, as Element Call and Samtal for Android name it. */
export const callSession = (client: MatrixClient, room: Room) =>
  MatrixRTCSession.sessionForSlot(client, room, { application: "m.call", id: "ROOM" });

/** The people a bridge stands in for never hear a Matrix call. */
export const callable = (room: Room) => !bridgeOf(room) && room.getMyMembership() === "join";

export interface Ring {
  roomId: string;
  eventId: string;
  sender: string;
  video: boolean;
  /** When to stop ringing. */
  expires: number;
}

/** The ring that an event is, if it is one that should ring here and now. */
export function ringOf(event: MatrixEvent, me: string, now = Date.now()): Ring | undefined {
  if (!RING_TYPES.includes(event.getType())) return;
  const content = event.getContent();
  const sender = event.getSender();
  const roomId = event.getRoomId();
  const eventId = event.getId();
  if (!sender || !roomId || !eventId || sender === me || content.notification_type !== "ring") return;
  const mentions = content["m.mentions"];
  if (!mentions?.room && !mentions?.user_ids?.includes(me)) return;
  // The sender's clock is believed only while it is near the server's.
  const sent = typeof content.sender_ts === "number" && Math.abs(content.sender_ts - event.getTs()) < 20_000 ? content.sender_ts : event.getTs();
  const expires = sent + Math.min(Number(content.lifetime) || 30_000, 120_000);
  if (expires <= now) return;
  return { roomId, eventId, sender, expires, video: content["m.call.intent"] === "video" };
}

/** The microphone in a call. No automatic gain: held to the ear, it brings the room and the echo up with the voice. */
export const CALL_MICROPHONE = { echoCancellation: true, noiseSuppression: true, autoGainControl: false };

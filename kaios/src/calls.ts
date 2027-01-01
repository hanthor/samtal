// Voice calls between two people, straight from phone to phone (Matrix's m.call.* events, WebRTC). No call server takes
// part. Samtal's other apps call through one (MatrixRTC), and the two kinds can't reach each other.

import { ClientEvent, createNewMatrixCall, type MatrixCall, type MatrixClient, type Room } from "matrix-js-sdk";
import { CallErrorCode, CallEvent, CallState } from "matrix-js-sdk/lib/webrtc/call";
import { CallEventHandlerEvent } from "matrix-js-sdk/lib/webrtc/callEventHandler";

import type { VoiceCall } from "./callscreen.ts";
import { bridgeOf, encrypted } from "./chats.ts";

/** Calls only go to one other person, never into a bridge, and not from a chat that isn't encrypted (E2E-2). */
export const callable = (room: Room) =>
  encrypted(room) && !bridgeOf(room) && room.getJoinedMemberCount() === 2 && room.getInvitedAndJoinedMemberCount() === 2;

/** The events that say where a call's sound goes. Whoever could forge one could listen in. */
const STEERS = /^(m|org\.matrix)\.call\.(invite|answer|candidates|negotiate|select_answer)$/;

/** Calls that the server, not the other person's app, may have had a hand in: their events weren't encrypted. */
const forged = new Set<string>();
let current: Matrix1to1 | undefined;

/** Tells of each call that comes in. One that comes during another isn't shown, and rings out for the caller. */
export function listen(client: MatrixClient, incoming: (call: VoiceCall, room: Room) => void): void {
  client.on(ClientEvent.ReceivedVoipEvent, (event) => {
    if (event.isEncrypted() || !STEERS.test(event.getType())) return;
    const { call_id: id, party_id: party } = event.getContent();
    // What this phone sends comes by here too, before it is encrypted. The SDK does nothing with it.
    if (event.getSender() === client.getUserId() && party === client.getDeviceId()) return;
    forged.add(id);
    if (current?.call.callId === id) current?.hangUp();
  });
  client.on(CallEventHandlerEvent.Incoming, (call: MatrixCall) => {
    const room = client.getRoom(call.roomId);
    if (!room || !callable(room) || forged.has(call.callId) || call.callHasEnded()) return;
    if (current && !current.call.callHasEnded()) return;
    current = new Matrix1to1(call, true);
    incoming(current, room);
  });
}

export function place(client: MatrixClient, room: Room): VoiceCall | undefined {
  if (current && !current.call.callHasEnded()) return undefined;
  const invitee = room.getJoinedMembers().find((member) => member.userId !== client.getUserId())?.userId;
  const call = createNewMatrixCall(client, room.roomId, { invitee });
  if (!call) return undefined;
  current = new Matrix1to1(call, false);
  // What goes wrong comes as an event too, and ends the call.
  call.placeVoiceCall().catch(() => {});
  return current;
}

class Matrix1to1 implements VoiceCall {
  changed?: () => void;
  private error?: string;
  private wasConnected = false;

  constructor(
    public call: MatrixCall,
    readonly incoming: boolean,
  ) {
    this.follow(call);
  }

  private follow(call: MatrixCall) {
    // Both called each other at once: one of the two calls goes on as this one.
    call.on(CallEvent.Replaced, (successor) => {
      this.call = successor;
      this.follow(successor);
      if (forged.has(successor.callId)) this.hangUp();
      this.changed?.();
    });
    call.on(CallEvent.State, (state) => {
      if (this.call !== call) return;
      if (state === CallState.Connected) this.wasConnected = true;
      this.changed?.();
    });
    call.on(CallEvent.FeedsChanged, () => this.changed?.());
    call.on(CallEvent.Error, (error) => {
      if (this.call !== call) return;
      this.error = error.code;
      // Not every failure ends the call by itself.
      if (error.code === CallErrorCode.NoUserMedia && !call.callHasEnded()) this.hangUp();
      this.changed?.();
    });
  }

  get phase() {
    switch (this.call.state) {
      case CallState.Ended:
        return "ended";
      case CallState.Connected:
        return "connected";
      case CallState.Ringing:
        return "ringing";
      case CallState.CreateAnswer:
      case CallState.Connecting:
        return "connecting";
      case CallState.WaitLocalMedia:
        return this.incoming ? "connecting" : "calling";
      default:
        return "calling";
    }
  }

  get outcome() {
    const reason = this.error ?? this.call.hangupReason;
    if (reason === CallErrorCode.NoUserMedia) return "The microphone can't be used";
    if (reason === CallErrorCode.AnsweredElsewhere) return "Answered on another device";
    if (reason === CallErrorCode.IceFailed) return "The phones can't reach each other";
    if (this.wasConnected) return "Call ended";
    if (reason === CallErrorCode.InviteTimeout) return this.incoming ? "Missed call" : "No answer";
    if (this.call.hangupParty === "remote") return this.incoming ? "Missed call" : "Declined";
    return "Call ended";
  }

  get sound() {
    return this.call.remoteUsermediaStream;
  }

  get muted() {
    return this.call.isMicrophoneMuted();
  }

  answer() {
    this.call.answer(true, false).catch(() => {});
  }

  hangUp() {
    if (this.call.callHasEnded()) return;
    if (this.call.state === CallState.Ringing) this.call.reject();
    else this.call.hangup(CallErrorCode.UserHangup, false);
  }

  async mute(muted: boolean) {
    await this.call.setMicrophoneMuted(muted);
    this.changed?.();
  }
}

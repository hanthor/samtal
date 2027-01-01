// One call: the MatrixRTC membership and media keys (matrix-js-sdk) and the media (livekit-client), matching Samtal
// for Android. Loaded only when a call starts.

import {
  BaseKeyProvider,
  createLocalAudioTrack,
  createLocalVideoTrack,
  isE2EESupported,
  type LocalTrack,
  type RemoteTrack,
  Room as SfuRoom,
  RoomEvent as SfuEvent,
  Track,
} from "livekit-client";
import E2eeWorker from "livekit-client/e2ee-worker?worker";
import { ClientPrefix, type MatrixClient, type MatrixEvent, MatrixEventEvent, Method, type Room, RoomEvent } from "matrix-js-sdk";
import { type CallMembership, MatrixRTCSession, MatrixRTCSessionEvent, type Transport } from "matrix-js-sdk/lib/matrixrtc";

import { CallOutput, ringing, stayAwake } from "./call-audio.ts";
import { callSession, DECLINE_TYPES } from "./call-rules.ts";

/** How long the other side has to pick up. */
const ANSWER_MILLIS = 60_000;

export interface CallView {
  phase: "starting" | "waiting" | "connected" | "ended";
  muted: boolean;
  camera: boolean;
  speaker: boolean;
  /** Something that is wrong but doesn't end the call, or why it ended. */
  note: string;
  since?: number;
  /** The others' pictures and our own, for the screen to show. */
  videos: { track: Track; own: boolean }[];
  level: number;
}

interface LiveKitTransport extends Transport {
  livekit_service_url: string;
}

const usable = (transport: Transport | undefined): transport is LiveKitTransport =>
  !!transport && ["livekit", "m.livekit"].includes(transport.type) && typeof transport.livekit_service_url === "string";

/** MSC4143: the call service the homeserver names, by its endpoint or its well-known file. */
async function ownTransport(client: MatrixClient): Promise<LiveKitTransport | undefined> {
  const ask = (prefix: string) =>
    client.http.authedRequest<Record<string, Transport[]>>(Method.Get, "/rtc/transports", undefined, undefined, { prefix });
  for (const [prefix, field] of [
    [ClientPrefix.V1, "transports"],
    [`${ClientPrefix.Unstable}/org.matrix.msc4143`, "rtc_transports"],
  ]) {
    const found = await ask(prefix).then((answer) => answer[field]?.find(usable), () => undefined);
    if (found) return found;
  }
  const server = client.getUserId()!.replace(/^[^:]*:/, "");
  try {
    const response = await fetch(`https://${server}/.well-known/matrix/client`);
    const known = response.ok ? await response.json() : undefined;
    return (known?.["org.matrix.msc4143.rtc_foci"] as Transport[] | undefined)?.find(usable);
  } catch {
    return undefined;
  }
}

/** Where a member publishes: its own focus, or, the older way, the oldest member's. */
function focusOf(member: CallMembership, members: CallMembership[]): LiveKitTransport | undefined {
  const { membershipData: data } = member as unknown as { membershipData: { focus_active?: { focus_selection?: string } } };
  const own = member.transports.find(usable);
  if (data.focus_active?.focus_selection !== "oldest_membership") return own;
  return members[0]?.transports.find(usable) ?? own;
}

/** A media key per participant and index, set as Element Call sets them. */
class Keys extends BaseKeyProvider {
  constructor() {
    super({ ratchetWindowSize: 10, keyringSize: 256 });
  }

  async set(key: Uint8Array<ArrayBuffer>, identity: string, index: number): Promise<void> {
    const material = await crypto.subtle.importKey("raw", key, "HKDF", false, ["deriveBits", "deriveKey"]);
    this.onSetEncryptionKey(material, identity, index);
  }
}

export class Call {
  readonly view: CallView;
  onChange: () => void = () => {};
  private readonly client: MatrixClient;
  private readonly room: Room;
  private session?: MatrixRTCSession;
  private readonly keys = new Keys();
  /** A LiveKit room per call service in use; only our own is published to. */
  private readonly sfus = new Map<string, { room: SfuRoom; worker?: Worker; connected: Promise<void> }>();
  private readonly output: CallOutput;
  private tracks: LocalTrack[] = [];
  private encrypted = false;
  private ownUrl = "";
  private met = false;
  private notification?: string;
  private cleanup: (() => void)[] = [];
  private stopRinging?: () => void;
  private firstUnread = 0;
  private lastUnread = 0;
  private unreadTimer?: ReturnType<typeof setTimeout>;

  constructor(client: MatrixClient, room: Room, video: boolean) {
    this.client = client;
    this.room = room;
    this.output = new CallOutput(video);
    this.view = { phase: "starting", muted: false, camera: video, speaker: video, note: "", videos: [], level: 0 };
  }

  private get ended() {
    return this.view.phase === "ended";
  }

  private changed(change: Partial<CallView> = {}): void {
    Object.assign(this.view, change);
    this.onChange();
  }

  async start(): Promise<void> {
    this.cleanup.push(stayAwake());
    const level = setInterval(() => {
      if (this.output.level !== this.view.level || this.output.problem) {
        this.changed({ level: this.output.level, note: this.output.problem || this.view.note });
      }
    }, 500);
    this.cleanup.push(() => clearInterval(level));
    try {
      await this.join();
    } catch (error) {
      this.end(error instanceof Error ? error.message : String(error));
    }
  }

  private async join(): Promise<void> {
    const { client, room } = this;
    this.encrypted = room.hasEncryptionStateEvent();
    // Never in the clear where the chat is encrypted.
    if (this.encrypted && !isE2EESupported()) throw new Error("This phone can't encrypt calls, so it can't call here.");

    if (!room.currentState.maySendStateEvent("org.matrix.msc3401.call.member", client.getUserId()!)) {
      throw new Error("You aren't allowed to call in this chat.");
    }

    // First, so that a refused microphone rings nobody.
    const microphone = await createLocalAudioTrack({ echoCancellation: true, noiseSuppression: true }).catch(() => {
      throw new Error("The microphone can't be used.");
    });
    this.tracks.push(microphone);
    if (this.view.camera) {
      // Small: the screen is 240 wide, and the phone encodes it.
      const camera = await createLocalVideoTrack({ facingMode: "user", resolution: { width: 320, height: 240, frameRate: 15 } })
        .catch(() => undefined);
      if (camera) {
        this.tracks.push(camera);
        this.view.videos.push({ track: camera, own: true });
      } else this.changed({ camera: false, note: "The camera can't be used." });
    }
    if (this.ended) return this.release();

    // Others refuse the media keys of a device that its owner hasn't verified, so nobody would hear it.
    const trust = await client.getCrypto()?.getDeviceVerificationStatus(client.getUserId()!, client.getDeviceId()!);
    if (this.encrypted && !trust?.crossSigningVerified) {
      this.changed({ note: "Verify this phone (in Options), or the others may not hear you." });
    }

    // The members aren't all loaded at start (lazy loading), and only a joined one's membership counts.
    await room.loadMembersIfNeeded();
    const members = room.getJoinedMembers().map((member) => member.userId);
    if (this.encrypted) await client.getCrypto()?.getUserDeviceInfo(members, true);

    const session = (this.session = callSession(client, room));
    await session.initialMembershipCalculated;
    const others = () => session.memberships.filter((m) => !(m.userId === client.getUserId() && m.deviceId === client.getDeviceId()));
    const transport = (await ownTransport(client)) ?? others().map((m) => focusOf(m, session.memberships)).find(Boolean);
    if (!transport) throw new Error("This server has no call service.");
    this.ownUrl = transport.livekit_service_url;
    const starting = others().length === 0;

    let keys = Promise.resolve();
    session.on(MatrixRTCSessionEvent.EncryptionKeyChanged, (key, index, _member, identity) => {
      keys = keys.then(() => this.keys.set(key, identity, index)).catch(() => this.changed({ note: "A call key didn't work." }));
    });
    session.on(MatrixRTCSessionEvent.MembershipsChanged, () => void this.follow());
    session.on(MatrixRTCSessionEvent.MembershipManagerError, () => this.end("The call was lost."));
    session.on(MatrixRTCSessionEvent.DidSendCallNotification, (sent) => (this.notification = sent.event_id));
    this.watchForDecline();

    await this.sfu(this.ownUrl).connected;
    if (this.ended) return this.release();
    session.join(
      { userId: client.getUserId()!, deviceId: client.getDeviceId()!, memberId: `${client.getUserId()}:${client.getDeviceId()}` },
      [{ type: "livekit", livekit_service_url: this.ownUrl, livekit_alias: room.roomId }],
      {
        manageMediaKeys: this.encrypted,
        callIntent: this.view.camera ? "m.video" : "m.audio",
        // One other person is rung; a group only hears that there is a call.
        notificationType: starting ? (members.length === 2 ? "ring" : "notification") : undefined,
        notificationLifetimeMs: ANSWER_MILLIS,
      },
    );
    const own = this.sfus.get(this.ownUrl)!.room;
    for (const track of this.tracks) {
      await own.localParticipant.publishTrack(track, { simulcast: false, videoCodec: "vp8" });
    }
    if (this.ended) return this.release();
    this.changed({ phase: "waiting" });
    if (starting) {
      this.stopRinging = ringing("outgoing");
      const unanswered = setTimeout(() => !this.met && this.end("No answer"), ANSWER_MILLIS);
      this.cleanup.push(() => clearTimeout(unanswered));
    }
    await this.follow();
  }

  /** The LiveKit room of a call service, connecting to it if need be. */
  private sfu(url: string) {
    let sfu = this.sfus.get(url);
    if (sfu) return sfu;
    const worker = this.encrypted ? new E2eeWorker() : undefined;
    const room = new SfuRoom({ encryption: worker && { keyProvider: this.keys, worker }, dynacast: false, adaptiveStream: false });
    room.on(SfuEvent.TrackSubscribed, (track: RemoteTrack) => this.addTrack(track));
    room.on(SfuEvent.TrackUnsubscribed, (track: RemoteTrack) => this.removeTrack(track));
    room.on(SfuEvent.ParticipantConnected, () => this.showWhoIsThere());
    room.on(SfuEvent.ParticipantDisconnected, () => this.showWhoIsThere());
    room.on(SfuEvent.EncryptionError, () => this.undecryptable());
    room.on(SfuEvent.Disconnected, () => url === this.ownUrl && this.end("The connection was lost."));
    const connect = async () => {
      if (worker) await room.setE2EEEnabled(true);
      const openid = await this.client.getOpenIdToken();
      const response = await fetch(`${url.replace(/\/+$/, "")}/sfu/get`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ room: this.room.roomId, openid_token: openid, device_id: this.client.getDeviceId() }),
      });
      if (!response.ok) throw new Error(`The call service refused (${response.status}).`);
      const { url: server, jwt } = (await response.json()) as { url: string; jwt: string };
      await room.connect(server, jwt);
      if (this.ended) await room.disconnect();
      // A room made after keys arrived hears of them again.
      else this.session?.reemitEncryptionKeys();
    };
    sfu = { room, worker, connected: connect() };
    this.sfus.set(url, sfu);
    return sfu;
  }

  /** Frames that arrive ahead of their key can't be read, which is only worth saying if it goes on. */
  private undecryptable(): void {
    const now = Date.now();
    if (now - this.lastUnread > 2000) this.firstUnread = now;
    this.lastUnread = now;
    const message = "Some of the call can't be decrypted.";
    if (now - this.firstUnread < 3000) return;
    this.changed({ note: message });
    clearTimeout(this.unreadTimer);
    this.unreadTimer = setTimeout(() => this.view.note === message && this.changed({ note: "" }), 3000);
  }

  private addTrack(track: RemoteTrack): void {
    this.met = true;
    this.stopRinging?.();
    if (track.kind === Track.Kind.Audio) void this.output.add(track.mediaStreamTrack);
    else this.view.videos.push({ track, own: false });
    this.showWhoIsThere();
  }

  private removeTrack(track: RemoteTrack): void {
    if (track.kind === Track.Kind.Audio) this.output.remove(track.mediaStreamTrack);
    this.changed({ videos: this.view.videos.filter((video) => video.track !== track) });
  }

  private showWhoIsThere(): void {
    if (this.ended || this.view.phase === "starting") return;
    const there = [...this.sfus.values()].some(({ room }) => room.remoteParticipants.size > 0);
    if (there) {
      this.met = true;
      this.stopRinging?.();
    }
    this.changed({ phase: there ? "connected" : "waiting", since: this.view.since ?? (there ? Date.now() : undefined) });
  }

  /** The members changed: connect to their call services, and end with the last of them gone. */
  private async follow(): Promise<void> {
    const session = this.session;
    if (!session || this.ended) return;
    const me = this.client.getUserId();
    const others = session.memberships.filter((m) => !(m.userId === me && m.deviceId === this.client.getDeviceId()));
    if (others.length) this.met = true;
    else if (this.met) return this.end("Call ended");
    const urls = new Set([this.ownUrl]);
    for (const member of others) {
      const focus = focusOf(member, session.memberships);
      if (focus) urls.add(focus.livekit_service_url);
    }
    for (const url of urls) {
      this.sfu(url).connected.catch(() => this.changed({ note: "Someone's call service can't be reached." }));
    }
    for (const [url, sfu] of this.sfus) {
      if (urls.has(url)) continue;
      this.sfus.delete(url);
      void sfu.room.disconnect().then(() => sfu.worker?.terminate());
    }
    this.showWhoIsThere();
  }

  private watchForDecline(): void {
    const check = (event: MatrixEvent) => {
      if (event.getRoomId() !== this.room.roomId || !DECLINE_TYPES.includes(event.getType())) return;
      if (event.getSender() === this.client.getUserId() || this.view.phase === "connected") return;
      if (event.getContent()["m.relates_to"]?.event_id !== this.notification) return;
      if (this.room.getJoinedMemberCount() === 2) this.end("Call declined");
    };
    this.client.on(RoomEvent.Timeline, check);
    this.client.on(MatrixEventEvent.Decrypted, check);
    this.cleanup.push(() => {
      this.client.off(RoomEvent.Timeline, check);
      this.client.off(MatrixEventEvent.Decrypted, check);
    });
  }

  async setMuted(muted: boolean): Promise<void> {
    const track = this.tracks.find((t) => t.kind === Track.Kind.Audio);
    await (muted ? track?.mute() : track?.unmute());
    this.changed({ muted });
  }

  async setCamera(on: boolean): Promise<void> {
    const track = this.tracks.find((t) => t.kind === Track.Kind.Video);
    if (!track) return;
    await (on ? track.unmute() : track.mute());
    this.changed({ camera: on });
  }

  async setSpeaker(speaker: boolean): Promise<void> {
    this.changed({ speaker });
    await this.output.setSpeaker(speaker);
  }

  private release(): void {
    this.stopRinging?.();
    for (const stop of this.cleanup.splice(0)) stop();
    for (const track of this.tracks) track.stop();
    this.output.close();
    for (const sfu of this.sfus.values()) void sfu.room.disconnect().then(() => sfu.worker?.terminate());
    this.sfus.clear();
  }

  /** Leaves the call. The membership is taken back even if the server takes a while. */
  end(why = ""): void {
    if (this.ended) return;
    this.view.phase = "ended";
    const session = this.session;
    this.release();
    void session?.stop().catch(() => {});
    this.changed({ note: why, videos: [] });
  }
}

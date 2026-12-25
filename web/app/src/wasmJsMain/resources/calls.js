// Calls: Element's call engine (matrix-rust-rtc), the one the phone app has, with LiveKit's client for sound and
// pictures. The engine speaks to Matrix through the core's Session. Loaded with the first call.
import { flash } from './alerts.js';

let engine;

const load = () => engine ??= (async () => {
    const [rtc, { MatrixRtcCall }] = await Promise.all([import('./matrix_rtc_wasm.js'), import('./matrix-rtc-call.js'), import('./livekit-client.js')]);
    await rtc.default();
    rtc.initLogging('warn', '');
    return { rtc, MatrixRtcCall, livekit: globalThis.LivekitClient };
})().catch(failure => { engine = undefined; throw failure; });

const refuse = async () => { throw Object.assign(new Error('Samtal calls the way Element Call does today, without sticky events'), { errcode: 'M_UNRECOGNIZED' }); };

/** The engine's `MatrixBackendHost`. */
function host(session) {
    const watch = start => {
        const watching = start();
        return { cancel: () => watching.stop() };
    };
    return {
        ownUserId: () => session.userId(),
        ownDeviceId: () => session.deviceId(),
        sendStickyEvent: refuse,
        sendDelayedStickyEvent: refuse,
        sendStateEvent: (room, type, key, content) => session.sendState(room, type, key, JSON.stringify(content)),
        sendDelayedStateEvent: (room, type, key, content, delay) => session.sendStateLater(room, type, key, JSON.stringify(content), delay),
        restartDelayedEvent: (_room, id) => session.updateLater(id, false),
        cancelDelayedEvent: (_room, id) => session.updateLater(id, true),
        sendToDeviceMessage: async (to, type, content) => JSON.parse(await session.sendToDevices(JSON.stringify(to), type, JSON.stringify(content))),
        sendRoomEvent: (room, type, content) => session.sendEvent(room, type, JSON.stringify(content)),
        redactEvent: (room, id, reason) => session.redactEvent(room, id, reason),
        subscribeRoom: (room, subjects, sink) => watch(() => session.watchRoom(room, subjects.state_event_types, subjects.timeline_event_types, (kind, json) => {
            const value = JSON.parse(json);
            if (kind === 'encryption') sink.onEncryption(value);
            else if (kind === 'state') sink.onStateEvents(value.type, value.events);
            else if (kind === 'members') sink.onJoinedMembers(value);
            else if (kind === 'timeline') sink.onTimelineEvents([value]);
            else sink.onRedaction(value);
        })),
        subscribeToDevice: (types, sink) => watch(() => session.watchDevice(types, json => sink.onToDeviceMessage(JSON.parse(json)))),
        relations: async (room, id, relation, type) => JSON.parse(await session.relations(room, id, relation, type)),
        getOpenIdToken: async () => JSON.parse(await session.openIdToken()),
        getLivekitToken: refuse,
        rtcTransports: async () => JSON.parse(await session.callServers()),
    };
}

const RING_MS = 60_000; // As the phone app rings.
let client, clientOf;
/** Until this, the room of the last call is still open, and another call can't open it. */
let ended = Promise.resolve();

/** One client an account: the engine keeps what it knows of the server in it. */
function clientFor(session, rtc) {
    if (clientOf !== session) [client, clientOf] = [new rtc.WasmRtcClient(host(session)), session];
    return client;
}

/** The call this tab is on. `changed` gets everything the call screen shows, as JSON, and `reacted` each emoji. */
class Call {
    constructor(session, room, { video, direct, starts }, changed, reacted) {
        Object.assign(this, { session, room, video, direct, starts, changed, reacted });
        this.shown = { phase: this.waiting, reason: null, connectedAt: null, muted: false, camera: video, sharing: false, others: [], self: null };
        this.tracks = {};
        this.places = new Map();
        this.sounds = new Map();
        this.wentAway = () => this.hangUp();
        addEventListener('pagehide', this.wentAway);
    }

    /** Placing a call to one person is calling them from the first moment, whatever it takes to set up. */
    get waiting() { return this.starts && this.direct ? 'calling' : 'connecting'; }

    show(change) {
        Object.assign(this.shown, change);
        this.changed(JSON.stringify(this.shown));
    }

    async start() {
        try {
            // Asked for first, so that the question comes with the click and nobody is rung without a microphone.
            const ready = load();
            ready.catch(() => {});
            const wanted = { audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true }, video: this.video && { width: { ideal: 1280 }, height: { ideal: 720 } } };
            let media;
            try {
                media = await navigator.mediaDevices.getUserMedia(wanted);
            } catch (failure) {
                // No camera, or none allowed: the call goes on with the voice.
                media = this.video && await navigator.mediaDevices.getUserMedia({ ...wanted, video: false }).catch(() => null);
                if (!media) return this.over(failure.name === 'NotFoundError' ? 'no-microphone' : 'microphone');
                this.shown.camera = false;
            }
            const { rtc, MatrixRtcCall, livekit } = await ready;
            this.livekit = livekit;
            for (const track of media.getTracks()) {
                if (this.done) track.stop();
                else if (track.kind === 'audio') this.tracks.microphone = new livekit.LocalAudioTrack(track, undefined, false);
                else this.tracks.camera = new livekit.LocalVideoTrack(track, undefined, false);
            }
            if (this.done) return;
            this.draw();

            const intent = this.video ? 'video' : 'audio';
            await ended;
            if (this.done) return;
            this.inRoom = await clientFor(this.session, rtc).room(this.room, { format: 'room_state' });
            if (this.done) return this.leave();
            const ringing = this.direct ? { type: 'direct', ring: this.starts ? { lifetime_ms: RING_MS, intent } : undefined } : { type: 'group', notify: this.starts ? { intent } : undefined };
            this.joined = await this.inRoom.joinCall({ kind: ringing, intent });
            if (this.done) return this.leave();

            this.worker = new Worker('livekit-e2ee-worker.js');
            const call = this.call = new MatrixRtcCall({ call: this.joined, livekit, roomOptions: { e2ee: { worker: this.worker }, dynacast: true } });
            call.onRoster = ({ detail }) => this.show({ others: detail.map(tile => this.tile(tile)) });
            call.onLocalState = own => this.show({ self: own && this.tile(own.tile) });
            call.onStatus = status => this.became(status);
            call.onInterruptions = ({ own_media: media, signalling }) => this.show({ interrupted: media !== 'connected' || signalling.type === 'unreachable' });
            call.onParticipants = () => this.draw();
            call.onEvent = event => { if (event.type === 'reaction') this.reacted(event.member_id, event.emoji); };
            call.onRoomCreated = room => this.follow(room);
            await call.connect({ format: 'room_state' });
            this.call = call;
            for (let waited = 0; !call.ownRoom && waited < 30_000 && !this.done; waited += 100) await new Promise(resolve => setTimeout(resolve, 100));
            if (this.done) return this.leave();
            const me = call.ownRoom?.localParticipant;
            if (!me) return this.over('connection_closed');
            for (const [source, track] of Object.entries(this.tracks)) await me.publishTrack(track, { source, simulcast: source === 'camera' });
            this.draw();
        } catch (failure) {
            console.error('Call failed', failure);
            this.over('failed', failure?.message ?? String(failure));
        }
    }

    /** A person or a shared screen, as the call screen lists them. */
    tile({ member_id: member, kind, user_id: user, has_video: video, microphone_muted: muted, speaking, connection, hand_raised_at_ms: hand }) {
        return { member, screen: kind === 'screen_share', user, video, muted, speaking, reachable: connection === 'connected', hand: hand != null };
    }

    became(status) {
        if (status.type === 'ended') {
            // Left already.
            this.joined = undefined;
            return this.over(status.reason, status.message);
        }
        if (status.type === 'connected') this.show({ phase: 'connected', connectedAt: this.shown.connectedAt ?? performance.now() });
        else this.show({ phase: status.type === 'connecting' ? this.waiting : status.type });
    }

    follow(room) {
        const { RoomEvent } = this.livekit;
        room.on(RoomEvent.TrackSubscribed, (track, publication) => {
            if (track.kind === 'audio') this.sounds.set(publication.trackSid, document.body.appendChild(track.attach()));
            this.draw();
        });
        room.on(RoomEvent.TrackUnsubscribed, (track, publication) => {
            track.detach().forEach(element => element.remove());
            this.sounds.delete(publication.trackSid);
            this.draw();
        });
        for (const event of [RoomEvent.LocalTrackPublished, RoomEvent.LocalTrackUnpublished, RoomEvent.TrackMuted, RoomEvent.TrackUnmuted]) room.on(event, () => this.draw());
        // Sharing also ends in the browser's own bar.
        room.on(RoomEvent.LocalTrackUnpublished, publication => { if (publication.source === 'screen_share') this.show({ sharing: false }); });
    }

    // ---- What the call screen asks for ----

    get me() { return this.call?.ownRoom?.localParticipant; }

    async mute(muted) {
        this.show({ muted });
        await (muted ? this.tracks.microphone?.mute() : this.tracks.microphone?.unmute());
    }

    async camera(on) {
        const track = this.tracks.camera;
        if (!on) {
            this.show({ camera: false });
            // Muting stops the camera itself, so its light goes out.
            await track?.mute();
        } else if (track) {
            await track.unmute();
            this.show({ camera: true });
        } else {
            try {
                const [found] = (await navigator.mediaDevices.getUserMedia({ video: { width: { ideal: 1280 }, height: { ideal: 720 } } })).getVideoTracks();
                this.tracks.camera = new this.livekit.LocalVideoTrack(found, undefined, false);
                this.show({ camera: true });
                await this.me?.publishTrack(this.tracks.camera, { source: 'camera' });
            } catch (failure) {
                console.warn('No camera', failure);
                this.show({ camera: false });
            }
        }
        this.draw();
    }

    async share(on) {
        try {
            await this.me?.setScreenShareEnabled(on, { audio: true });
            this.show({ sharing: on });
        } catch {
            // Closing the browser's question is a no.
            this.show({ sharing: false });
        }
    }

    react(emoji) {
        const kind = REACTIONS.find(reaction => reaction.emoji === emoji);
        this.call?.sendReaction(emoji, kind?.name ?? 'generic').catch(failure => console.info('Not sent:', failure.message));
    }

    hand(up) {
        (up ? this.call?.raiseHand() : this.call?.lowerHand())?.catch(failure => console.warn('Hand', failure));
    }

    // ---- Pictures: behind the page's canvas, which leaves holes for them ----

    /** Where the call screen has a picture; `top` ones lie over the others. */
    place(member, screen, own, left, top, width, height, corner, fill, over) {
        const key = `${member}|${screen}`;
        let place = this.places.get(key);
        if (!place) {
            const element = Object.assign(document.createElement('video'), { autoplay: true, playsInline: true, muted: true });
            place = { element, member, screen, own };
            this.places.set(key, place);
            document.body.prepend(element);
        }
        const mirrored = own && !screen;
        place.element.style.cssText = `position:fixed;left:${left}px;top:${top}px;width:${width}px;height:${height}px;border-radius:${corner}px;object-fit:${fill ? 'cover' : 'contain'};` +
            `background:#000;z-index:${over ? -1 : -2};${mirrored ? 'transform:scaleX(-1)' : ''}`;
        this.draw();
        const wide = Math.round(width * devicePixelRatio), high = Math.round(height * devicePixelRatio);
        if (!own && wide && (place.wide !== wide || place.high !== high)) {
            [place.wide, place.high] = [wide, high];
            clearTimeout(place.asking);
            // No more pixels than there is room for, once the window has settled.
            place.asking = setTimeout(() => {
                try {
                    this.call?.session?.setConstraints(member, screen ? 'screen_share' : 'camera', { enabled: true, visible: true, detail: { type: 'dimensions', width: wide, height: high } });
                } catch (failure) {
                    console.info('Size not asked for:', failure.message);
                }
            }, 300);
        }
    }

    unplace(member, screen) {
        const place = this.places.get(`${member}|${screen}`);
        if (!place) return;
        clearTimeout(place.asking);
        place.track?.detach(place.element);
        place.element.remove();
        this.places.delete(`${member}|${screen}`);
    }

    /** Gives each place the picture that is there by now. */
    draw() {
        const people = this.call?.session ? this.call.participants() : [];
        for (const place of this.places.values()) {
            const source = place.screen ? 'screen_share' : 'camera';
            const person = people.find(({ member_id: member }) => member === place.member)?.livekitParticipant;
            const track = place.own && !place.screen ? this.tracks.camera : person?.getTrackPublication(source)?.videoTrack;
            if (track === place.track) continue;
            place.track?.detach(place.element);
            track?.attach(place.element);
            place.track = track;
        }
    }

    // ---- The end ----

    hangUp() { this.over('left'); }

    over(reason, words = null) {
        if (this.done) return;
        this.done = true;
        removeEventListener('pagehide', this.wentAway);
        for (const { member, screen } of [...this.places.values()]) this.unplace(member, screen);
        Object.values(this.tracks).forEach(track => track.stop());
        this.leave();
        this.show({ phase: 'ended', reason, words, others: [], self: null });
    }

    /** Gives back what there is by now; while it was still starting, [start] comes here again with the rest. */
    leave() {
        const { call, joined, inRoom, worker } = this;
        this.call = this.joined = this.inRoom = this.worker = undefined;
        const before = ended;
        ended = (async () => {
            await before;
            // First that others see one leave; the connection takes longer to close.
            await joined?.leave({}).catch(failure => console.warn('Leaving', failure));
            await call?.disconnect().catch(() => {});
            await inRoom?.close().catch(() => {});
            this.sounds.forEach(element => element.remove());
            worker?.terminate();
        })();
    }
}

/** What Element Call offers to react with; the engine's own list, once it is loaded, is the same. */
let REACTIONS = [];
export const reactions = async () => {
    REACTIONS = (await load()).rtc.reactionCatalog();
    return REACTIONS.map(({ emoji }) => emoji);
};

/** Goes on a call. One that `starts` rings the other person, or tells a group. */
export function start(session, room, video, direct, starts, changed, reacted) {
    const call = new Call(session, room, { video, direct, starts }, changed, reacted);
    call.start();
    return call;
}

export const canShare = () => Boolean(navigator.mediaDevices?.getDisplayMedia);

// ---- Ringing ----

let ringing;

/** Rings until told to stop. A page nobody has touched yet may not make a sound; its title says it then. */
export function ring(title) {
    stopRinging();
    const sound = new AudioContext();
    const volume = new GainNode(sound, { gain: 0 });
    volume.connect(sound.destination);
    const tones = [440, 554.37].map(frequency => {
        const tone = new OscillatorNode(sound, { frequency });
        tone.connect(volume);
        tone.start();
        return tone;
    });
    let named = false;
    const chime = () => {
        for (const at of [0, 0.4]) {
            const from = sound.currentTime + at;
            volume.gain.setValueAtTime(0, from);
            volume.gain.linearRampToValueAtTime(0.12, from + 0.03);
            volume.gain.exponentialRampToValueAtTime(0.001, from + 0.36);
        }
        named = !named;
        flash(named ? title : undefined);
    };
    chime();
    const again = setInterval(chime, 1500);
    ringing = () => {
        clearInterval(again);
        tones.forEach(tone => tone.stop());
        sound.close();
        flash();
    };
}

export function stopRinging() {
    ringing?.();
    ringing = undefined;
}

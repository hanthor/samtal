// Telling of messages and calls while the page isn't looked at: the browser's notifications, and the tab's title.
const shown = new Map();
let unreadCount = 0;
let flashing;

const title = () => { document.title = flashing ?? (unreadCount ? `(${unreadCount}) Samtal` : 'Samtal'); };

/** How many conversations have something unread. */
export function unread(count) {
    unreadCount = count;
    title();
}

/** A text in place of the title until this is called without one. */
export function flash(text) {
    flashing = text;
    title();
}

/** Whether the browser would ask the person, if [ask] is called; they may have answered before. */
export const undecided = () => 'Notification' in globalThis && Notification.permission === 'default';

/** True when the person allows it. */
export const ask = async () => await Notification.requestPermission() === 'granted';

/** Shows `text` of `from`, unless the page is in front. What comes under the same `key` takes the place of the earlier one. */
export function tell(from, text, key, open) {
    if (document.hasFocus() || !('Notification' in globalThis) || Notification.permission !== 'granted') return;
    let note;
    try {
        note = new Notification(from, { body: text, tag: key, renotify: true, icon: 'icon.svg' });
    } catch {
        return; // Chrome on Android has them for installed sites only.
    }
    note.onclick = () => { focus(); note.close(); open(); };
    note.onclose = () => { if (shown.get(key) === note) shown.delete(key); };
    shown.set(key, note);
}

/** Takes away what [tell] showed: it was read, or the call is over. */
export function take(key) {
    shown.get(key)?.close();
}

addEventListener('pagehide', () => shown.forEach(note => note.close()));

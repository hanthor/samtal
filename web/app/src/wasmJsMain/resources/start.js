import './typing.js';

// Loads the Matrix SDK, then the app. One tab at a time: two would write the same encryption keys over each other.
const say = text => { document.getElementById('starting').textContent = text; };

async function start() {
    // The fonts the app draws with, started now so they arrive while the core and the app load;
    // Main.kt picks these promises up instead of fetching anew. A failure is left for it to retry.
    globalThis.samtalFonts = Object.fromEntries(['regular', 'medium', 'bold'].map(name => {
        const font = fetch(`font/google_sans_flex_${name}.ttf`).then(answer => answer.arrayBuffer()).then(bytes => new Int8Array(bytes));
        font.catch(() => {}); // Main.kt still sees the failure when it awaits this; this only keeps it quiet until then.
        return [name, font];
    }));
    // Both are large, so they come at the same time.
    const app = document.createElement('link');
    Object.assign(app, { rel: 'preload', as: 'script', href: 'samtal.js' });
    document.head.append(app);
    const [core, files, calls, alerts, voice, intl] = await Promise.all(['samtal_core', 'files', 'calls', 'alerts', 'voice', 'intl'].map(name => import(`./${name}.js`)));
    await core.default();
    globalThis.samtalCore = core;
    globalThis.samtalIntl = intl;
    globalThis.samtalFiles = files;
    globalThis.samtalCalls = calls;
    globalThis.samtalAlerts = alerts;
    globalThis.samtalVoice = voice;
    // The app has a menu of its own on messages.
    addEventListener('contextmenu', event => { if (!event.target.closest?.('dialog')) event.preventDefault(); });
    const script = document.createElement('script');
    script.src = 'samtal.js';
    script.onerror = () => say('Samtal could not be loaded.');
    document.body.append(script);
}

navigator.locks.request('samtal', { ifAvailable: true }, lock => {
    if (!lock) {
        say('Samtal is already open in another tab.');
        return;
    }
    start().catch(failure => { console.error(failure); say('Samtal could not be loaded.'); });
    return new Promise(() => {});
});

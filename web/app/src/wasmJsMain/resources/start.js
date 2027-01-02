import './typing.js';

// Loads the Matrix SDK, then the app. One tab at a time: two would write the same encryption keys over each other.
const say = text => { document.getElementById('starting').textContent = text; };

async function start() {
    // The texts in the browser's language, started now for the same reason as the fonts: Main.kt
    // would otherwise only ask for them once the whole app has loaded, a round trip after everything
    // else is there. The choice of language is Platform.kt's pickLanguage, said again here; Main.kt
    // checks the language matches its own and fetches anew where it doesn't.
    const languages = ['en', 'de', 'fr', 'ru', 'sv', 'zh-CN'];
    const language = navigator.languages.map(tag => languages.find(lang => lang === tag || lang.split('-')[0] === tag.split('-')[0].toLowerCase())).find(Boolean) ?? 'en';
    const texts = fetch(`texts/${language}.json`).then(answer => answer.text());
    texts.catch(() => {}); // Main.kt still sees the failure when it awaits this, and fetches anew.
    globalThis.samtalTexts = { language, texts };
    // The fonts the app draws with, started now so they arrive while the core and the app load;
    // Main.kt picks these promises up instead of fetching anew. A failure is left for it to retry.
    globalThis.samtalFonts = Object.fromEntries(['regular', 'medium', 'bold'].map(name => {
        const font = fetch(`font/google_sans_flex_${name}.ttf`).then(answer => answer.arrayBuffer()).then(bytes => new Int8Array(bytes));
        font.catch(() => {}); // Main.kt still sees the failure when it awaits this; this only keeps it quiet until then.
        return [name, font];
    }));
    // Both are large, so they come at the same time; index.html already has samtal.js and the
    // core's wasm on their way.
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

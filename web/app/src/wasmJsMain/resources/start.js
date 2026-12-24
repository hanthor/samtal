// Loads the Matrix SDK, then the app. One tab at a time: two would write the same encryption keys over each other.
const say = text => { document.getElementById('starting').textContent = text; };

async function start() {
    // Both are large, so they come at the same time.
    const app = document.createElement('link');
    Object.assign(app, { rel: 'preload', as: 'script', href: 'samtal.js' });
    document.head.append(app);
    const core = await import('./samtal_core.js');
    await core.default();
    globalThis.samtalCore = core;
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

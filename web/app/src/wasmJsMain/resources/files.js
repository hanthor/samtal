// Files on their way in and out of the page. The app only passes them on, so that a video isn't copied byte by byte.
const PHOTO_PX = 2048; // As the phone app sends them.

/** Lets the person pick files; an empty list when they change their mind. */
export const pick = () => new Promise(resolve => {
    const input = Object.assign(document.createElement('input'), { type: 'file', multiple: true });
    input.onchange = () => resolve([...input.files]);
    input.oncancel = () => resolve([]);
    input.click();
});

/** Files dropped on the page or pasted into it. */
export function onFiles(take) {
    addEventListener('dragover', event => { if (event.dataTransfer?.types.includes('Files')) event.preventDefault(); });
    addEventListener('drop', event => {
        if (!event.dataTransfer?.files.length) return;
        event.preventDefault();
        take([...event.dataTransfer.files]);
    });
    addEventListener('paste', event => {
        // Text copied from a document comes with a picture of itself.
        if (!event.clipboardData?.files.length || event.clipboardData.types.includes('text/plain')) return;
        event.preventDefault();
        event.stopImmediatePropagation();
        take([...event.clipboardData.files]);
    }, true);
}

async function drawn(bitmap, longest, type, quality) {
    const scale = Math.min(1, longest / Math.max(bitmap.width, bitmap.height));
    const canvas = new OffscreenCanvas(Math.max(1, Math.round(bitmap.width * scale)), Math.max(1, Math.round(bitmap.height * scale)));
    canvas.getContext('2d').drawImage(bitmap, 0, 0, canvas.width, canvas.height);
    return { blob: await canvas.convertToBlob({ type, quality }), width: canvas.width, height: canvas.height };
}

const bytes = async blob => new Uint8Array(await blob.arrayBuffer());

/** A picture made small enough to draw, whatever its format; the browser turns it the right way up. */
export async function small(data, longest) {
    const bitmap = await createImageBitmap(data instanceof Blob ? data : new Blob([data]));
    try {
        return new Int8Array(await (await drawn(bitmap, longest, 'image/webp', 0.9)).blob.arrayBuffer());
    } finally {
        bitmap.close();
    }
}

const videoSize = file => new Promise(resolve => {
    const video = document.createElement('video');
    const address = URL.createObjectURL(file);
    const done = () => { clearTimeout(late); URL.revokeObjectURL(address); resolve([video.videoWidth, video.videoHeight]); };
    const late = setTimeout(done, 5000);
    video.onloadedmetadata = video.onerror = done;
    video.src = address;
});

/** A file as it is sent. Photos become smaller, and lose what cameras store in them, such as where they were taken. */
export async function prepare(file) {
    const out = { name: file.name || 'file', mime: file.type || 'application/octet-stream', width: 0, height: 0 };
    if (out.mime.startsWith('video/')) [out.width, out.height] = await videoSize(file);
    if (out.mime.startsWith('image/')) {
        let bitmap;
        try {
            bitmap = await createImageBitmap(file);
        } catch {
            // A picture this browser can't read is sent as it is.
            console.info('This picture could not be made smaller.');
        }
        if (bitmap) {
            [out.width, out.height] = [bitmap.width, bitmap.height];
            if (/^image\/(jpeg|hei[cf])$/.test(out.mime)) {
                const photo = await drawn(bitmap, PHOTO_PX, 'image/jpeg', 0.85);
                bitmap.close();
                return { name: out.name.replace(/\.[^.]*$/, '') + '.jpg', mime: 'image/jpeg', width: photo.width, height: photo.height, bytes: await bytes(photo.blob) };
            }
            bitmap.close();
        }
    }
    return { ...out, bytes: await bytes(file) };
}

/** Saves a file to where the browser keeps downloads. */
export function save(data, name, mime) {
    const address = URL.createObjectURL(new Blob([data], { type: mime || 'application/octet-stream' }));
    Object.assign(document.createElement('a'), { href: address, download: name }).click();
    setTimeout(() => URL.revokeObjectURL(address), 60_000);
}

/** Shows a picture, video or recording over the whole page, with the browser's own player. */
export function show(kind, data, name, mime, saveText, closeText) {
    const address = URL.createObjectURL(new Blob([data], { type: mime || '' }));
    const dialog = document.createElement('dialog');
    dialog.className = 'viewer';
    dialog.setAttribute('aria-label', name);
    const media = document.createElement({ video: 'video', audio: 'audio' }[kind] ?? 'img');
    if (kind === 'video' || kind === 'audio') Object.assign(media, { controls: true, autoplay: true });
    else media.alt = name;
    media.src = address;
    const button = (text, act) => Object.assign(document.createElement('button'), { textContent: text, onclick: act });
    const bar = document.createElement('div');
    bar.append(button(saveText, () => save(data, name, mime)), button(closeText, () => dialog.close()));
    dialog.append(media, bar);
    dialog.onclick = event => { if (event.target === dialog) dialog.close(); };
    dialog.onclose = () => { dialog.remove(); URL.revokeObjectURL(address); };
    // The app listens for keys too, and Escape is for this alone.
    dialog.onkeydown = event => event.stopPropagation();
    document.body.append(dialog);
    dialog.showModal();
}

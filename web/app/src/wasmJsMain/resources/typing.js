// Keeps quick typing in order. Compose reads keys from a hidden field and writes its own text back into it a frame or two
// later. A key pressed in between finds the field without the last letters, and so would land before them. While one types
// on, each letter belongs right after the one before, whatever the field says; this tells Compose so.
const own = InputEvent.prototype.getTargetRanges;
const told = new WeakMap();
let field, next;

const forget = () => { next = undefined; };
const typing = event => event.key === 'Backspace' || event.key === 'Shift' || (event.key.length === 1 && !event.ctrlKey && !event.metaKey);
addEventListener('keydown', event => { if (!typing(event)) forget(); }, true);
for (const type of ['pointerdown', 'compositionstart', 'focusout', 'paste', 'cut', 'drop']) addEventListener(type, forget, true);

InputEvent.prototype.getTargetRanges = function () {
    if (told.has(this)) return told.get(this);
    const ranges = own.call(this);
    const range = ranges[0];
    const deletes = this.inputType === 'deleteContentBackward';
    let out = ranges;
    if (!range || this.isComposing || !(deletes || this.inputType === 'insertText')) forget();
    else {
        let { startOffset, endOffset } = range;
        // Selected text is typed over once; from there on it is as if there had been none.
        if (next !== undefined && field === this.target && (deletes || startOffset === endOffset)) {
            startOffset = Math.max(0, startOffset + next - endOffset);
            endOffset = next;
        }
        field = this.target;
        next = startOffset + (deletes ? 0 : this.data?.length ?? 0);
        out = [{ startContainer: range.startContainer, endContainer: range.endContainer, startOffset, endOffset, collapsed: startOffset === endOffset }];
    }
    told.set(this, out);
    return out;
};

// Compose also puts the cursor where its text has it while the field is shorter already, as after deleting everything;
// browsers refuse that, and the text field would never take a key again.
const select = Selection.prototype.setBaseAndExtent;
const room = node => node.nodeType === Node.TEXT_NODE ? node.length : node.childNodes.length;
Selection.prototype.setBaseAndExtent = function (from, start, to, end) {
    return select.call(this, from, Math.min(start, room(from)), to, Math.min(end, room(to)));
};

// And it hears of Enter before it has put in the letters typed just before, so a message could go out without its end.
// Enter waits those few frames.
const FRAMES = 3;
let settling = 0, held;
const settle = () => {
    if (--settling > 0) return requestAnimationFrame(settle);
    const enter = held;
    held = undefined;
    if (enter?.target.isConnected) enter.target.dispatchEvent(new KeyboardEvent('keydown', enter.init));
};
addEventListener('beforeinput', () => {
    if (settling === 0) requestAnimationFrame(settle);
    settling = FRAMES;
}, true);
addEventListener('keydown', event => {
    if (event.key !== 'Enter' || event.isComposing || settling === 0) return;
    event.preventDefault();
    event.stopImmediatePropagation();
    const { key, code, keyCode, location, shiftKey, ctrlKey, altKey, metaKey } = event;
    held = { target: event.composedPath()[0], init: { key, code, keyCode, which: keyCode, location, shiftKey, ctrlKey, altKey, metaKey, bubbles: true, cancelable: true, composed: true } };
}, true);

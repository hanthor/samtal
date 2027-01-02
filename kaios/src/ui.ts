// Screens, soft keys and the D-pad. A KaiOS phone has no pointer: every action is a key.

export interface Key {
  label: string;
  run: () => void;
}

export interface Screen {
  title: string;
  left?: Key;
  ok?: Key;
  right?: Key;
  /** The phone's green and red keys. */
  call?: Key;
  end?: Key;
  /** Goes one level up. Screens without it leave Back to the system, which closes the app. */
  back?: () => void;
  /** Called when another screen takes this one's place. */
  leave?: () => void;
  /** Keys the screen takes for itself, ahead of the usual ones, when nothing is being typed; true when it did. */
  key?: (key: string) => boolean;
  render: (root: HTMLElement) => void;
}

const $ = (id: string) => document.getElementById(id)!;
let current: Screen;
let ended = false;

/** KaiOS, whose Back key closes an app that doesn't take it. */
export const kaios = () => "b2g" in navigator;
/** How long a second press of End still closes the app. */
const AGAIN_MILLIS = 3000;
/** A second Back so soon after one that went a level up is not meant to leave the app. */
const SETTLE_MILLIS = 600;
let endAt = -AGAIN_MILLIS;
let endHeld = false;
let backAt = -SETTLE_MILLIS;
let hinting: ReturnType<typeof setTimeout> | undefined;

/** A few words in place of the title, for a moment. */
export function hint(text: string): void {
  clearTimeout(hinting);
  $("title").textContent = text;
  hinting = setTimeout(() => ($("title").textContent = current.title), 3000);
}

export function el<K extends keyof HTMLElementTagNameMap>(
  tag: K,
  props: Partial<HTMLElementTagNameMap[K]> = {},
  ...children: (Node | string)[]
): HTMLElementTagNameMap[K] {
  const node = Object.assign(document.createElement(tag), props);
  node.append(...children);
  return node;
}

/** Shows a screen that no other takes the place of, whatever was still on its way to one. */
export function showLast(screen: Screen): void {
  show(screen);
  ended = true;
}

export function show(screen: Screen): void {
  if (ended) return;
  const before = current;
  current = screen;
  if (before !== screen) before?.leave?.();
  $("title").textContent = screen.title;
  const root = $("screen");
  root.replaceChildren();
  screen.render(root);
  labels();
  if (!root.contains(document.activeElement)) focusables()[0]?.focus();
}

/** Redraws the screen in place, keeping the focused row and what is typed. */
export function redraw(screen: Screen): void {
  if (current !== screen) return;
  const root = $("screen");
  const focused = (document.activeElement as HTMLElement | null)?.dataset.id;
  const scroll = root.scrollTop;
  root.replaceChildren();
  screen.render(root);
  root.scrollTop = scroll;
  if (focused) root.querySelector<HTMLElement>(`[data-id="${CSS.escape(focused)}"]`)?.focus();
  if (!root.contains(document.activeElement)) focusables()[0]?.focus();
}

export function isShowing(screen: Screen): boolean {
  return current === screen;
}

export function retitle(screen: Screen, title: string): void {
  screen.title = title;
  if (current === screen) $("title").textContent = title;
}

/** Renames the soft keys, for a screen whose keys depend on what has the focus. */
export function labels(): void {
  if (!current) return;
  $("sk-left").textContent = current.left?.label ?? "";
  $("sk-ok").textContent = current.ok?.label ?? "";
  $("sk-right").textContent = current.right?.label ?? "";
}

const FOCUSABLE = "input, .row, .msg, .cell";

function focusables(): HTMLElement[] {
  return [...$("screen").querySelectorAll<HTMLElement>(FOCUSABLE)];
}

/**
 * The focusable one step from this one, walked to rather than listed: a long chat has hundreds
 * of messages, and listing them all to find the next one made every D-pad press pay for the
 * whole timeline (modelled 1-8ms a press on a phone, the purest input latency there is). The
 * walk visits only what lies between the two, in the same document order the list had.
 */
function neighbour(active: HTMLElement, step: number): HTMLElement | null | undefined {
  const root = $("screen");
  if (!root.contains(active) || !active.matches(FOCUSABLE)) return undefined;
  const walker = document.createTreeWalker(root, NodeFilter.SHOW_ELEMENT, {
    acceptNode: (node) => ((node as Element).matches(FOCUSABLE) ? NodeFilter.FILTER_ACCEPT : NodeFilter.FILTER_SKIP),
  });
  walker.currentNode = active;
  return (step > 0 ? walker.nextNode() : walker.previousNode()) as HTMLElement | null;
}

function move(step: number): void {
  const active = document.activeElement as HTMLElement;
  // A message longer than the screen is read through before the focus leaves it.
  if (active.classList.contains("msg")) {
    const box = active.parentElement!;
    const outer = box.getBoundingClientRect();
    const inner = active.getBoundingClientRect();
    const beyond = step > 0 ? inner.bottom - outer.bottom : outer.top - inner.top;
    if (beyond > 1) {
      box.scrollTop += step * Math.min(beyond + 4, box.clientHeight * 0.75);
      return;
    }
  }
  const walked = neighbour(active, step);
  // Nothing walked to is the end of the list, where the press stays; only a focus outside the
  // list (nowhere the screens put it) still needs the list itself.
  const items = walked === undefined ? focusables() : undefined;
  const next = items ? items[Math.max(0, Math.min(items.length - 1, items.indexOf(active) + step))] : walked;
  if (!next || next === active) return;
  next.focus({ preventScroll: true });
  // A long one is entered at the near end.
  const long = next.offsetHeight > next.parentElement!.clientHeight && next.classList.contains("msg");
  next.scrollIntoView({ block: long ? (step > 0 ? "start" : "end") : "nearest" });
}

document.addEventListener("focusin", labels);

// On a desktop the function keys F1 and F2 stand in for the soft keys.
const LEFT = ["SoftLeft", "F1"];
const RIGHT = ["SoftRight", "F2"];
// The TCL Flip 4's centre key is reported to send MicrophoneToggle instead of Enter.
const OK = ["Enter", "MicrophoneToggle"];

document.addEventListener("keydown", (event) => {
  const { key } = event;
  const typing = document.activeElement instanceof HTMLInputElement;
  if (!typing && current.key?.(key)) {
    // The screen's own.
  } else if (key === "ArrowUp" || key === "ArrowDown") {
    move(key === "ArrowUp" ? -1 : 1);
  } else if (LEFT.includes(key)) {
    current.left?.run();
  } else if (RIGHT.includes(key)) {
    current.right?.run();
  } else if (OK.includes(key)) {
    current.ok?.run();
  } else if (key === "Call" && current.call) {
    current.call.run();
  } else if (key === "EndCall" && current.end) {
    endHeld = true;
    current.end.run();
  } else if (key === "EndCall" && kaios()) {
    // End closes the app outright unless the press is taken. The first one is; a second one soon after is not.
    if (!event.repeat) {
      if (performance.now() - endAt < AGAIN_MILLIS) return;
      endAt = performance.now();
      endHeld = true;
      hint("Press End again to close");
    }
  } else if (key === "Escape" || key === "GoBack" || (key === "Backspace" && !(typing && (document.activeElement as HTMLInputElement).value))) {
    // With nowhere to go back to, KaiOS takes the key: it goes to the home screen and the app runs on.
    if (current.back) {
      backAt = performance.now();
      current.back();
    } else if (!kaios() || performance.now() - backAt >= SETTLE_MILLIS) return;
  } else {
    // Typing while a message has the focus starts in the message box; the key itself is left to land there.
    if (key.length === 1 && !typing && !event.ctrlKey && !event.altKey && !event.metaKey) {
      $("screen").querySelector<HTMLInputElement>(".composer input")?.focus();
    }
    return;
  }
  event.preventDefault();
});

// The system acts on the release too.
document.addEventListener("keyup", (event) => {
  if (event.key !== "EndCall" || !endHeld) return;
  endHeld = false;
  event.preventDefault();
});

// The labels can be clicked too, for a browser that keeps the soft keys for itself.
$("sk-left").onclick = () => current.left?.run();
$("sk-ok").onclick = () => current.ok?.run();
$("sk-right").onclick = () => current.right?.run();
// A click on a label must not take the focus from the field or row that the action is about.
$("softkeys").onmousedown = (event) => event.preventDefault();

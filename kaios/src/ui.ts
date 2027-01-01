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
  /** Goes one level up. Screens without it leave Back to the system, which closes the app. */
  back?: () => void;
  /** The phone's green and red keys. */
  call?: () => void;
  hangUp?: () => void;
  render: (root: HTMLElement) => void;
  /** Once it is on the page: what to focus and where to scroll to. */
  shown?: () => void;
}

const $ = (id: string) => document.getElementById(id)!;
let current: Screen;
/** A call lies over every other screen. What is shown meanwhile waits below it. */
let over: Screen | undefined;
const top = () => over ?? current;

export function el<K extends keyof HTMLElementTagNameMap>(
  tag: K,
  props: Partial<HTMLElementTagNameMap[K]> = {},
  ...children: (Node | string)[]
): HTMLElementTagNameMap[K] {
  const node = Object.assign(document.createElement(tag), props);
  node.append(...children);
  return node;
}

export function show(screen: Screen): void {
  current = screen;
  if (!over) paint(screen);
}

/** Lays a screen over the others, or with none takes it away again. */
export function cover(screen?: Screen): void {
  const covered = over;
  over = screen;
  if (screen) {
    if (!covered) below = document.activeElement as HTMLElement | null;
    return paint(screen);
  }
  paint(current);
  const id = below?.dataset.id;
  if (below?.isConnected) below.focus();
  else if (id) $("screen").querySelector<HTMLElement>(`[data-id="${CSS.escape(id)}"]`)?.focus();
}
let below: HTMLElement | null = null;

function paint(screen: Screen): void {
  $("title").textContent = screen.title;
  const root = $("screen");
  root.replaceChildren();
  screen.render(root);
  labels();
  if (!root.contains(document.activeElement)) focusables()[0]?.focus();
  screen.shown?.();
}

/** Redraws the screen in place, keeping the focused row and what is typed. */
export function redraw(screen: Screen): void {
  if (top() !== screen) return;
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
  return top() === screen;
}

function labels(): void {
  $("sk-left").textContent = top().left?.label ?? "";
  $("sk-ok").textContent = top().ok?.label ?? "";
  $("sk-right").textContent = top().right?.label ?? "";
}

function focusables(): HTMLElement[] {
  return [...$("screen").querySelectorAll<HTMLElement>("input, .row, .msg")];
}

/** Scrolls through a focused item that is taller than the screen. False once its end that way is in view. */
function scrollWithin(item: HTMLElement | null, step: number): boolean {
  const view = item?.closest(".chat") ?? $("screen");
  if (!item || !view.contains(item)) return false;
  const inner = item.getBoundingClientRect();
  const outer = view.getBoundingClientRect();
  const hidden = step > 0 ? inner.bottom - outer.bottom : outer.top - inner.top;
  if (hidden <= 1) return false;
  // A line or two stays in view, to read on from.
  view.scrollTop += step * Math.min(hidden, outer.height - 40);
  return true;
}

function move(step: number): void {
  const items = focusables();
  if (scrollWithin(document.activeElement as HTMLElement | null, step)) return;
  const at = items.indexOf(document.activeElement as HTMLElement);
  const next = items[Math.max(0, Math.min(items.length - 1, at + step))];
  next?.focus();
  next?.scrollIntoView({ block: "nearest" });
}

// On a desktop the function keys F1 and F2 stand in for the soft keys.
const LEFT = ["SoftLeft", "F1"];
const RIGHT = ["SoftRight", "F2"];
// The TCL Flip 4's centre key is reported to send MicrophoneToggle instead of Enter.
const OK = ["Enter", "MicrophoneToggle"];

document.addEventListener("keydown", (event) => {
  const { key } = event;
  const typing = document.activeElement instanceof HTMLInputElement;
  if (key === "ArrowUp" || key === "ArrowDown") {
    move(key === "ArrowUp" ? -1 : 1);
  } else if (LEFT.includes(key)) {
    top().left?.run();
  } else if (RIGHT.includes(key)) {
    top().right?.run();
  } else if (OK.includes(key)) {
    top().ok?.run();
  } else if (key === "Call" && top().call) {
    top().call!();
  } else if (key === "EndCall" && top().hangUp) {
    top().hangUp!();
  } else if (key === "Escape" || key === "GoBack" || (key === "Backspace" && !(typing && (document.activeElement as HTMLInputElement).value))) {
    const { back } = top();
    if (!back) return;
    back();
  } else {
    return;
  }
  event.preventDefault();
});

// The labels can be clicked too, for a browser that keeps the soft keys for itself.
$("sk-left").onclick = () => top().left?.run();
$("sk-ok").onclick = () => top().ok?.run();
$("sk-right").onclick = () => top().right?.run();
// A click on a label must not take the focus from the field or row that the action is about.
$("softkeys").onmousedown = (event) => event.preventDefault();

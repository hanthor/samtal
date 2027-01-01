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
  render: (root: HTMLElement) => void;
}

const $ = (id: string) => document.getElementById(id)!;
let current: Screen;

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

function labels(): void {
  $("sk-left").textContent = current.left?.label ?? "";
  $("sk-ok").textContent = current.ok?.label ?? "";
  $("sk-right").textContent = current.right?.label ?? "";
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
    current.left?.run();
  } else if (RIGHT.includes(key)) {
    current.right?.run();
  } else if (OK.includes(key)) {
    current.ok?.run();
  } else if (key === "Escape" || key === "GoBack" || (key === "Backspace" && !(typing && (document.activeElement as HTMLInputElement).value))) {
    if (!current.back) return;
    current.back();
  } else {
    return;
  }
  event.preventDefault();
});

// The labels can be clicked too, for a browser that keeps the soft keys for itself.
$("sk-left").onclick = () => current.left?.run();
$("sk-ok").onclick = () => current.ok?.run();
$("sk-right").onclick = () => current.right?.run();
// A click on a label must not take the focus from the field or row that the action is about.
$("softkeys").onmousedown = (event) => event.preventDefault();

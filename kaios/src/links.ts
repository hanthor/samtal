// The web addresses in a message, and opening one in the phone's browser. Only http and https: a message is not to
// start anything else on the phone. No SDK here.

const MOST = 9;

/** The address as the browser will read it, or nothing where it isn't a web address. */
function web(text: string): string | undefined {
  try {
    const url = new URL(text);
    return url.protocol === "http:" || url.protocol === "https:" ? url.href : undefined;
  } catch {
    return undefined;
  }
}

/** Without the punctuation of the sentence around it, and without a bracket that it didn't open itself. */
function trimmed(text: string): string {
  const pairs: Record<string, string> = { ")": "(", "]": "[", "}": "{" };
  for (;;) {
    const last = text.at(-1)!;
    const open = pairs[last];
    if (/[.,;:!?*_~]/.test(last) || (open && text.split(open).length < text.split(last).length)) text = text.slice(0, -1);
    else return text;
  }
}

const entities: Record<string, string> = { amp: "&", lt: "<", gt: ">", quot: '"', "#39": "'" };

/** From a message's words, and from its formatted form, where a link can hide behind other words. */
export function linksOf(text: string, html = ""): string[] {
  const written = (text.match(/\bhttps?:\/\/[^\s<>"`]+/gi) ?? []).map(trimmed);
  const hidden = [...html.replace(/<mx-reply>[\s\S]*?<\/mx-reply>/g, "").matchAll(/<a\s[^>]*?href\s*=\s*(?:"([^"]*)"|'([^']*)')/gi)]
    .map((match) => (match[1] ?? match[2]).replace(/&(amp|lt|gt|quot|#39);/g, (_, name) => entities[name]))
    // A mention is a link to the person, not something to open.
    .filter((href) => !href.startsWith("https://matrix.to/"));
  return [...new Set([...written, ...hidden].flatMap((one) => web(one) ?? []))].slice(0, MOST);
}

type Activity = new (name: string, data: object) => { start: () => Promise<unknown> };

/** Has to come from a key press. KaiOS asks its browser with an activity; elsewhere it is a new window. */
export function openLink(url: string): void {
  if (!web(url)) return;
  const window_ = () => void window.open(url, "_blank", "noopener,noreferrer");
  const activity = (window as { WebActivity?: Activity }).WebActivity;
  if (!activity) return window_();
  new activity("view", { type: "url", url }).start().catch(window_);
}

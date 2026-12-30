// SRV-1, BPR-1. The same rules as HomeserverDiscovery.kt and Beeper.kt.

const validServerName = (name: string) => name !== "" && !/[\s/?#@]/.test(name);

export function serverNameFromMxid(value: string): string | null {
  const input = value.trim();
  if (input.startsWith("@")) {
    const colon = input.indexOf(":", 1);
    if (colon < 2 || colon === input.length - 1) return null;
    const name = input.slice(colon + 1);
    return validServerName(name) ? name : null;
  }
  // Without the "@", only a dotted suffix that is not a port counts.
  const colon = input.lastIndexOf(":");
  if (colon > 0 && !input.includes("/")) {
    const suffix = input.slice(colon + 1);
    if (suffix.includes(".") && !/^\d+$/.test(suffix) && validServerName(suffix)) return suffix;
  }
  return null;
}

export function namesServer(value: string): boolean {
  const input = value.trim();
  if (serverNameFromMxid(input) !== null) return true;
  if (input.startsWith("@")) return false;
  return input.includes("://") || (/[.:]/.test(input) && validServerName(input.split("/")[0]));
}

export function typedMxid(value: string): string | null {
  const input = value.trim();
  return serverNameFromMxid(input) === null ? null : `@${input.replace(/^@/, "")}`;
}

export function effectiveServerInput(homeserver: string, user: string): string {
  return homeserver.trim() || (serverNameFromMxid(user) ?? "");
}

export function isBeeper(server: string): boolean {
  const typed = server.trim();
  const name = serverNameFromMxid(typed) ?? typed;
  try {
    const host = new URL(name.includes("://") ? name : `https://${name}`).hostname.toLowerCase();
    return host === "beeper.com" || host.endsWith(".beeper.com");
  } catch {
    return false;
  }
}

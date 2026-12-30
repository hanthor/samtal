// BPR-2: signing in with the code that Beeper emails. None of this is a published interface: Beeper's own apps and
// `bbctl` use it, and it can change or go away at any time. The same rules as Beeper.kt.

export const BEEPER_HOMESERVER = "https://matrix.beeper.com";
const API = "https://api.beeper.com";
// Not a secret: it is what every client of the sign-in service sends.
const AUTH = "Bearer BEEPER-PRIVATE-API-PLEASE-DONT-USE";
const APP = { appType: "samtal", onlyExistingAccounts: true };

export type Post = (path: string, body: object) => Promise<{ status: number; body: string }>;

export const postToBeeper: Post = async (path, body) => {
  try {
    const response = await fetch(API + path, {
      method: "POST",
      headers: { Authorization: AUTH, Accept: "application/json", "Content-Type": "application/json" },
      body: JSON.stringify(body),
      // The authorization is for this address and no other.
      redirect: "error",
      signal: AbortSignal.timeout(20_000),
    });
    return { status: response.status, body: await response.text() };
  } catch {
    throw new Error("Beeper couldn't be reached.");
  }
};

function json(text: string): Record<string, unknown> | null {
  try {
    const value: unknown = JSON.parse(text);
    return typeof value === "object" ? (value as Record<string, unknown>) : null;
  } catch {
    return null;
  }
}

const ok = (status: number) => status >= 200 && status < 300;

export type CodeSent = { request: string } | "noAccount" | "failed";

export async function sendCode(email: string, post: Post = postToBeeper): Promise<CodeSent> {
  const started = await post("/user/login", {});
  const login = ok(started.status) ? json(started.body) : null;
  const request = login?.request;
  if (typeof request !== "string" || !request.trim()) return "failed";
  // Without a list the service is taken at its word that a code can be sent.
  if (Array.isArray(login!.type) && !login!.type.includes("email")) return "failed";
  const sent = await post("/user/login/email", { request, email: email.trim(), ...APP });
  if (ok(sent.status)) return { request };
  return sent.status === 404 ? "noAccount" : "failed";
}

export type CodeAnswer = { token: string } | { triesLeft: number } | "spent" | "failed";

export async function answerCode(request: string, code: string, post: Post = postToBeeper): Promise<CodeAnswer> {
  const { status, body } = await post("/user/login/response", { request, response: code.trim(), ...APP });
  const answer = json(body);
  if (ok(status)) return typeof answer?.token === "string" && answer.token.trim() ? { token: answer.token } : "spent";
  // Beeper itself is in trouble: the code may still be good.
  if (status >= 500) return "failed";
  const left = Number(answer?.retries ?? 0);
  return status === 403 && left > 0 ? { triesLeft: left } : "spent";
}

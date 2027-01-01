// The signed-in session. Apart from matrix.ts so that the first screen can read it without loading matrix-js-sdk.

export interface Session {
  baseUrl: string;
  userId: string;
  deviceId: string;
  accessToken: string;
}

export const SESSION = "samtal.session";

export function savedSession(): Session | undefined {
  const json = localStorage.getItem(SESSION);
  return json ? (JSON.parse(json) as Session) : undefined;
}

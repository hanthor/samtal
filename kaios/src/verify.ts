// Verifying this phone by comparing emojis with a device that is already signed in.

import type { MatrixClient } from "matrix-js-sdk";
import {
  type ShowSasCallbacks,
  VerificationPhase,
  VerificationRequestEvent,
  VerifierEvent,
} from "matrix-js-sdk/lib/crypto-api";

export interface Verification {
  cancel(): void;
}

export async function verifyWithDevice(
  client: MatrixClient,
  on: { compare(sas: ShowSasCallbacks): void; done(): void; failed(why: string): void },
): Promise<Verification> {
  const request = await client.getCrypto()!.requestOwnUserVerification();
  let running = false;
  let over = false;
  const finish = (report: () => void) => {
    if (over) return;
    over = true;
    request.off(VerificationRequestEvent.Change, change);
    report();
  };
  const fail = () => finish(() => on.failed("Verification was cancelled or did not match."));
  const change = async () => {
    if (request.phase === VerificationPhase.Cancelled) return fail();
    if (running || (request.phase !== VerificationPhase.Ready && request.phase !== VerificationPhase.Started)) return;
    running = true;
    try {
      // Whichever side starts first, both end up with a verifier.
      const verifier = request.verifier ?? (await request.startVerification("m.sas.v1"));
      verifier.on(VerifierEvent.ShowSas, (sas) => on.compare(sas));
      const early = verifier.getShowSasCallbacks();
      if (early) on.compare(early);
      await verifier.verify();
      await fetchBackupKey(client);
      finish(on.done);
    } catch {
      fail();
    }
  };
  request.on(VerificationRequestEvent.Change, change);
  void change();
  return {
    cancel: () => {
      over = true;
      request.off(VerificationRequestEvent.Change, change);
      void request.cancel().catch(() => {});
    },
  };
}

/** The other device sends the key for older messages shortly after verifying. */
async function fetchBackupKey(client: MatrixClient): Promise<void> {
  const crypto = client.getCrypto()!;
  for (let i = 0; i < 30; i++) {
    if (await crypto.getSessionBackupPrivateKey()) {
      await crypto.checkKeyBackupAndEnable();
      return;
    }
    await new Promise((resolve) => setTimeout(resolve, 1000));
  }
}

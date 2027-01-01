// Long runs of work give the keys a turn: a key press waits for one stretch of it, not for all of it.

const STRETCH = 100;
let since = 0;

const turn = () =>
  new Promise<void>((resolve) => {
    const channel = new MessageChannel();
    channel.port1.onmessage = () => {
      channel.port1.close();
      resolve();
    };
    channel.port2.postMessage(null);
  });

export async function breathe(): Promise<void> {
  if (performance.now() - since < STRETCH) return;
  await turn();
  since = performance.now();
}

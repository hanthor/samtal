// The call test page in Firefox 123, with its questions answered: everything a computer can do of it must pass.
import { firefox } from "playwright-core";
import { preview } from "vite";

const server = await preview({ root: new URL("..", import.meta.url).pathname, preview: { host: "127.0.0.1", port: 4318, strictPort: true } });
const browser = await firefox.launch({
  firefoxUserPrefs: {
    "media.navigator.streams.fake": true,
    "media.navigator.permission.disabled": true,
    "media.peerconnection.ice.loopback": true,
    "media.peerconnection.ice.obfuscate_host_addresses": false,
    "media.autoplay.default": 0,
  },
});
const page = await browser.newPage({ viewport: { width: 240, height: 320 }, deviceScaleFactor: 2 });
page.setDefaultTimeout(60_000);
const errors = [];
page.on("pageerror", (error) => errors.push(error.message));
let failed = false;
try {
  await page.goto("http://127.0.0.1:4318/calltest/index.html");
  await page.keyboard.press("Enter");
  // In the order asked: earpiece tone, media tone, own voice, ringer.
  for (const [question, answer] of [["Telephony tone.", "1"], ["Media tone.", "2"], ["Your voice.", "1"], ["Ringer tone.", "2"]]) {
    await page.locator(".ask", { hasText: question }).waitFor();
    await page.keyboard.press(answer);
  }
  await page.getByText("Summary (photograph this):").waitFor();
  await page.screenshot({ path: new URL("shots/calltest.png", import.meta.url).pathname });
  const text = await page.locator("#log").innerText();
  process.stdout.write(`${text}\n`);
  const bad = await page.locator("p.no").allInnerTexts();
  if (bad.length || errors.length || !/Loudest 0\.(?!000)/.test(text)) throw new Error(`Failed: ${[...bad, ...errors].join("; ")}`);
  process.stdout.write("✓ the call test page passes on this computer\n");
} catch (error) {
  console.error(error, await page.locator("#log").innerText().catch(() => ""), errors);
  failed = true;
}
await browser.close();
server.httpServer.close();
process.exit(failed ? 1 : 0);

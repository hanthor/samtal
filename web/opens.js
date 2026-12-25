// Opens the built web app and sees that the welcome screen comes up without an error:
// node web/opens.js <folder of the built site> [screenshot]. Needs Playwright.
// With CHROME set, in that browser instead of Playwright's own.
const { chromium } = require('playwright-core');
const { execSync } = require('child_process');
const http = require('http'), fs = require('fs'), path = require('path');

// Not at the top of its host, as on GitHub Pages.
const BASE = '/samtal/';
const [folder, picture] = process.argv.slice(2);
const types = { '.html': 'text/html', '.js': 'text/javascript', '.wasm': 'application/wasm', '.json': 'application/json', '.svg': 'image/svg+xml' };
const site = http.createServer((request, answer) => {
    const asked = path.normalize(decodeURIComponent(new URL(request.url, 'http://site').pathname));
    const file = path.join(folder, asked.slice(BASE.length).replace(/^$|\/$/, '/index.html'));
    if (!asked.startsWith(BASE) || !fs.existsSync(file)) return answer.writeHead(404).end();
    answer.writeHead(200, { 'Content-Type': types[path.extname(file)] ?? 'application/octet-stream' });
    fs.createReadStream(file).pipe(answer);
});

(async () => {
    await new Promise(ready => site.listen(0, '127.0.0.1', ready));
    const home = `http://127.0.0.1:${site.address().port}${BASE}`;
    const browser = await chromium.launch({
        executablePath: process.env.CHROME ? execSync(`command -v ${process.env.CHROME}`).toString().trim() : undefined,
        // Compose draws with WebGL, which Chrome no longer does without a graphics card unless told to.
        args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader'],
    });
    const page = await browser.newPage({ viewport: { width: 1200, height: 800 }, locale: 'en-US' });
    const problems = [];
    page.on('pageerror', error => problems.push(`${error.stack ?? error}`));
    page.on('response', response => { if (response.status() >= 400 && !response.url().endsWith('/favicon.ico')) problems.push(`${response.status()} ${response.url()}`); });
    page.on('request', request => { if (/^https?:/.test(request.url()) && !request.url().startsWith(home)) problems.push(`asked another site: ${request.url()}`); });
    try {
        await page.goto(home);
        // It goes away once the texts and fonts are there and the app is about to draw.
        await page.waitForSelector('#starting', { state: 'detached', timeout: 90_000 });
        await page.getByText('Get started').waitFor({ state: 'attached', timeout: 30_000 });
        await page.waitForTimeout(3_000);
    } catch (error) {
        problems.push(`${error}`, `on screen: ${await page.locator('body').innerText().catch(() => '')}`);
    }
    if (picture) await page.screenshot({ path: picture });
    await browser.close();
    site.close();
    for (const file of ['notices.txt', 'LICENSE.txt']) if (!fs.existsSync(path.join(folder, file))) problems.push(`${file} is missing`);
    if (problems.length > 0) {
        console.error(problems.join('\n'));
        process.exit(1);
    }
    console.log('The welcome screen is there.');
})();

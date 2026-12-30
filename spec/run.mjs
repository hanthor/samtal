#!/usr/bin/env node
// Runs spec/vectors against a client written in JavaScript: node spec/run.mjs path/to/adapter.mjs [--strict]
// The adapter's default export maps a function name to (input) => output (or a promise of it); see README.md.
import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { isDeepStrictEqual } from 'node:util';

const args = process.argv.slice(2);
const strict = args.includes('--strict');
const path = args.find((arg) => !arg.startsWith('--'));
if (!path) {
  console.error('usage: node spec/run.mjs adapter.mjs [--strict]');
  process.exit(2);
}
const adapter = (await import(pathToFileURL(resolve(path)))).default;
const vectors = join(dirname(fileURLToPath(import.meta.url)), 'vectors');

let passed = 0;
let failed = 0;
const missing = new Map();
for (const file of readdirSync(vectors).filter((name) => name.endsWith('.json')).sort()) {
  for (const { name, fn, in: input, out } of JSON.parse(readFileSync(join(vectors, file), 'utf8'))) {
    if (!Object.hasOwn(adapter, fn)) {
      missing.set(fn, (missing.get(fn) ?? 0) + 1);
      continue;
    }
    try {
      // Through JSON, so that undefined and class instances compare as what they say.
      const got = JSON.parse(JSON.stringify((await adapter[fn](structuredClone(input))) ?? null));
      if (isDeepStrictEqual(got, out)) passed++;
      else {
        failed++;
        console.error(`FAIL ${file}: ${name}\n  expected ${JSON.stringify(out)}\n  got      ${JSON.stringify(got)}`);
      }
    } catch (error) {
      failed++;
      console.error(`FAIL ${file}: ${name}\n  threw ${error?.stack ?? error}`);
    }
  }
}
const left = [...missing.values()].reduce((sum, count) => sum + count, 0);
if (left) console.log(`Not done yet: ${[...missing].map(([fn, count]) => `${fn} (${count})`).join(', ')}`);
console.log(`${passed} passed, ${failed} failed, ${left} not done`);
process.exit(failed || (strict && left) ? 1 : 0);

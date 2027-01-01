// The kept Intl formatters in resources/intl.js give the same answers as the fresh one every
// call used to make, in every language the app speaks: node --test web/intl.test.mjs
import assert from 'node:assert/strict';
import { test } from 'node:test';

import * as intl from './app/src/wasmJsMain/resources/intl.js';

// Platform.kt's LANGUAGES, and one more with richer plurals than any of them.
const LANGUAGES = ['en', 'de', 'fr', 'ru', 'sv', 'zh-CN', 'ar'];
// Midnights, a leap day, both DST turns, a year boundary: the local zone decides the answers,
// and both sides are asked in it, so this holds wherever it runs.
const AT = [0, 951_782_400_000, 1_767_225_600_000, 1_772_953_200_000, 1_793_512_800_000, 1_798_761_600_000];

const fresh = {
    pluralForm: (language, count) => new Intl.PluralRules(language).select(count),
    time: (language, at) => new Intl.DateTimeFormat(language, { hour: 'numeric', minute: '2-digit' }).format(at),
    weekday: (language, at) => new Intl.DateTimeFormat(language, { weekday: 'short' }).format(at),
    date: (language, at, year) => new Intl.DateTimeFormat(language,
        year ? { year: 'numeric', month: 'short', day: 'numeric' } : { month: 'short', day: 'numeric' }).format(at),
    longDate: (language, at) => new Intl.DateTimeFormat(language, { weekday: 'long', month: 'short', day: 'numeric' }).format(at),
    ago: (language, count, unit) => new Intl.RelativeTimeFormat(language, { style: 'short' }).format(-count, unit),
    size: (language, value, unit) => new Intl.NumberFormat(language,
        { style: 'unit', unit, unitDisplay: unit === 'byte' ? 'long' : 'short', maximumFractionDigits: 1 }).format(value),
    regionName: (language, region) => {
        try { return new Intl.DisplayNames([language], { type: 'region' }).of(region) ?? ''; } catch { return ''; }
    },
    // As emojiCount was before the gate and the kept Segmenter.
    emojiCount: (text) => {
        const parts = [...new Intl.Segmenter().segment(text)].map(part => part.segment).filter(part => part.trim());
        return parts.length <= 3 && parts.every(part => /\p{Emoji_Presentation}|\p{Extended_Pictographic}\uFE0F?|\p{Regional_Indicator}{2}/u.test(part)) ? parts.length : 0;
    },
};

test('every format matches a fresh formatter, language after language', () => {
    // Twice round, interleaved: a kept formatter must not answer in another language, or with
    // another kind's options, the second time it is asked.
    for (let round = 0; round < 2; round++) {
        for (const language of LANGUAGES) {
            for (let count = 0; count <= 30; count++) {
                assert.equal(intl.pluralForm(language, count), fresh.pluralForm(language, count), `${language} plural ${count}`);
            }
            for (const at of AT) {
                assert.equal(intl.time(language, at), fresh.time(language, at), `${language} time ${at}`);
                assert.equal(intl.weekday(language, at), fresh.weekday(language, at), `${language} weekday ${at}`);
                assert.equal(intl.date(language, at, false), fresh.date(language, at, false), `${language} date ${at}`);
                assert.equal(intl.date(language, at, true), fresh.date(language, at, true), `${language} date+year ${at}`);
                assert.equal(intl.longDate(language, at), fresh.longDate(language, at), `${language} longDate ${at}`);
            }
            for (const unit of ['minute', 'hour', 'day']) {
                for (const count of [0, 1, 2, 5, 23]) {
                    assert.equal(intl.ago(language, count, unit), fresh.ago(language, count, unit), `${language} ago ${count} ${unit}`);
                }
            }
            for (const unit of ['byte', 'kilobyte', 'megabyte']) {
                for (const value of [0, 1, 12.3, 999.9, 1234.5]) {
                    assert.equal(intl.size(language, value, unit), fresh.size(language, value, unit), `${language} size ${value} ${unit}`);
                }
            }
            for (const region of ['US', 'DE', 'GB', 'IN', 'XX']) {
                assert.equal(intl.regionName(language, region), fresh.regionName(language, region), `${language} region ${region}`);
            }
        }
    }
    // A language or region the browser cannot make sense of is still just empty, not a throw,
    // and asking again after one still works.
    assert.equal(intl.regionName('not a language', 'US'), fresh.regionName('not a language', 'US'));
    assert.equal(intl.regionName('en', 'not a region'), fresh.regionName('en', 'not a region'));
    assert.equal(intl.regionName('en', 'US'), fresh.regionName('en', 'US'));
});

test('emojiCount matches the ungated Segmenter, plain ASCII included', () => {
    const texts = [
        '', ' ', 'ok thanks', 'hello there friend', 'yes, see you at 8', '1', '123', '#', '*', '1 2 3',
        '©', '©️', '®', '™️', '😀', '😀😀', '😀😀😀', '😀😀😀😀', '❤️', '👍🏽', '👨‍👩‍👧', '🏳️‍🌈',
        '🇺🇸', '🇺🇸🇬🇧', '1️⃣', '#️⃣', '😀 😀', '  😀  ', '😀a', 'a😀', 'héllo', 'naïve café', 'é', 'Å', 'Ω', '—', '…',
    ];
    for (let round = 0; round < 2; round++) {
        for (const text of texts) assert.equal(intl.emojiCount(text), fresh.emojiCount(text), JSON.stringify(text));
    }
});

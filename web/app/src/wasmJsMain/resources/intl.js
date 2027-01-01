// The browser's own formats, in the language picked when the app starts (Platform.kt).
//
// Making an Intl formatter resolves the language's data all over again, and that cost far more than
// formatting with one: measured in Node, a fresh DateTimeFormat/PluralRules/RelativeTimeFormat/
// NumberFormat took roughly 20-200x as long as formatting through a kept one, and these run for
// every row of the chat list, every message time and every plural. The language never changes
// after startup, so each kind is made once per language and kept; the answers are the same ones a
// fresh formatter gives, which web/intl.test.mjs checks against fresh ones in every language.
const formats = new Map();

function format(key, make) {
    let made = formats.get(key);
    if (!made) formats.set(key, made = make());
    return made;
}

export const pluralForm = (language, count) =>
    format(`plural/${language}`, () => new Intl.PluralRules(language)).select(count);

export const time = (language, at) =>
    format(`time/${language}`, () => new Intl.DateTimeFormat(language, { hour: 'numeric', minute: '2-digit' })).format(at);

export const weekday = (language, at) =>
    format(`weekday/${language}`, () => new Intl.DateTimeFormat(language, { weekday: 'short' })).format(at);

export const date = (language, at, year) =>
    format(`date${year ? 'Year' : ''}/${language}`, () => new Intl.DateTimeFormat(language,
        year ? { year: 'numeric', month: 'short', day: 'numeric' } : { month: 'short', day: 'numeric' })).format(at);

export const longDate = (language, at) =>
    format(`longDate/${language}`, () => new Intl.DateTimeFormat(language, { weekday: 'long', month: 'short', day: 'numeric' })).format(at);

export const ago = (language, count, unit) =>
    format(`ago/${language}`, () => new Intl.RelativeTimeFormat(language, { style: 'short' })).format(-count, unit);

export const size = (language, value, unit) =>
    format(`size/${language}/${unit}`, () => new Intl.NumberFormat(language,
        { style: 'unit', unit, unitDisplay: unit === 'byte' ? 'long' : 'short', maximumFractionDigits: 1 })).format(value);

export function regionName(language, region) {
    try {
        return format(`region/${language}`, () => new Intl.DisplayNames([language], { type: 'region' })).of(region) ?? '';
    } catch {
        return '';
    }
}

/** How many emoji [text] is made of when it is nothing but one to three of them, else 0. */
export function emojiCount(text) {
    // Nothing below © (U+00A9, the lowest emoji) can be one, and the variation selector that makes
    // a digit or © into one sits far above it, so plain ASCII words — most short messages, and
    // this runs for every bubble that scrolls into view — never build a Segmenter or split into
    // clusters only to be told they are not emoji. The phone app gates the same way (Expressive.kt).
    let maybe = false;
    for (const character of text) if (character >= '©') { maybe = true; break; }
    if (!maybe) return 0;
    const parts = [...format('segmenter', () => new Intl.Segmenter()).segment(text)]
        .map(part => part.segment).filter(part => part.trim());
    return parts.length <= 3 && parts.every(part => /\p{Emoji_Presentation}|\p{Extended_Pictographic}\uFE0F?|\p{Regional_Indicator}{2}/u.test(part)) ? parts.length : 0;
}

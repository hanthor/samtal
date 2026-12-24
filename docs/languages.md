# Languages

Samtal speaks English, German, Russian, Simplified Chinese, French and Swedish. It follows the phone's language, or
the one picked under Settings → Language, which Android keeps for Samtal alone.

## Where the texts are

- `app/src/main/res/values/strings.xml` holds every English text, grouped by the source file that shows it first.
- `app/src/main/res/values-de`, `-ru`, `-zh-rCN`, `-fr` and `-sv` hold the translations under the same names.

Code reads them with `str(R.string.name, …)`, or with `plural(R.plurals.name, count, …)` for a text with a number
(`AppText.kt`). Both work without a screen, in a worker or an enum's label.

## Adding or changing a text

1. Put the English text in `values/strings.xml`. Write whole sentences: pieces joined in code can't be put in another
   order. A number needs `<plurals>`; Russian has four forms.
2. Read it when it is shown. A text kept in a top-level `val` or an object stays in the old language.
3. Add the translations. Until then that text is shown in English, and lint warns.

A text whose English changes its meaning needs its translations changed too; nothing checks that.

## Adding a language

1. Copy `values/strings.xml` to `values-<language>/` and translate it, without the entries marked `translatable="false"`.
2. Add the language to `localeFilters` in `app/build.gradle.kts` and to `LanguagesTest`, which formats every text in
   every language and draws a few pages.

## What stays English

- Suggested replies: their rules only read English messages, so other messages get none.
- The words that find an emoji, and the phrases that set off an effect ("happy birthday").
- Developer options, the debug log and the licence notice.
- What Samtal sends to servers and other apps, such as the name of this session.

## State of the translations

They were drafted by an AI model and haven't been read by native speakers yet. The texts about recovery keys, identity
resets, verification and signing in matter most, since a wrong word there can cost someone their messages. Corrections
are welcome as pull requests to the files above.

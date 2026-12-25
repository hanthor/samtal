# Screens both apps draw

Kotlin sources that the phone app (`app/`) and the web app (`web/app/`) each compile as their own; this isn't a module.
Only what Jetpack Compose and Compose Multiplatform both have can be used here, so nothing from `android.*`.

What differs between the two has one name and two versions, in `app/src/main/java/dev/send/matrix/SharedPlatform.kt`
and `web/app/src/wasmJsMain/kotlin/Platform.kt`: `Picture`, `shown()`, `note()`, `listTimestamp()`,
`howLongAgo()`, `clockTime()`, `sinceBoot()`, `keptText()`, `keepText()`, `emojiSource()`, `ringMoves()`, `OnBack`, `rememberPageOpener()`, `ThisDeviceIcon`, `CallTheme` and the types a call screen is told of (`CallSound`, `CallTileId`). Texts are
`R.string` on both; the web app's `R` is made from the phone app's `strings.xml`.

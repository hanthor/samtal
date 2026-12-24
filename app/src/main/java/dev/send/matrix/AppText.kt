package dev.send.matrix

import android.annotation.SuppressLint
import android.content.Context
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes

/**
 * What Send says, in the language picked for it (Settings → Language) or the phone's. Read it when it is shown: a text
 * kept in a `val` that outlives the screen would stay in the old language after a change. The activities start over then.
 */
internal fun str(@StringRes id: Int, vararg args: Any): String = AppText.context.resources.run { if (args.isEmpty()) getString(id) else getString(id, *args) }

/** A text that names a number: [count] picks its form and is its first argument, [args] are the others. */
internal fun plural(@PluralsRes id: Int, count: Int, vararg args: Any): String = AppText.context.resources.getQuantityString(id, count, count, *args)

/** The application's context, for texts made where there is no other: view models, workers, enum labels. Set by [SendApplication]. */
@SuppressLint("StaticFieldLeak")
internal object AppText {
    lateinit var context: Context
}

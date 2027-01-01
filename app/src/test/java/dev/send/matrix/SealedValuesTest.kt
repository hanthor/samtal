package dev.send.matrix

import android.content.Context
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * A sealed value's move out of the session's preferences file into its own: the value survives the move,
 * the session's file stops carrying it, and a newer copy in its own file is never replaced by the older one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PlainApplication::class)
class SealedValuesTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val own: SharedPreferences get() = app.getSharedPreferences("sealed_drafts", Context.MODE_PRIVATE)
    private val session: SharedPreferences get() = app.getSharedPreferences(MatrixRepository.PREFS, Context.MODE_PRIVATE)

    @Test
    fun anOlderBuildsCopyMovesToItsOwnFileAsItIsRead() {
        session.edit().putString("sealed_drafts", "sealed by an older build").commit()
        assertEquals("sealed by an older build", sealedValue(own, session, "drafts"))
        assertEquals("kept in its own file now", "sealed by an older build", own.getString("value", null))
        assertNull("and gone from the session's file", session.getString("sealed_drafts", null))
        // Read again: the moved copy is what answers, and nothing moves back.
        assertEquals("sealed by an older build", sealedValue(own, session, "drafts"))
        assertNull(session.getString("sealed_drafts", null))
    }

    @Test
    fun theNewerCopyWinsAndTheStaleOneGoes() {
        own.edit().putString("value", "newer").commit()
        session.edit().putString("sealed_drafts", "older").commit()
        assertEquals("newer", sealedValue(own, session, "drafts"))
        assertEquals("newer", own.getString("value", null))
        assertNull("the stale copy does not linger to resurface", session.getString("sealed_drafts", null))
    }

    @Test
    fun nothingKeptIsNothingRead() {
        assertNull(sealedValue(own, session, "drafts"))
        assertNull(own.getString("value", null))
    }

    @Test
    fun everySealedNameIsOneSignOutClears() {
        // The names saveSealed/loadSealed are called with, widget included: a name missing here would
        // leave that value's file behind on sign-out.
        assertEquals(listOf("drafts", "unread_threads", "room_marks", "contact_names", "widget"), MatrixRepository.SEALED_NAMES)
    }
}

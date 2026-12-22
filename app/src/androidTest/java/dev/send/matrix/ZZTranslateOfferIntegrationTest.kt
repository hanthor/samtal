package dev.send.matrix

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Whether a conversation offers translations is kept on the local Synapse, beside its theme. */
@RunWith(AndroidJUnit4::class)
class ZZTranslateOfferIntegrationTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    private val repository get() = MatrixRepository.get(InstrumentationRegistry.getInstrumentation().targetContext)

    @Test
    fun theChoiceIsReadBackFromTheHomeserver() {
        composeRule.signInAsAliceIfNeeded()
        composeRule.waitUntil(60_000) { repository.account.value != null }
        // Account data takes any room; this one can't collide with another suite's.
        val room = "!translate-${System.currentTimeMillis()}:example.org"
        runBlocking {
            try {
                repository.setChatLook(room, ChatLook(ChatTheme.Teal))
                repository.setTranslateOffer(room, TranslateOffer.Always)
                assertEquals(ChatSettings(theme = "Teal", translate = TranslateOffer.Always), repository.refreshChatSettings()[room])
                repository.setTranslateOffer(room, TranslateOffer.Never)
                assertEquals(TranslateOffer.Never, repository.refreshChatSettings()[room]?.translate)
            } finally {
                repository.setChatLook(room, ChatLook(ChatTheme.Default))
                repository.setTranslateOffer(room, TranslateOffer.OnRequest)
            }
            assertNull(repository.refreshChatSettings()[room])
        }
    }
}

package dev.send.matrix

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.rules.ActivityScenarioRule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.Membership
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.SyncService

/** Disposable Synapse seeded by dev/matrix/seed-demo.sh, reached from the emulator. */
internal const val SYNAPSE_URL = "http://10.0.2.2:8008"
internal const val ALICE = "@alice:send.test"
internal const val BOB = "@bob:send.test"
internal const val DEMO_PASSWORD = "local-dev-password"

internal typealias SendComposeRule<A> = AndroidComposeTestRule<ActivityScenarioRule<A>, A>

/**
 * Joins [roomId] with a test client whose sync is running. The invite has to arrive through that sync first: a sync
 * response computed before the join (typically the slow initial one) but applied after it puts the room back to
 * "invited" for a moment, and a send in that moment fails with `SendQueueError(RoomNotJoined)`. Returns once the
 * client sees itself joined.
 */
internal suspend fun Client.joinWhenSynced(roomId: String): Room {
    withTimeout(60_000) {
        while (getRoom(roomId)?.use { true } != true) delay(100)
    }
    val room = joinRoomById(roomId)
    withTimeout(60_000) {
        while (room.membership() != Membership.JOINED) delay(100)
    }
    return room
}

/** Ends a test client's sync. Closing the service alone leaves it syncing for the rest of the test run. */
internal fun SyncService.stopAndClose() {
    runCatching { runBlocking(Dispatchers.IO) { stop() } }
    close()
}

/** Signs Alice in through the password form unless a session is already showing the conversation list. */
internal fun ComposeTestRule.signInAsAliceIfNeeded() {
    waitUntil(timeoutMillis = 60_000) {
        onAllNodesWithContentDescription("Search").fetchSemanticsNodes().isNotEmpty() ||
            onAllNodesWithText("Get started").fetchSemanticsNodes().isNotEmpty()
    }
    if (onAllNodesWithContentDescription("Search").fetchSemanticsNodes().isEmpty()) signInAsAlice()
}

/** Walks through setup from the welcome page to a filled-in password page. */
internal fun ComposeTestRule.enterPasswordSignIn(server: String, user: String, password: String) {
    onNodeWithText("Get started").performClick()
    onNodeWithText("Another server").performScrollTo().performClick()
    waitForIdle()
    onNode(hasSetTextAction()).performScrollTo().performTextInput(server)
    onNodeWithText("Next").performClick()
    onNodeWithText("Use username and password").performScrollTo().performClick()
    waitForIdle()
    onAllNodes(hasSetTextAction()).assertCountEquals(2)
    onAllNodes(hasSetTextAction()).get(0).performScrollTo().performTextInput(user)
    onAllNodes(hasSetTextAction()).get(1).performScrollTo().performTextInput(password)
}

/** The password page's button (the page before it has the same words as its title). */
internal val signInButton = hasText("Sign in") and hasClickAction()

/** Signs Alice in through setup's password page and waits for the conversation list. */
internal fun ComposeTestRule.signInAsAlice() {
    enterPasswordSignIn(SYNAPSE_URL, ALICE, DEMO_PASSWORD)
    onNode(signInButton).performClick()
    waitUntil(timeoutMillis = 60_000) {
        onAllNodesWithContentDescription("Search").fetchSemanticsNodes().isNotEmpty()
    }
}

package dev.send.matrix

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h914dp-420dpi")
class ListFiltersTest {
    @get:Rule val compose = createComposeRule()

    private fun room(name: String, unread: Int = 0, direct: Boolean = false) =
        MatrixRoom("!${name.lowercase()}:example.org", name, encrypted = true, direct = direct, lastMessage = "See you on Thursday", unreadCount = unread)

    private val rooms = listOf(room("Maya", direct = true), room("Rota", unread = 2), room("Design"), room("Icons"), room("Camping"))
    private val spaces = joinedSpaces(
        listOf(
            SpaceLevel("!work", "Work", 0, listOf("!rota:example.org", "!studio")),
            SpaceLevel("!studio", "Studio", 1, listOf("!design:example.org", "!icons:example.org")),
            SpaceLevel("!club", "Hiking club", 0, listOf("!camping:example.org")),
        ),
    )
    private val groups = ListGroups(spaces)

    private fun names(selection: FilterSelection) = rooms.filter { selection.matches(it, groups) }.map { it.name }
    private fun space(id: String) = ListFilter(FilterKind.Space, id, "")
    private fun state(state: StateFilter) = ListFilter(FilterKind.State, state.name, "")

    @Test
    fun aSpaceHoldsWhatItsInnerSpacesHold() {
        assertEquals(listOf("Rota", "Design", "Icons"), names(FilterSelection().toggle(space("!work"))))
        assertEquals(listOf("Design", "Icons"), names(FilterSelection().toggle(space("!studio"))))
        assertEquals(listOf("Camping"), names(FilterSelection().toggle(space("!club"))))
    }

    @Test
    fun oneFilterOfAKindAndAllKindsTogether() {
        val work = FilterSelection().toggle(space("!work"))
        assertEquals(listOf("Rota"), names(work.toggle(state(StateFilter.Unread))))
        assertEquals(listOf("Camping"), names(work.toggle(space("!club"))))
        assertTrue(work.toggle(space("!work")).isEmpty)
        assertEquals(rooms.map { it.name }, names(FilterSelection()))
    }

    @Test
    fun aSpaceThatIsGoneNoLongerFilters() {
        assertTrue(FilterSelection().toggle(space("!work")).among(ListGroups()).isEmpty)
        val unread = FilterSelection().toggle(state(StateFilter.Unread))
        assertEquals(unread, unread.toggle(space("!work")).among(ListGroups()))
    }

    @Test
    fun innerSpacesShowBesideTheirSpace() {
        fun labels(selection: FilterSelection) = groupFilters(groups, selection).map { it.label }
        assertEquals(listOf("Work", "Hiking club"), labels(FilterSelection()))
        assertEquals(listOf("Work", "Studio", "Hiking club"), labels(FilterSelection().toggle(space("!work"))))
        assertEquals(listOf("Work", "Studio", "Hiking club"), labels(FilterSelection().toggle(space("!studio"))))
    }

    @Composable
    private fun Home(groups: ListGroups = this.groups, rooms: List<MatrixRoom> = this.rooms) = HomeScreen(
        rooms = rooms, onOpen = {}, error = "", notice = "", creatingDirectRoom = false, onCreateDirectRoom = {}, onCreateGroup = { _, _ -> },
        onAccount = {}, onVerifyDevice = null, groups = groups,
    )

    @Test
    fun theChipsAboveTheListFilterIt() {
        compose.setContent { SendTheme(ThemeChoice.Light) { Home() } }
        saveScreenshot(compose, "filters-list")
        compose.onNodeWithText("Work").performClick()
        compose.onNodeWithText("Work").assertIsSelected()
        compose.onNodeWithText("Maya").assertDoesNotExist()
        compose.onNodeWithText("Design").assertIsDisplayed()
        saveScreenshot(compose, "filters-space")
        compose.onNodeWithText("Studio").performClick()
        compose.onNodeWithText("Rota").assertDoesNotExist()
        compose.onNodeWithText("Studio").performClick()
        compose.onNodeWithText("Maya").assertIsDisplayed()
    }

    @Test
    fun theSearchHasTheSameFiltersAndLeavesTheListsAlone() {
        compose.setContent { SendTheme(ThemeChoice.Dark) { Home() } }
        compose.onNodeWithText("Hiking club").performClick()
        compose.onNodeWithContentDescription("Search").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Hiking club").performScrollTo().assertIsSelected()
        saveScreenshot(compose, "filters-search")
        compose.onNodeWithText("Work").performScrollTo().performClick()
        compose.onNodeWithText("Unread").performScrollTo().performClick()
        compose.onNodeWithText("Rota").assertIsDisplayed()
        compose.onNodeWithText("Design").assertDoesNotExist()
        compose.onNodeWithContentDescription("Close search").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Camping").assertIsDisplayed()
        compose.onNodeWithText("Rota").assertDoesNotExist()
    }

    @Test
    fun withoutSpacesThereAreNoChips() {
        compose.setContent { SendTheme(ThemeChoice.Light) { Home(ListGroups()) } }
        compose.onNodeWithText("Maya").assertIsDisplayed()
        compose.onNodeWithText("Work").assertDoesNotExist()
    }
}

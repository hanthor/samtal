package dev.send.matrix

import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = PlainApplication::class, qualifiers = "w411dp-h914dp-420dpi")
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

    @Test
    fun pinnedStandFirstInRecencyOrderAndUnmarkedRoomsAreNotCopied() {
        val listed = listOf(
            room("Newest"), room("Pinned older").copy(pinned = true), room("Middle"),
            room("Pinned newest").copy(pinned = true), room("Archived").copy(archived = true),
        )
        assertEquals(
            listOf("Pinned older", "Pinned newest", "Newest", "Middle"),
            inboxConversations(listed, emptySet()).map { it.name },
        )
        // Marks that say nothing new leave the room itself, so publishing doesn't copy every conversation.
        val plain = room("Maya")
        assertTrue(RoomMarks().applyTo(plain) === plain)
        val labelled = RoomMarks(labels = mapOf(plain.id to setOf("family"))).applyTo(plain)
        assertEquals(setOf("family"), labelled.labels)
        assertTrue(RoomMarks(labels = mapOf(plain.id to setOf("family"))).applyTo(labelled) === labelled)
    }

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
    fun aSpaceSeenTwiceHoldsWhatEitherCopyHolds() {
        // The same space from two accounts, before merging: narrowing resolves it once, and must keep
        // holding what any copy holds, as scanning the spaces per conversation did.
        val twice = ListGroups(
            listOf(
                JoinedSpace("!work", "Work", setOf("!rota:example.org")),
                JoinedSpace("!work", "Work", setOf("!design:example.org")),
                JoinedSpace("!club", "Hiking club", setOf("!camping:example.org")),
            ),
        )
        val work = FilterSelection().toggle(space("!work"))
        assertEquals(listOf("Rota", "Design"), visibleConversations(rooms, "", work, twice).map { it.name })
        assertEquals(listOf("Rota", "Design"), rooms.filter { work.matches(it, twice) }.map { it.name })
        // A chosen space that is gone holds nothing, rather than everything.
        val gone = FilterSelection().toggle(space("!gone"))
        assertEquals(emptyList<String>(), visibleConversations(rooms, "", gone, twice).map { it.name })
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
    fun narrowingTheInboxByTypingAndFilters() {
        assertTrue("nothing typed, no filter: the inbox itself", visibleConversations(rooms, "  ", FilterSelection(), groups) === rooms)
        assertEquals(listOf("Maya"), visibleConversations(rooms, " may ", FilterSelection(), groups).map { it.name })
        val unread = FilterSelection().toggle(state(StateFilter.Unread))
        assertEquals(listOf("Rota"), visibleConversations(rooms, "", unread, groups).map { it.name })
        assertEquals(emptyList<String>(), visibleConversations(rooms, "maya", unread, groups).map { it.name })
        // A filter one account's copy matches is a match for the row.
        val labelledCopy = room("Maya").copy(alsoIn = listOf(room("Maya").copy(id = "!maya2:x", labels = setOf("family"))))
        val family = FilterSelection(mapOf(FilterKind.Label to "family"))
        assertEquals(listOf(labelledCopy), visibleConversations(listOf(labelledCopy), "", family, groups))
    }

    @Test
    fun searchableConversationsAreBuiltOnlyWhenWanted() {
        val maya = room("Maya", direct = true).copy(dmUserId = "@maya:x")
        val archived = room("Old").copy(archived = true)
        val trashed = room("Trash")
        val all = listOf(maya, archived, trashed, room("Rota", unread = 2))
        assertTrue(
            "search closed: no map of every conversation",
            searchableConversations(all, emptySet(), setOf(trashed.id), FilterSelection(), groups, wanted = false).isEmpty(),
        )
        assertEquals(
            "archived found, trashed and blocked not",
            setOf(archived.id, "!rota:example.org"),
            searchableConversations(all, setOf("@maya:x"), setOf(trashed.id), FilterSelection(), groups, wanted = true).keys,
        )
        val unread = FilterSelection().toggle(state(StateFilter.Unread))
        assertEquals(
            setOf("!rota:example.org"),
            searchableConversations(all, emptySet(), emptySet(), unread, groups, wanted = true).keys,
        )
    }

    @Test
    fun innerSpacesShowBesideTheirSpace() {
        fun labels(selection: FilterSelection) = groupFilters(groups, selection).map { it.label }
        assertEquals(listOf("Work", "Hiking club"), labels(FilterSelection()))
        assertEquals(listOf("Work", "Studio", "Hiking club"), labels(FilterSelection().toggle(space("!work"))))
        assertEquals(listOf("Work", "Studio", "Hiking club"), labels(FilterSelection().toggle(space("!studio"))))
    }

    private lateinit var backDispatcher: androidx.activity.OnBackPressedDispatcher

    @Composable
    private fun Home(groups: ListGroups = this.groups, rooms: List<MatrixRoom> = this.rooms) {
        backDispatcher = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
        HomeScreen(
            rooms = rooms, onOpen = {}, error = "", notice = "", creatingDirectRoom = false, onCreateDirectRoom = { _, _ -> }, onCreateGroup = { _, _, _ -> },
            onAccount = {}, onVerifyDevice = null, groups = groups,
        )
    }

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
    fun theFirstFilterShowsWithoutScrolling() {
        val many = List(30) { index -> rooms.first().copy(id = "!room$index:x", name = "Person $index") }
        var shown by androidx.compose.runtime.mutableStateOf(ListGroups())
        compose.setContent { SendTheme(ThemeChoice.Light) { Home(shown, many) } }
        compose.onNodeWithText("Person 0").assertIsDisplayed()
        compose.runOnIdle { shown = groups }
        compose.onNodeWithText("Work").assertIsDisplayed()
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

    private val labelled = rooms.map { room -> if (room.name in setOf("Maya", "Camping")) room.copy(labels = setOf("u.Family")) else room }
    private val answers = mutableListOf<String>()
    private val listActions = ConversationListActions(
        setArchived = { _, _ -> }, setPinned = { _, _ -> }, setUnread = { _, _ -> }, setMuted = { _, _ -> }, delete = {}, block = {},
        labels = LabelActions(
            set = { picked, add, remove -> answers += "set ${picked.map { it.name }} $add $remove" },
            change = { tag, settings -> answers += "change $tag $settings" },
            rename = { tag, name -> answers += "rename $tag $name" },
            delete = { tag -> answers += "delete $tag" },
        ),
    )

    @Composable
    private fun LabelledHome(settings: Map<String, LabelSettings> = emptyMap(), theme: ThemeChoice = ThemeChoice.Light) = SendTheme(theme) {
        val shown = labelled.map(RoomMarks(labelled.associate { it.id to it.labels }, settings)::applyTo)
        HomeScreen(
            rooms = shown, onOpen = {}, error = "", notice = "", creatingDirectRoom = false, onCreateDirectRoom = { _, _ -> }, onCreateGroup = { _, _, _ -> },
            onAccount = {}, onVerifyDevice = null, groups = ListGroups(spaces, listLabels(shown, settings)), listActions = listActions,
        )
    }

    @Test
    fun aHiddenLabelKeepsItsConversationsToItsChipAndTheSearch() {
        compose.setContent { LabelledHome(mapOf("u.Family" to LabelSettings(hidden = true))) }
        compose.onNodeWithText("Maya").assertDoesNotExist()
        compose.onNodeWithText("Rota").assertIsDisplayed()
        compose.onNodeWithText("Family").performClick()
        compose.onNodeWithText("Maya").assertIsDisplayed()
        compose.onNodeWithText("Rota").assertDoesNotExist()
        saveScreenshot(compose, "labels-chip")
        compose.onNodeWithText("Family").performClick()
        compose.onNodeWithText("Maya").assertDoesNotExist()
        compose.onNodeWithContentDescription("Search").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Maya").assertIsDisplayed()
    }

    /** The dialog's contents without its window: a text field in one never settles under Robolectric. */
    @Test
    fun conversationsGoUnderLabelsAndOut() {
        val chosen = labelled.take(2)
        val edits = LabelEdits(chosen, listLabels(labelled.map { if (it.name == "Icons") it.copy(labels = setOf("u.Pinboard")) else it }, emptyMap()))
        compose.setContent { SendTheme(ThemeChoice.Light) { androidx.compose.material3.Surface { LabelChoices(edits) } } }
        saveScreenshot(compose, "labels-choices")
        assertFalse(edits.canSave)
        compose.onNodeWithTag(NEW_LABEL_TAG).performTextInput("family")
        compose.onNodeWithText("You already have a label with this name.").assertIsDisplayed()
        assertFalse(edits.canSave)
        compose.onNodeWithTag(NEW_LABEL_TAG).performTextReplacement(" Trip ")
        // Only Maya is under Family: the first tap puts both there, the next takes both out.
        compose.onNodeWithText("Family").performClick()
        compose.runOnIdle {
            assertTrue(edits.canSave)
            assertEquals(setOf("u.Family", "u.Trip"), edits.add)
        }
        compose.onNodeWithText("Family").performClick()
        compose.runOnIdle {
            assertEquals(setOf("u.Trip"), edits.add)
            assertEquals(setOf("u.Family"), edits.remove)
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h1200dp-420dpi")
    fun thePencilOpensWhatLabelsDo() {
        compose.setContent { LabelledHome(mapOf("u.Family" to LabelSettings(notifications = NotificationLevel.Mentions)), ThemeChoice.Dark) }
        compose.onNodeWithContentDescription("Edit labels").performScrollTo().performClick()
        compose.waitForIdle()
        saveScreenshot(compose, "labels-screen")
        compose.onNodeWithText("2 conversations").assertIsDisplayed()
        compose.onNodeWithText("Hide from the main list").performClick()
        compose.onNodeWithText("Mentions only").performClick()
        compose.onNodeWithText("Off").performClick()
        compose.onNodeWithText("OK").performClick()
        compose.onNodeWithText("Delete label").performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.runOnIdle {
            assertEquals(
                listOf(
                    "change u.Family ${LabelSettings(hidden = true, notifications = NotificationLevel.Mentions)}",
                    "change u.Family ${LabelSettings(notifications = NotificationLevel.Off)}",
                    "delete u.Family",
                ),
                answers,
            )
        }
    }

    @Test
    @Config(fontScale = 2f)
    fun everyChipCanBeReachedWithLargeText() {
        compose.setContent { LabelledHome() }
        compose.onNodeWithText("Family").performScrollTo().performClick()
        compose.onNodeWithText("Camping").assertIsDisplayed()
        saveScreenshot(compose, "filters-large-text")
        compose.onNodeWithContentDescription("Edit labels").performScrollTo().performClick()
        compose.waitForIdle()
        saveScreenshot(compose, "labels-screen-large-text")
        compose.onNodeWithText("Delete label").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun anEmptySpaceSaysSoAndBackShowsEverything() {
        compose.setContent { SendTheme(ThemeChoice.Light) { Home(ListGroups(joinedSpaces(listOf(SpaceLevel("!empty", "Empty", 0, emptyList()))))) } }
        compose.onNodeWithText("Empty").performClick()
        compose.onNodeWithText("No conversations here.").assertIsDisplayed()
        compose.runOnUiThread { backDispatcher.onBackPressed() }
        compose.onNodeWithText("Maya").assertIsDisplayed()
    }

    @Test
    fun aSpaceLeftElsewhereGivesTheWholeListBack() {
        var offered by mutableStateOf(groups)
        compose.setContent { SendTheme(ThemeChoice.Light) { Home(offered) } }
        compose.onNodeWithText("Hiking club").performClick()
        compose.onNodeWithText("Maya").assertDoesNotExist()
        compose.runOnIdle { offered = ListGroups() }
        compose.onNodeWithText("Maya").assertIsDisplayed()
    }

    @Test
    fun theFilterSurvivesARestart() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { SendTheme(ThemeChoice.Light) { Home() } }
        compose.onNodeWithText("Hiking club").performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Hiking club").assertIsSelected()
        compose.onNodeWithText("Maya").assertDoesNotExist()
    }

    @Test
    fun joinedSpacesGatherWhatTheCopyingVersionGathered() {
        // The version that copied the top space's growing set for every space inside it, kept as the
        // reference: gathering in one set must gather the same rooms, in the same order, with the same
        // parents, for level sequences the SDK does and does not promise.
        fun reference(levels: List<SpaceLevel>): List<JoinedSpace> {
            val spaces = mutableListOf<JoinedSpace>()
            var top = -1
            for (level in levels) {
                if (level.level == 0 || top < 0) {
                    top = spaces.size
                    spaces += JoinedSpace(level.id, level.name, level.descendants.toSet())
                } else {
                    val parent = spaces[top]
                    spaces[top] = parent.copy(roomIds = parent.roomIds + level.descendants)
                    spaces += JoinedSpace(level.id, level.name, level.descendants.toSet(), parentId = parent.id)
                }
            }
            return spaces
        }
        fun level(id: String, at: Int, vararg rooms: String) = SpaceLevel(id, id, at, rooms.toList())
        val cases = listOf(
            emptyList(),
            listOf(level("!a", 0)),
            listOf(level("!a", 1, "!r")),
            listOf(level("!a", 1, "!r"), level("!b", 1, "!s"), level("!c", 2, "!t")),
            listOf(
                level("!work", 0, "!rota", "!studio"),
                level("!studio", 1, "!design", "!rota"),
                level("!design", 2, "!icons", "!design"),
                level("!club", 0, "!camping"),
                level("!empty", 1),
                level("!alone", 0, "!x", "!x"),
            ),
            (0..20).map { level("!space$it", if (it == 0) 0 else 1, "!room$it", "!shared") },
        )
        for (levels in cases) {
            val expected = reference(levels)
            val actual = joinedSpaces(levels)
            assertEquals(expected, actual)
            assertEquals(
                "room order too",
                expected.map { it.roomIds.toList() },
                actual.map { it.roomIds.toList() },
            )
        }
    }

    @Test
    fun noSpacesOrOnlyInnerOnesAreFine() {
        assertTrue(joinedSpaces(emptyList()).isEmpty())
        assertEquals(listOf("!a"), joinedSpaces(listOf(SpaceLevel("!a", "A", 1, listOf("!r")))).filter { it.parentId == null }.map { it.id })
    }

    @Test
    fun whenLabelsHideEverythingTheListSaysWhere() {
        val hidden = rooms.map { it.copy(labels = setOf("u.All"), hiddenByLabel = true) }
        compose.setContent { SendTheme(ThemeChoice.Light) { Home(ListGroups(labels = listLabels(hidden, emptyMap())), hidden) } }
        compose.onNodeWithText("Your labels keep the conversations out of this list. Choose a label above to see them.").assertIsDisplayed()
        compose.onNodeWithText("All").performClick()
        compose.onNodeWithText("Maya").assertIsDisplayed()
    }

    @Test
    fun aHiddenLabelKeepsItsConversationsOutOfTheWidgetToo() {
        val shown = labelled.map(RoomMarks(labelled.associate { it.id to it.labels }, mapOf("u.Family" to LabelSettings(hidden = true)))::applyTo)
        assertEquals(listOf("Rota", "Design", "Icons"), widgetConversations(shown, emptySet(), emptySet()).map { it.name })
    }

    @Test
    fun withoutSpacesThereAreNoChips() {
        compose.setContent { SendTheme(ThemeChoice.Light) { Home(ListGroups()) } }
        compose.onNodeWithText("Maya").assertIsDisplayed()
        compose.onNodeWithText("Work").assertDoesNotExist()
    }

    @Test
    fun theConversationSetKeyOnlyMovesWhenOneComesOrGoes() {
        fun room(id: String) = MatrixRoom(id, id, encrypted = true, direct = false)
        val rooms = listOf(room("!a"), room("!b"), room("!c"))
        // A new message moves a conversation up; the set is the same.
        assertEquals(conversationSetKey(rooms), conversationSetKey(rooms.reversed()))
        assertTrue(conversationSetKey(rooms) != conversationSetKey(rooms + room("!d")))
        assertTrue(conversationSetKey(rooms) != conversationSetKey(rooms.drop(1)))
        assertTrue(conversationSetKey(rooms) != conversationSetKey(rooms.drop(1) + room("!d")))
    }
}

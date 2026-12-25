package ru.e1173.nookast.sync

import android.app.Application
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import ru.e1173.nookast.data.local.SyncStore
import ru.e1173.nookast.core.sync.defaultHiddenLabelName
import ru.e1173.nookast.core.sync.hiddenLabelInput
import ru.e1173.nookast.core.sync.hiddenLabelName
import ru.e1173.nookast.core.sync.PinePodsSyncApi
import ru.e1173.nookast.data.local.HiddenLabelEntity
import ru.e1173.nookast.testing.FakePinePodsServer
import ru.e1173.nookast.testing.FakePinePodsServer.Fault
import ru.e1173.nookast.testing.SyncDevice

/** «Not listening» on one server label of PinePods 0.9.3 (BL-071, DEC-090, DEC-092, docs/SYNC.md §7.1). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HiddenEpisodesScenariosTest {
    private lateinit var server: FakePinePodsServer
    private val devices = mutableListOf<SyncDevice>()

    @Before
    fun setUp() {
        server = FakePinePodsServer().start()
        server.version = "0.9.3"
        server.queue091 = true
        (1..6).forEach { server.addEpisode(it) }
    }

    @After
    fun tearDown() {
        devices.forEach(SyncDevice::close)
        server.close()
    }

    private fun device(name: String) =
        SyncDevice(RuntimeEnvironment.getApplication(), server, name).also { devices += it }

    private fun labelId(): Int = server.labels().single { it.name == defaultHiddenLabelName() }.id

    private fun hiddenOnServer(): List<Int> = server.labelledIds(labelId())

    private fun labelCalls() = server.calls().filter { "/labels" in it.path || "/inbox" in it.path }

    // --- One label ---

    @Test
    fun theFirstHideCreatesTheLabelAndTheSecondUsesIt() = runBlocking {
        val phone = device("phone")
        phone.sync()
        assertTrue("nothing is created before the first use", server.labels().isEmpty())

        phone.hide(1)
        phone.sync()
        phone.hide(2)
        phone.sync()

        assertEquals(listOf(1, 2), hiddenOnServer())
        assertEquals(setOf(1, 2), server.dismissedIds())
        assertEquals(1, server.labels().size)
        assertEquals(setOf(1, 2), phone.hiddenIds())
        assertEquals(0, phone.pendingHidden())
    }

    @Test
    fun aLostAnswerToTheCreationMakesNoSecondLabel() = runBlocking {
        val phone = device("phone")
        phone.sync()
        phone.hide(1)
        // The list is read first, then the label is created and the answer lost.
        server.failNext(LABELS, Fault.Delay(0), Fault.LoseResponse, Fault.LoseResponse)

        phone.syncRepeatedly()

        assertEquals(listOf(1), hiddenOnServer())
        assertEquals(1, server.labels().size)
        assertEquals(0, phone.pendingHidden())
    }

    @Test
    fun anotherDeviceCreatingTheLabelAtTheSameMomentIsNoError() = runBlocking {
        val phone = device("phone")
        phone.sync()
        phone.hide(1)
        server.beforeNextLabel = { server.webLabel(defaultHiddenLabelName().uppercase()) }

        phone.sync()

        assertEquals(listOf(1), server.labelledIds(server.labels().single().id))
        assertEquals(0, phone.pendingHidden())
    }

    @Test
    fun otherLabelsOfTheUserAreLeftAlone() = runBlocking {
        val own = server.webLabel("Not listening")
        server.webAssign(own, 3)
        val phone = device("phone")
        phone.sync()
        assertEquals(emptySet<Int>(), phone.hiddenIds())

        phone.hide(1)
        phone.sync()
        server.webAssign(labelId(), 4, youtube = true)
        phone.sync()

        assertEquals(setOf(1), phone.hiddenIds())
        assertEquals(listOf(3), server.labelledIds(own))
    }

    @Test
    fun aRenamedLabelStaysTheSameOneOnThisDevice() = runBlocking {
        val phone = device("phone")
        phone.hide(1)
        phone.sync()
        val label = labelId()
        server.webRenameLabel(label, "Skip these")

        phone.sync()
        phone.hide(2)
        phone.sync()

        assertEquals(setOf(1, 2), phone.hiddenIds())
        assertEquals(listOf(1, 2), server.labelledIds(label))
        assertEquals(1, server.labels().size)
    }

    @Test
    fun aDeviceStaysWithTheRenamedLabelWhenAnotherOneMakesTheUsual() = runBlocking {
        val phone = device("phone")
        phone.hide(1)
        phone.sync()
        server.webRenameLabel(labelId(), "Skip these")
        phone.sync()
        val tablet = device("tablet")
        tablet.sync()
        assertEquals("a clean install does not know the renamed label", emptySet<Int>(), tablet.hiddenIds())
        tablet.hide(2)
        tablet.sync()

        phone.sync()

        assertEquals("the user's episodes stay marked", setOf(1), phone.hiddenIds())

        tablet.chooseLabel("skip these", renameOld = false)
        tablet.sync()
        assertEquals("the same text in the settings brings the devices together", setOf(1), tablet.hiddenIds())
    }

    @Test
    fun aLabelDeletedOnTheServerShowsTheEpisodesAgain() = runBlocking {
        val phone = device("phone")
        phone.hide(1)
        phone.sync()
        server.webDeleteLabel(labelId())

        phone.sync()
        assertEquals(emptySet<Int>(), phone.hiddenIds())

        phone.hide(2)
        phone.sync()
        assertEquals(listOf(2), hiddenOnServer())
    }

    @Test
    fun aLabelDeletedUnderPendingChangesIsMadeAgainOnlyForAHide() = runBlocking {
        val phone = device("phone")
        phone.hide(1)
        phone.sync()
        phone.unhide(1)
        server.webDeleteLabel(labelId())
        phone.sync()
        assertTrue("returning an episode needs no label", server.labels().isEmpty())
        assertEquals(0, phone.pendingHidden())
        assertEquals(emptySet<Int>(), server.dismissedIds())

        phone.hide(2)
        phone.syncRepeatedly()
        assertEquals(listOf(2), hiddenOnServer())
    }

    // --- Passes side by side and a changing server ---

    @Test
    fun anOlderPassDoesNotSendAChoiceTakenBackMeanwhile() = runBlocking {
        val phone = device("phone")
        phone.sync()
        phone.hide(1)
        phone.hide(2)
        server.failNext("/api/data/inbox/dismiss", Fault.Delay(600))
        val slow = async(Dispatchers.IO) { phone.sync() }
        delay(300)
        phone.unhide(2)
        phone.sync()
        slow.await()
        phone.sync()

        assertEquals(setOf(1), phone.hiddenIds())
        assertEquals(listOf(1), hiddenOnServer())
        assertEquals(0, phone.pendingHidden())
    }

    @Test
    fun aLabelDeletedBetweenTheListAndTheMarkIsMadeAgain() = runBlocking {
        val phone = device("phone")
        phone.hide(1)
        phone.sync()
        val old = labelId()
        phone.hide(2)
        server.beforeNextAssignment = { server.webDeleteLabel(old) }

        phone.syncRepeatedly()

        assertEquals(listOf(2), hiddenOnServer())
        assertEquals(0, phone.pendingHidden())
    }

    @Test
    fun aServerPutBackToAnOlderVersionKeepsTheChoiceWaiting() = runBlocking {
        val phone = device("phone")
        phone.hide(1)
        phone.sync()
        phone.hide(2)
        server.version = "0.9.2"

        phone.syncRepeatedly()
        assertEquals("nothing is given up", 1, phone.pendingHidden())
        assertFalse("a worker does not retry what this server cannot take", phone.repository.hasPendingIntents())

        server.version = "0.9.3"
        phone.repository.saveServerSettings(null, "0.9.3")
        assertTrue(phone.repository.hasPendingIntents())
    }

    @Test
    fun aVersionThatCouldNotBeReadIsReadAgain() = runBlocking {
        val phone = device("phone")
        server.failNext("/api/data/get_pinepods_version", Fault.Status(502), Fault.Status(502))
        phone.hide(1)
        phone.syncRepeatedly()
        assertEquals(listOf(1), hiddenOnServer())
    }

    // --- The label text from the settings ---

    @Test
    fun aRenameKeepsTheEpisodesTheColorAndTheOtherDevice() = runBlocking {
        val phone = device("phone")
        val tablet = device("tablet")
        phone.hide(1)
        phone.sync()
        tablet.sync()
        val label = labelId()
        assertEquals("red", server.labels().single().color)

        assertTrue(phone.chooseLabel("  Skip these ", renameOld = true))
        assertEquals("the rename waits for the server", 1, phone.pendingHidden())
        phone.hide(2)
        phone.sync()
        tablet.sync()

        assertEquals("Skip these" to "red", server.labels().single().let { it.name to it.color })
        assertEquals(listOf(1, 2), server.labelledIds(label))
        assertEquals(setOf(1, 2), phone.hiddenIds())
        assertEquals(setOf(1, 2), tablet.hiddenIds())
        assertEquals("Skip these", tablet.labelName())
        assertEquals(0, phone.pendingHidden())
    }

    @Test
    fun anotherTextWithoutARenameBringsTheOldEpisodesBack() = runBlocking {
        val phone = device("phone")
        phone.hide(1)
        phone.sync()
        val old = labelId()
        phone.hide(2) // not delivered yet

        phone.chooseLabel("Skip these", renameOld = false)
        assertEquals("the old ones are back at once", setOf(2), phone.hiddenIds())
        phone.sync()

        assertEquals(setOf(2), phone.hiddenIds())
        assertEquals(listOf(1), server.labelledIds(old))
        assertEquals(listOf(2), server.labelledIds(server.labels().single { it.name == "Skip these" }.id))
    }

    @Test
    fun aRenameToAnExistingLabelMovesTheEpisodesThere() = runBlocking {
        val phone = device("phone")
        phone.hide(1)
        phone.hide(2)
        phone.sync()
        val old = labelId()
        server.webAssign(old, 99) // a mark left from an episode the server deleted
        val taken = server.webLabel("Skip these")
        server.webAssign(taken, 3)

        phone.chooseLabel("skip these", renameOld = true)
        phone.syncRepeatedly()

        assertEquals(setOf(1, 2, 3), server.labelledIds(taken).toSet())
        assertTrue(server.labelledIds(old).isEmpty())
        assertEquals(setOf(1, 2, 3), phone.hiddenIds())
        assertEquals("the server's spelling", "Skip these", phone.labelName())
    }

    @Test
    fun aRenameThatDidNotGetThroughHidesNothingAndLosesNothing() = runBlocking {
        val phone = device("phone")
        phone.hide(1)
        phone.sync()
        phone.chooseLabel("Skip these", renameOld = true)
        phone.hide(2)
        server.failNext("/api/data/labels/${labelId()}", Fault.Status(502))

        phone.sync()
        assertEquals(setOf(1, 2), phone.hiddenIds())
        assertEquals(2, phone.pendingHidden())

        phone.syncRepeatedly()
        assertEquals(listOf(1, 2), server.labelledIds(server.labels().single { it.name == "Skip these" }.id))
        assertEquals(0, phone.pendingHidden())
    }

    @Test
    fun twoRenamesInARowEndWithTheLastText() = runBlocking {
        val phone = device("phone")
        phone.hide(1)
        phone.sync()
        phone.chooseLabel("First", renameOld = true)
        phone.chooseLabel("Second", renameOld = true)
        phone.sync()

        assertEquals(listOf("Second"), server.labels().map { it.name })
        assertEquals(setOf(1), phone.hiddenIds())
    }

    @Test
    fun aRenameOfADeletedLabelIsSettled() = runBlocking {
        val phone = device("phone")
        phone.hide(1)
        phone.sync()
        server.webDeleteLabel(labelId())
        phone.chooseLabel("Skip these", renameOld = true)
        phone.sync()
        assertEquals(0, phone.pendingHidden())

        phone.hide(2)
        phone.sync()
        assertEquals(listOf("Skip these"), server.labels().map { it.name })
    }

    @Test
    fun aTextChosenDuringTheDeliveryLosesNoHide() = runBlocking {
        val phone = device("phone")
        phone.hide(1)
        phone.hide(2)
        server.beforeNextAssignment = { runBlocking { phone.chooseLabel("Skip these", renameOld = false) } }
        phone.syncRepeatedly()

        assertEquals(setOf(1, 2), phone.hiddenIds())
        assertEquals(setOf(1, 2), server.labelledIds(server.labels().single { it.name == "Skip these" }.id).toSet())
        assertEquals(0, phone.pendingHidden())
    }

    @Test
    fun aTextChosenWhileTheFirstLabelIsMadeLosesNoHide() = runBlocking {
        val phone = device("phone")
        phone.hide(1)
        server.beforeNextLabel = { runBlocking { phone.chooseLabel("Skip these", renameOld = true) } }
        phone.syncRepeatedly()

        assertEquals(setOf(1), phone.hiddenIds())
        assertEquals("renamed, not doubled", listOf("Skip these"), server.labels().map { it.name })
        assertEquals(listOf(1), server.labelledIds(server.labels().single().id))
    }

    @Test
    fun aSecondTextDuringTheFirstRenameStillFindsTheLabelOfTheOtherDevice() = runBlocking {
        val tablet = device("tablet")
        tablet.hide(1)
        tablet.sync()

        val phone = device("phone")
        phone.repository.saveServerSettings(null, "0.9.3")
        phone.chooseLabel("First", renameOld = true)
        server.beforeNextRename = { runBlocking { phone.chooseLabel("Second", renameOld = true) } }
        phone.syncRepeatedly()

        assertEquals("one label with the last text", listOf("Second"), server.labels().map { it.name })
        assertEquals(setOf(1), phone.hiddenIds())
    }

    @Test
    fun aSignOutDuringTheReadLeavesNoLabelOfTheOldAccount() = runBlocking {
        val tablet = device("tablet")
        tablet.hide(1)
        tablet.sync()

        val phone = device("phone")
        server.beforeNextAssignmentsRead = {
            phone.repository.onDatabaseClearing()
            phone.database.clearAllTables()
            phone.repository.onDatabaseCleared()
        }
        phone.sync()

        assertEquals(null, phone.repository.hiddenLabel())
        assertEquals(emptySet<Int>(), phone.hiddenIds())
    }

    @Test
    fun aRenameBeforeTheFirstReadRenamesTheLabelOfTheOtherDevice() = runBlocking {
        val tablet = device("tablet")
        tablet.hide(1)
        tablet.sync()
        val phone = device("phone")
        phone.chooseLabel("Skip these", renameOld = true)
        phone.syncRepeatedly()

        assertEquals(listOf("Skip these"), server.labels().map { it.name })
        assertEquals(setOf(1), phone.hiddenIds())
    }

    /** S102 (BL-080): the chosen text had no id here yet, so only the text can tell which label to rename. */
    @Test
    fun aRenameFindsTheLabelAnotherDeviceMadeWithTheChosenText() = runBlocking {
        val phone = device("phone")
        phone.sync()
        phone.chooseLabel("First", renameOld = false)
        phone.hide(1) // not delivered yet
        val tablet = device("tablet")
        tablet.sync()
        tablet.chooseLabel("First", renameOld = false)
        tablet.hide(2)
        tablet.sync()

        phone.chooseLabel("Second", renameOld = true)
        phone.chooseLabel("Third", renameOld = true)
        phone.syncRepeatedly()
        tablet.sync()

        assertEquals("renamed, not doubled", listOf("Third"), server.labels().map { it.name })
        assertEquals(setOf(1, 2), phone.hiddenIds())
        assertEquals(setOf(1, 2), tablet.hiddenIds())
        assertEquals(0, phone.pendingHidden())
    }

    /** S102 as the settings do it offline: with nothing hidden the first text is saved without a question. */
    @Test
    fun twoTextsChosenOfflineFindTheLabelOfTheOtherDevice() = runBlocking {
        val tablet = device("tablet")
        tablet.sync()
        tablet.chooseLabel("First", renameOld = false)
        tablet.hide(2)
        tablet.sync()

        val phone = device("phone")
        phone.repository.saveServerSettings(null, "0.9.3")
        phone.chooseLabel("First", renameOld = true)
        phone.hide(1)
        phone.chooseLabel("Second", renameOld = true)
        phone.chooseLabel("Third", renameOld = true)
        phone.syncRepeatedly()

        assertEquals("renamed, not doubled", listOf("Third"), server.labels().map { it.name })
        assertEquals(setOf(1, 2), phone.hiddenIds())
        assertEquals(0, phone.pendingHidden())
    }

    /** The first text was to be renamed, then kept: an answer about it must not serve the next rename. */
    @Test
    fun aLabelToKeepIsNotRenamedByAnAnswerOnItsWay() = runBlocking {
        val phone = device("phone")
        phone.sync()
        phone.chooseLabel("First", renameOld = false)
        phone.hide(1)
        val first = server.webLabel("First")
        phone.chooseLabel("Second", renameOld = true)
        server.beforeNext["/api/data/labels"] = {
            runBlocking {
                phone.chooseLabel("Third", renameOld = false)
                phone.chooseLabel("Fourth", renameOld = true)
            }
        }
        phone.syncRepeatedly()

        assertEquals("First", server.labels().single { it.id == first }.name)
        assertEquals(listOf(1), server.labelledIds(server.labels().single { it.name == "Fourth" }.id))
    }

    /** S102 on one device: the label with the chosen text is being made when the next text comes. */
    @Test
    fun aRenameWhileTheChosenLabelIsMadeRenamesIt() = runBlocking {
        val phone = device("phone")
        phone.chooseLabel("First", renameOld = false)
        phone.hide(1)
        server.beforeNextLabel = { runBlocking { phone.chooseLabel("Second", renameOld = true) } }
        phone.syncRepeatedly()

        assertEquals("renamed, not doubled", listOf("Second"), server.labels().map { it.name })
        assertEquals(setOf(1), phone.hiddenIds())
    }

    /** Without hidden episodes the settings ask nothing: a text typed by mistake must not rename the user's own label. */
    @Test
    fun aTextTakenBackBeforeAnyHideLeavesTheUsersLabelAlone() = runBlocking {
        val phone = device("phone")
        phone.sync()
        server.webLabel("Travel")
        phone.chooseLabel("Travel", renameOld = false)
        phone.chooseLabel("Skip these", renameOld = true)
        phone.syncRepeatedly()

        assertEquals(listOf("Travel"), server.labels().map { it.name })
        assertEquals(0, phone.pendingHidden())
    }

    /** «Keep the old one» after a rename that never left the phone: nothing is renamed any more. */
    @Test
    fun aRenameTakenBackBeforeDeliveryLeavesTheLabelOfTheOtherDevice() = runBlocking {
        val phone = device("phone")
        phone.sync()
        phone.chooseLabel("First", renameOld = false)
        phone.hide(1)
        val first = server.webLabel("First")
        phone.chooseLabel("Second", renameOld = true)
        phone.chooseLabel("Third", renameOld = false)
        phone.syncRepeatedly()

        assertEquals("First", server.labels().single { it.id == first }.name)
        assertEquals(listOf(1), server.labelledIds(server.labels().single { it.name == "Third" }.id))
    }

    /** S103 (BL-080): MySQL takes «е» and «ё» for one letter, so the label is there under another spelling. */
    @Test
    fun aNameTheServerTakesForAnotherSpellingUsesThatLabel() = runBlocking {
        server.accentBlindLabels = true
        val label = server.webLabel("Все потом")
        val phone = device("phone")
        phone.sync()
        phone.chooseLabel("Всё потом", renameOld = false)
        phone.hide(1)
        phone.syncRepeatedly()

        assertEquals(listOf(1), server.labelledIds(label))
        assertEquals(1, server.labels().size)
        assertEquals("the server's spelling", "Все потом", phone.labelName())
        assertEquals(0, phone.pendingHidden())
    }

    /** A text chosen while the server refuses the old one stays: the other spelling is not taken for it. */
    @Test
    fun aTextChosenWhileTheNameIsRefusedStays() = runBlocking {
        server.accentBlindLabels = true
        val other = server.webLabel("Все потом")
        val phone = device("phone")
        phone.sync()
        phone.chooseLabel("Всё потом", renameOld = false)
        phone.hide(1)
        server.beforeNextLabel = { runBlocking { phone.chooseLabel("Third", renameOld = false) } }
        phone.syncRepeatedly()

        assertEquals("Third", phone.labelName())
        assertEquals(emptyList<Int>(), server.labelledIds(other))
        assertEquals(listOf(1), server.labelledIds(server.labels().single { it.name == "Third" }.id))
    }

    /** PostgreSQL keeps both spellings: the user's other label is not ours. */
    @Test
    fun anotherSpellingIsAnotherLabelWhereTheServerKeepsBoth() = runBlocking {
        val other = server.webLabel("Все потом")
        server.webAssign(other, 3)
        val phone = device("phone")
        phone.sync()
        phone.chooseLabel("Всё потом", renameOld = false)
        phone.hide(1)
        phone.syncRepeatedly()

        assertEquals(listOf(3), server.labelledIds(other))
        assertEquals(setOf(1), phone.hiddenIds())
        assertEquals(setOf("Все потом", "Всё потом"), server.labels().map { it.name }.toSet())
    }

    @Test
    fun anotherTextDuringAMoveRenamesTheLabelTheEpisodesWentTo() = runBlocking {
        val phone = device("phone")
        phone.hide(1)
        phone.sync()
        val taken = server.webLabel("Skip these")
        phone.chooseLabel("Skip these", renameOld = true)
        server.beforeNextAssignment = { runBlocking { phone.chooseLabel("Later", renameOld = true) } }
        phone.syncRepeatedly()

        assertEquals("Later", server.labels().single { it.id == taken }.name)
        assertEquals(setOf(1), phone.hiddenIds())
        assertEquals(0, phone.pendingHidden())
    }

    @Test
    fun aNameTheServerKeepsRefusingIsGivenUp() = runBlocking {
        val phone = device("phone")
        phone.hide(1)
        phone.sync()
        val old = phone.labelName()
        val refused = Fault.Status(409, "Conflict: You already have a label with that name")
        server.failNext("/api/data/labels/${labelId()}", refused, refused, refused)
        phone.chooseLabel("Skip these", renameOld = true)
        phone.hide(2)
        phone.syncRepeatedly()

        assertEquals(old, phone.labelName())
        assertEquals(setOf(1, 2), phone.hiddenIds())
        assertEquals(0, phone.pendingHidden())
    }

    @Test
    fun aListReadBeforeASignOutIsNotApplied() = runBlocking {
        val phone = device("phone")
        assertFalse(phone.repository.observeHidden(phone.repository.databaseGeneration - 1, phone.repository.reserveTicket(), setOf(1)))
        assertEquals(emptySet<Int>(), phone.hiddenIds())
    }

    @Test
    fun aTextChosenBeforeTheFirstHideNamesTheNewLabel() = runBlocking {
        val phone = device("phone")
        phone.chooseLabel("Skip these", renameOld = false)
        phone.sync()
        assertTrue(server.labels().isEmpty())
        phone.hide(1)
        phone.sync()
        assertEquals(listOf("Skip these"), server.labels().map { it.name })
    }

    @Test
    fun devicesInDifferentLanguagesShareTheLabel() = runBlocking {
        val label = server.webLabel("Не буду слушать")
        val phone = device("phone")
        phone.hide(1)
        phone.sync()
        assertEquals(1, server.labels().size)
        assertEquals(listOf(1), server.labelledIds(label))
    }

    @Test
    fun theTextFollowsTheRulesOfTheServer() {
        assertNull(hiddenLabelName("   "))
        assertEquals("not now, later!", hiddenLabelName(" not now, later! "))
        assertEquals("a b", hiddenLabelInput("a\nb\u0000"))
        val emoji = "\uD83D\uDE48"
        assertEquals("the server counts characters, not UTF-16 units", emoji.repeat(64), hiddenLabelInput(emoji.repeat(70)))
        assertEquals("не буду слушать", hiddenLabelName(defaultHiddenLabelName("ru")))
    }

    // --- Delivery ---

    @Test
    fun aHideStaysPendingUntilTheInboxTookItToo() = runBlocking {
        val phone = device("phone")
        phone.hide(1)
        server.failNext(DISMISS, Fault.Status(502))
        val report = phone.sync()

        assertEquals("no false «synchronized»", 1, phone.pendingHidden())
        assertTrue(report.failures.isNotEmpty())
        assertEquals(setOf(1), phone.hiddenIds())

        phone.syncRepeatedly()
        assertEquals(setOf(1), server.dismissedIds())
        assertEquals(0, phone.pendingHidden())
    }

    @Test
    fun oneRefusedEpisodeDoesNotStopTheOthersInThePass() = runBlocking {
        val phone = device("phone")
        phone.hide(1)
        phone.hide(2)
        server.failNext(DISMISS, Fault.Status(502))
        phone.sync()

        assertEquals(setOf(2), server.dismissedIds())
        assertEquals(1, phone.pendingHidden())
    }

    @Test
    fun aHideMadeOfflineWithARepeatedChangeOfMindEndsAsLastChosen() = runBlocking {
        val phone = device("phone")
        phone.sync()
        server.offline = true
        phone.hide(1)
        phone.unhide(1)
        phone.hide(1)
        phone.hide(2)
        phone.unhide(2)
        phone.sync()
        phone.restartEngine()
        assertEquals(setOf(1), phone.hiddenIds())

        server.offline = false
        phone.syncRepeatedly()

        assertEquals(listOf(1), hiddenOnServer())
        assertEquals(setOf(1), server.dismissedIds())
        assertEquals(setOf(1), phone.hiddenIds())
        assertEquals(0, phone.pendingHidden())
    }

    @Test
    fun anEpisodeTheServerDeletedDoesNotHoldTheOthers() = runBlocking {
        val phone = device("phone")
        phone.hide(1)
        phone.hide(2)
        server.deleteEpisode(1)

        phone.syncRepeatedly()

        assertEquals(listOf(2), hiddenOnServer())
        assertEquals(0, phone.pendingHidden())
        assertEquals(setOf(2), phone.hiddenIds())
        assertEquals(1, phone.repository.deadLetterCount())
    }

    // --- Two devices ---

    @Test
    fun aHideAndAReturnReachTheOtherDevice() = runBlocking {
        val phone = device("phone")
        val tablet = device("tablet")
        phone.hide(1)
        phone.sync()
        tablet.sync()
        assertEquals("a clean install finds the label by its name", setOf(1), tablet.hiddenIds())

        tablet.unhide(1)
        assertEquals(emptySet<Int>(), tablet.hiddenIds())
        tablet.sync()
        phone.sync()

        assertEquals(emptySet<Int>(), phone.hiddenIds())
        assertEquals(emptyList<Int>(), hiddenOnServer())
        assertEquals(emptySet<Int>(), server.dismissedIds())
    }

    @Test
    fun anOldAnswerDoesNotUndoANewerChoice() = runBlocking {
        val phone = device("phone")
        phone.hide(1)
        phone.sync()
        val ticket = phone.repository.reserveTicket()
        phone.unhide(1)
        phone.hide(2)

        // The answer was read before both choices.
        phone.repository.observeHidden(phone.repository.databaseGeneration, ticket, setOf(1))
        assertEquals(setOf(2), phone.hiddenIds())

        phone.sync()
        phone.repository.observeHidden(phone.repository.databaseGeneration, ticket, setOf(1))
        assertEquals("nor after they were delivered", setOf(2), phone.hiddenIds())
        assertEquals(listOf(2), hiddenOnServer())
    }

    @Test
    fun aChoiceMadeWhileTheRequestWasOnItsWayIsNotLost() = runBlocking {
        val phone = device("phone")
        phone.hide(1)
        val sent = phone.repository.pendingHidden(1).single()
        phone.unhide(1)

        assertFalse(phone.repository.confirmHidden(1, sent.intentCounter, HiddenLabelEntity(labelId = null, observedTicket = 0)))
        assertEquals(1, phone.pendingHidden())
        phone.sync()
        assertEquals(emptySet<Int>(), phone.hiddenIds())
    }

    @Test
    fun aFailedReadKeepsWhatIsHidden() = runBlocking {
        val phone = device("phone")
        phone.hide(1)
        phone.sync()
        listOf(Fault.Status(502), Fault.Html200, Fault.LoseRequest).forEach { fault ->
            server.failNext(ASSIGNMENTS, fault)
            phone.sync()
            assertEquals(setOf(1), phone.hiddenIds())
            server.failNext(LABELS, fault)
            phone.sync()
            assertEquals(setOf(1), phone.hiddenIds())
        }
    }

    // --- Queue ---

    @Test
    fun hidingTakesTheEpisodeOutOfTheQueueAndTheUndoPutsItBack() = runBlocking {
        val phone = device("phone")
        listOf(3, 2, 1).forEach(server::webQueue)
        phone.sync()
        assertEquals(listOf(1, 2, 3), phone.localQueue())

        val hidden = phone.hide(2)!!
        assertEquals(listOf(1, 3), phone.localQueue())
        phone.undoHide(hidden)
        assertEquals("before the delivery", listOf(1, 2, 3), phone.localQueue())
        phone.syncRepeatedly()
        assertEquals(listOf(1, 2, 3), server.queueIds())

        val again = phone.hide(2)!!
        phone.sync()
        assertEquals(listOf(1, 3), server.queueIds())
        phone.undoHide(again)
        phone.syncRepeatedly()
        assertEquals("after the delivery", listOf(1, 2, 3), server.queueIds())
        assertEquals(listOf(1, 2, 3), phone.localQueue())
        assertEquals(emptyList<Int>(), hiddenOnServer())
        assertEquals(emptySet<Int>(), server.dismissedIds())
    }

    @Test
    fun hidingSeveralAtOnceComesBackInTheSameOrder() = runBlocking {
        val phone = device("phone")
        listOf(5, 4, 3, 2, 1).forEach(server::webQueue)
        phone.sync()

        val hidden = phone.hideAll(listOf(4, 2, 3))
        assertEquals(listOf(1, 5), phone.localQueue())
        phone.syncRepeatedly()
        assertEquals(listOf(1, 5), server.queueIds())
        assertEquals(listOf(2, 3, 4), hiddenOnServer().sorted())

        phone.undoHide(hidden)
        phone.syncRepeatedly()
        assertEquals(listOf(1, 2, 3, 4, 5), phone.localQueue())
        assertEquals(listOf(1, 2, 3, 4, 5), server.queueIds())
        assertEquals(emptyList<Int>(), hiddenOnServer())
    }

    @Test
    fun theEpisodeSetAsideInThePlayerKeepsItsPlaceOnBothDevices() = runBlocking {
        val phone = device("phone")
        val tablet = device("tablet")
        listOf(3, 2, 1).forEach(server::webQueue)
        phone.sync()

        // The player stopped at 10 minutes and nothing was written yet: the hide itself keeps the place.
        val undo = SyncStore(phone.database).setAside(2, ProgressMutation(2, 600_000, 3_600_000, ProgressCause.PAUSE, 1_000))!!
        assertEquals(1, undo.queueIndex)
        assertEquals(600_000L, phone.repository.progress(2)!!.positionMs)
        assertEquals(listOf(1, 3), phone.localQueue())
        phone.syncRepeatedly()
        tablet.syncRepeatedly()
        assertEquals(listOf(1, 3), tablet.localQueue())
        assertEquals(setOf(2), tablet.hiddenIds())

        phone.undoHide(undo)
        phone.syncRepeatedly()
        tablet.syncRepeatedly()
        assertEquals(listOf(1, 2, 3), phone.localQueue())
        assertEquals(listOf(1, 2, 3), server.queueIds())
        assertEquals(listOf(1, 2, 3), tablet.localQueue())
        assertEquals(emptySet<Int>(), tablet.hiddenIds())
        assertEquals(600_000L, phone.repository.progress(2)!!.positionMs)
        assertEquals(600_000L, tablet.repository.progress(2)!!.positionMs)
    }

    @Test
    fun setAsideAndReturnedBeforeTheServerHeardLeavesNoTrace() = runBlocking {
        val phone = device("phone")
        listOf(3, 2, 1).forEach(server::webQueue)
        phone.sync()
        val undo = SyncStore(phone.database).setAside(1, ProgressMutation(1, 5_000, 3_600_000, ProgressCause.PAUSE, 1_000))!!
        phone.undoHide(undo)
        phone.syncRepeatedly()
        assertEquals(listOf(1, 2, 3), phone.localQueue())
        assertEquals(listOf(1, 2, 3), server.queueIds())
        assertEquals(emptySet<Int>(), phone.hiddenIds())
    }

    @Test
    fun theUndoFindsThePlaceWhenTheNeighbourLeft() = runBlocking {
        val phone = device("phone")
        listOf(4, 3, 2, 1).forEach(server::webQueue)
        phone.sync()
        val hidden = phone.hide(3)!!
        phone.remove(2)
        phone.undoHide(hidden)
        phone.syncRepeatedly()

        // Third place is the end now that one of the two above is gone.
        assertEquals(listOf(1, 4, 3), phone.localQueue())
        assertEquals(phone.localQueue(), server.queueIds())
    }

    @Test
    fun theUndoOfAnEpisodeOutsideTheQueueDoesNotQueueIt() = runBlocking {
        val phone = device("phone")
        phone.add(1)
        phone.undoHide(phone.hide(2)!!)
        assertEquals(listOf(1), phone.localQueue())
        assertEquals(emptySet<Int>(), phone.hiddenIds())
    }

    @Test
    fun aHiddenEpisodeThatIsQueuedBecomesOrdinary() = runBlocking {
        val phone = device("phone")
        phone.hide(1)
        phone.sync()
        phone.add(1)

        assertEquals(emptySet<Int>(), phone.hiddenIds())
        phone.sync()
        assertEquals(emptyList<Int>(), hiddenOnServer())
        assertEquals(listOf(1), server.queueIds())
    }

    @Test
    fun anotherClientQueueingAHiddenEpisodeChangesNothingOnTheServer() = runBlocking {
        val phone = device("phone")
        phone.hide(1)
        phone.sync()
        server.webQueue(1)
        phone.syncRepeatedly()

        assertEquals(listOf(1), phone.localQueue())
        assertEquals(listOf(1), hiddenOnServer())

        // It is in sight again, so it can be hidden again.
        assertNotNull(phone.hide(1))
        phone.syncRepeatedly()
        assertEquals(emptyList<Int>(), server.queueIds())
        assertEquals(setOf(1), phone.hiddenIds())
    }

    // --- What must not change ---

    @Test
    fun progressAndThePlayedMarkStay() = runBlocking {
        val phone = device("phone")
        server.webSetProgress(1, 700)
        server.webMarkCompleted(2)
        phone.open(1)
        phone.open(2)
        val played = phone.repository.progress(2)
        phone.hide(1)
        phone.hide(2)
        phone.sync()
        phone.unhide(1)
        phone.sync()

        assertEquals(700, server.episode(1)!!.listenSeconds)
        assertEquals(700L, phone.resumeSeconds(1))
        assertTrue(server.episode(2)!!.completed)
        assertEquals(played, phone.repository.progress(2))
        val writes = listOf("record_listen_duration", "progress", "mark_episode_completed", "mark_episode_uncompleted")
        assertTrue(writes.all { server.callsTo("/api/data/$it").isEmpty() })
    }

    @Test
    fun anOlderServerIsNeverAsked() = runBlocking {
        server.version = "0.9.2"
        val phone = device("phone")
        phone.hide(1)
        phone.syncRepeatedly()

        assertTrue(labelCalls().isEmpty())
        assertEquals("the choice waits for a server that can keep it", 1, phone.pendingHidden())
    }

    @Test
    fun anotherAccountNeitherSeesNorGetsTheChoice() = runBlocking {
        val phone = device("phone")
        phone.sync()
        phone.hide(1)
        phone.session = server.session(userId = 9)
        val report = phone.sync()

        assertTrue(report.quarantined)
        assertNull("no new choice under a foreign account", phone.hide(2))
        assertFalse(phone.unhide(1))
        assertTrue(server.labels(owner = 9).isEmpty())
        assertTrue(server.labels().isEmpty())
    }

    @Test
    fun aMergedEpisodeStaysHiddenUnderItsNewId() = runBlocking {
        val phone = device("phone")
        phone.hide(1)
        phone.sync()
        phone.hide(2)
        server.mergeEpisode(1, 5)
        server.mergeEpisode(2, 6)
        phone.repository.remapEpisodeIds(mapOf(2 to 6))
        assertTrue(6 in phone.hiddenIds())

        phone.syncRepeatedly()

        assertEquals(setOf(5, 6), phone.hiddenIds())
        assertEquals(setOf(5, 6), hiddenOnServer().toSet())
    }

    @Test
    fun hidingTwiceIsOneChoice() = runBlocking {
        val phone = device("phone")
        assertNotNull(phone.hide(1))
        assertNull(phone.hide(1))
        assertFalse("nothing to return", phone.unhide(2))
    }

    private companion object {
        const val LABELS = "/api/data/labels"
        const val ASSIGNMENTS = "/api/data/labels/assignments"
        const val DISMISS = "/api/data/inbox/dismiss"
    }
}

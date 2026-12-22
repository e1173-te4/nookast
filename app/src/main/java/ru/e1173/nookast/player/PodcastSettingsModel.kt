package ru.e1173.nookast.player

import android.app.Application
import android.content.SharedPreferences
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import ru.e1173.nookast.app.actionErrorHandler
import ru.e1173.nookast.app.appGraph
import ru.e1173.nookast.core.sync.AccountIdentity
import ru.e1173.nookast.sync.SyncWorkScheduler

/** One podcast's own playback settings, as its card shows them. */
data class PodcastSettingsUi(
    val volumeDb: Int = 0,
    val skip: PodcastSkip = PodcastSkip(),
    /** The limiter works hard on this very podcast now. */
    val limiterHolding: Boolean = false,
    /** Whether new episodes come to the inbox (PinePods 0.9.3); null where there is no answer yet or no inbox. */
    val inInbox: Boolean? = null,
)

/**
 * The settings of any podcast, playing or not (DEC-083). The boost stays on this device; the skips go to
 * PinePods with the next sync pass. The player reads the same storage, so a change is heard at once.
 */
class PodcastSettingsModel(application: Application) : AndroidViewModel(application) {
    /** What a screen starts: a storage error is told to the user and does not close the app (BL-055). */
    private val actionScope = viewModelScope + application.actionErrorHandler("podcast settings")
    private val graph = application.appGraph
    private val sound = SoundSettingsStore.open(application)
    private val files = listOf(
        SoundSettingsStore.preferences(application),
        application.getSharedPreferences(PodcastSkipStore.NAME, android.content.Context.MODE_PRIVATE),
    )
    private val shown = MutableStateFlow<SoundSlot?>(null)
    private val version = MutableStateFlow(0)
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> version.value++ }
    private var opening: Job? = null
    private var sending: Job? = null

    init {
        files.forEach { it.registerOnSharedPreferenceChangeListener(listener) }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val inInbox = shown.flatMapLatest { slot ->
        slot?.podcastId?.let(graph.syncRepository.inbox::observePodcast) ?: flowOf(null)
    }.catch { error ->
        graph.syncErrors.record("podcast settings", error)
        emit(null)
    }

    /** Null until the podcast is known. */
    val ui: StateFlow<PodcastSettingsUi?> = combine(shown, version, SoundSession.state, inInbox) { slot, _, session, inbox ->
        slot?.let { read(it, session).copy(inInbox = inbox) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Shows [podcastId] and asks the server for its skips: they may have been changed in the web app. */
    fun open(podcastId: Int) {
        if (shown.value?.podcastId != podcastId) shown.value = null
        opening?.cancel()
        opening = actionScope.launch {
            val session = withContext(Dispatchers.IO) { graph.session.load() } ?: return@launch
            shown.value = SoundSlot(AccountIdentity.of(session).fingerprint, podcastId)
            // Each on its own: a slow answer about the skips must not hold the inbox switch back.
            launch { graph.syncEngine.refreshPodcastInbox(podcastId) }
            withContext(Dispatchers.IO) { graph.podcastSkipSync.refresh(session, podcastId) }
        }
    }

    fun setVolume(db: Int) {
        val slot = shown.value ?: return
        sound.setPodcast(slot, sound.podcast(slot).copy(volumeDb = db))
    }

    fun setSkip(skip: PodcastSkip) {
        val slot = shown.value ?: return
        graph.podcastSkips.choose(slot.account, slot.podcastId ?: return, skip)
        // A run of steps is one change for the server.
        sending?.cancel()
        sending = actionScope.launch {
            delay(SEND_AFTER_MS)
            graph.syncScheduler.requestSync()
        }
    }

    fun setInInbox(shownThere: Boolean) {
        val podcastId = shown.value?.podcastId ?: return
        actionScope.launch {
            if (withContext(Dispatchers.IO) { graph.syncRepository.inbox.choosePodcast(podcastId, shownThere) }) {
                SyncWorkScheduler.enqueueImmediate(getApplication())
                graph.syncScheduler.requestSync()
            }
        }
    }

    private fun read(slot: SoundSlot, session: SoundSessionState) = PodcastSettingsUi(
        volumeDb = sound.podcast(slot).volumeDb,
        skip = slot.podcastId?.let { graph.podcastSkips.get(slot.account, it) } ?: PodcastSkip(),
        limiterHolding = session.limiterHolding && session.slot == slot,
    )

    override fun onCleared() {
        files.forEach { it.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    private companion object {
        const val SEND_AFTER_MS = 600L
    }
}

package com.biteric.songfixer.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.biteric.songfixer.BatchKind
import com.biteric.songfixer.BatchWorker
import com.biteric.songfixer.CheckWorker
import com.biteric.songfixer.SongFixerApp
import com.biteric.songfixer.data.SettingsState
import com.biteric.songfixer.data.Song
import com.biteric.songfixer.data.SongStatus
import com.biteric.songfixer.SongRepository
import com.biteric.songfixer.files.NewNames
import com.biteric.songfixer.files.SongWriter
import com.biteric.songfixer.match.LyricsFinder
import com.biteric.songfixer.online.LrclibTrack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The background check as the screen shows it. */
/** [kind] is running ([done] of [total]); [queued] holds it and the kinds waiting after it. */
data class BatchState(
    val kind: BatchKind? = null,
    val done: Int = 0,
    val total: Int = 0,
    val queued: Set<BatchKind> = emptySet(),
) {
    val active: Boolean get() = queued.isNotEmpty()
}

data class CheckState(
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val error: String? = null,
    /** Measuring loudness (after the names). */
    val measuring: Boolean = false,
)

/** [searched] = a search finished (so an empty [results] means nothing was found). */
data class LyricsSearch(
    val query: String = "",
    val loading: Boolean = false,
    val results: List<LrclibTrack> = emptyList(),
    val searched: Boolean = false,
    val error: String? = null,
)

enum class SongFilter(val label: String) { TO_FIX("To fix"), NOT_FOUND("Not found"), DONE("Done"), ALL("All") }

/**
 * "To fix" holds every song with something to do (a better name, or volume tags, a silence trim,
 * lyrics, as the [settings] ask), checked or not found; "Done" the songs named right with nothing left.
 */
fun SongFilter.matches(s: Song, settings: SettingsState) = when (this) {
    SongFilter.TO_FIX -> SongRepository.toFix(s, settings)
    SongFilter.NOT_FOUND -> s.status == SongStatus.NOT_FOUND || s.status == SongStatus.FAILED
    SongFilter.DONE -> (s.status == SongStatus.OK || s.status == SongStatus.FIXED || s.status == SongStatus.KEPT) && !SongRepository.toFix(s, settings)
    SongFilter.ALL -> true
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val songFixer = app as SongFixerApp
    private val repo = songFixer.repository
    private val settingsStore = songFixer.settings
    private val workManager = WorkManager.getInstance(app)

    val settings: StateFlow<SettingsState> = settingsStore.state
    val songs: StateFlow<List<Song>> = repo.songs.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Songs named right whose lyrics can be added. */
    val lyricsToAdd: StateFlow<Int> = repo.songs.map { repo.needLyrics(it).size }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    val check: StateFlow<CheckState> = workManager.getWorkInfosForUniqueWorkFlow(CheckWorker.WORK_NAME)
        .map { infos ->
            val info = infos.firstOrNull() ?: return@map CheckState()
            val running = info.state == WorkInfo.State.RUNNING || info.state == WorkInfo.State.ENQUEUED
            CheckState(
                running = running,
                done = info.progress.getInt(CheckWorker.KEY_DONE, 0),
                total = info.progress.getInt(CheckWorker.KEY_TOTAL, 0),
                error = if (info.state == WorkInfo.State.FAILED) info.outputData.getString(CheckWorker.KEY_ERROR) else null,
                measuring = info.progress.getString(CheckWorker.KEY_PHASE) == CheckWorker.PHASE_LOUDNESS,
            )
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, CheckState())

    private val _message = MutableStateFlow<String?>(null)
    /** A one-off note for a snackbar. */
    val message: StateFlow<String?> = _message.asStateFlow()

    /** The batch running in the background (and the ones queued after it), as the screen shows it. */
    val batch: StateFlow<BatchState> = workManager.getWorkInfosForUniqueWorkFlow(BatchWorker.WORK_NAME)
        .map { infos ->
            val waiting = infos.filter { !it.state.isFinished }
            val running = waiting.firstOrNull { it.state == WorkInfo.State.RUNNING }
            reportFinished(infos)
            BatchState(
                kind = running?.progress?.getString(BatchWorker.KEY_KIND)?.let { k -> BatchKind.entries.firstOrNull { it.name == k } }
                    ?: running?.let(::kindOf),
                done = running?.progress?.getInt(BatchWorker.KEY_DONE, 0) ?: 0,
                total = running?.progress?.getInt(BatchWorker.KEY_TOTAL, 0) ?: 0,
                queued = waiting.mapNotNull(::kindOf).toSet(),
            )
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, BatchState())

    private fun kindOf(info: WorkInfo): BatchKind? =
        info.tags.firstNotNullOfOrNull { t -> t.removePrefix(BatchWorker.TAG_PREFIX).takeIf { t.startsWith(BatchWorker.TAG_PREFIX) } }
            ?.let { k -> BatchKind.entries.firstOrNull { it.name == k } }

    /** Batches seen unfinished while the screen is open; their result is said when they finish (once). */
    private val watchedBatches = mutableSetOf<java.util.UUID>()

    private fun reportFinished(infos: List<WorkInfo>) {
        for (info in infos) {
            if (!info.state.isFinished) {
                watchedBatches += info.id
            } else if (watchedBatches.remove(info.id)) {
                when (info.state) {
                    WorkInfo.State.SUCCEEDED -> info.outputData.getString(BatchWorker.KEY_MESSAGE)?.let {
                        messageEndsBatch = true
                        _message.value = it
                    }
                    WorkInfo.State.CANCELLED -> _message.value = (kindOf(info)?.doing ?: "Fixing") + " stopped"
                    else -> _message.value = (kindOf(info)?.doing ?: "Fixing") + " stopped by an error"
                }
            }
        }
    }

    /** Stops the running batch and the ones queued after it (what's done stays done). */
    fun stopBatch() = BatchWorker.stop(getApplication())
    /** The song the current message is about, when it can be played to check it (after a fix). */
    var messageSongId: Long? = null
        private set
    /** The current message says a batch finished: once it's read, a natural pause for an ad. */
    var messageEndsBatch = false
        private set

    fun messageShown() {
        _message.value = null
        messageSongId = null
        messageEndsBatch = false
    }

    private val _busy = MutableStateFlow(false)
    /** Fixing or searching right now. */
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    fun folderPicked(uri: Uri) {
        val resolver = getApplication<Application>().contentResolver
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val old = settings.value.folderUri
        viewModelScope.launch {
            if (old != null && old != uri) {
                CheckWorker.stop(getApplication())
                repo.forgetFolder()
                runCatching { resolver.releasePersistableUriPermission(old, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
            }
            settingsStore.update { it.copy(folderUri = uri) }
            CheckWorker.start(getApplication())
        }
    }

    fun startCheck() = CheckWorker.start(getApplication())

    fun stopCheck() = CheckWorker.stop(getApplication())

    fun updateSettings(change: (SettingsState) -> SettingsState) = settingsStore.update(change)

    fun recheckAll() = viewModelScope.launch {
        repo.recheckAll()
        CheckWorker.start(getApplication())
    }

    fun retryFailed() = viewModelScope.launch {
        repo.retryFailed()
        CheckWorker.start(getApplication())
    }

    fun recheck(song: Song) = viewModelScope.launch {
        repo.recheck(song)
        CheckWorker.start(getApplication())
    }

    fun keep(song: Song) = viewModelScope.launch { repo.keep(song) }

    fun search(song: Song, query: String) = work("Search failed") {
        val found = repo.search(song, query)
        if (found.candidates.isEmpty()) _message.value = "Nothing found for \"$query\""
    }

    fun apply(
        song: Song,
        names: NewNames,
        writeTags: Boolean,
        rename: Boolean,
        addLyrics: Boolean,
        addCover: Boolean = false,
        releaseGroupId: String? = null,
        normalize: Boolean = false,
        trimSilence: Boolean = false,
    ) = work("Couldn't fix ${song.fileName}") {
        // From the sheet, where both covers are shown: a ticked box means the new one is wanted.
        val done = repo.apply(song, names, writeTags, rename, addLyrics, addCover, releaseGroupId, normalize, replaceCover = addCover, trimSilence = trimSilence)
        val what = if (writeTags || rename) "Fixed: ${names.artist} - ${names.title}" else song.fileName
        messageSongId = done.song.id
        _message.value = what + when (done.lyrics) {
            SongRepository.LyricsOutcome.ADDED -> " · lyrics added"
            SongRepository.LyricsOutcome.ALREADY_THERE -> " · it already had lyrics"
            SongRepository.LyricsOutcome.NOT_ONLINE -> " · no lyrics online for it"
            SongRepository.LyricsOutcome.OFFLINE -> " · lyrics site unreachable, try again later"
            SongRepository.LyricsOutcome.NOT_ASKED -> ""
        } + coverNote(done.cover, hadCover = song.hasCover == true) + volumeNote(done.volume) + trimNote(done)
    }

    private fun trimNote(done: SongRepository.Applied) = when (done.trim) {
        SongRepository.TrimOutcome.TRIMMED -> " · " + trimmedText(done.trimmed!!)
        SongRepository.TrimOutcome.NOTHING_TO_CUT -> " · no silence worth cutting"
        SongRepository.TrimOutcome.FAILED -> " · silence not cut" + (done.trimError?.let { ": $it" } ?: "")
        SongRepository.TrimOutcome.NOT_ASKED -> ""
    }

    /** Songs with silence at an end that can be cut. */
    val toTrim: StateFlow<Int> = repo.songs.map { SongRepository.needTrimming(it).size }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    /** Cuts the silence off every song that has some. */
    fun trimAll() = BatchWorker.start(getApplication(), BatchKind.TRIM)

    /** "Undo trim" in the sheet: the kept original goes back over the song. */
    fun undoTrim(song: Song) = work("Couldn't undo the trim") {
        val restored = repo.undoTrim(song)
        messageSongId = restored.id
        _message.value = "${song.fileName}: the untrimmed original is back"
        refreshOriginals()
    }

    private val _originals = MutableStateFlow(0 to 0L)
    /** Kept originals of trimmed songs: how many, and their size in bytes (for Settings). */
    val originals: StateFlow<Pair<Int, Long>> = _originals.asStateFlow()

    fun refreshOriginals() {
        viewModelScope.launch { _originals.value = runCatching { repo.originalsKept() }.getOrDefault(0 to 0L) }
    }

    fun deleteOriginals() = work("Couldn't delete the kept originals") {
        repo.pruneOriginals(all = true)
        _originals.value = repo.originalsKept()
        _message.value = "Kept originals deleted"
    }

    init {
        // Originals past their week (or past 1 GB in all) go when the app opens.
        viewModelScope.launch {
            runCatching { repo.pruneOriginals() }
            refreshOriginals()
        }
    }

    /** "Trim silence only" in the sheet. */
    fun trimSilence(song: Song) = work("Couldn't trim it") {
        val done = repo.trimSilence(song)
        messageSongId = done.song.id
        _message.value = song.fileName + trimNote(done)
    }

    private fun volumeNote(v: SongRepository.LyricsOutcome) = when (v) {
        SongRepository.LyricsOutcome.ADDED -> " · volume tagged"
        SongRepository.LyricsOutcome.ALREADY_THERE -> " · its volume tags already follow the standard"
        SongRepository.LyricsOutcome.NOT_ONLINE -> " · volume couldn't be measured"
        else -> ""
    }

    /** Songs measured without standard ReplayGain tags (none, or ones that get replaced). */
    val toNormalize: StateFlow<Int> = repo.songs.map { SongRepository.needNormalizing(it).size }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    /** Writes ReplayGain tags into every measured song without standard ones. */
    fun normalizeAll() = BatchWorker.start(getApplication(), BatchKind.NORMALIZE)

    fun normalize(song: Song) = work("Couldn't tag the volume") {
        val done = repo.normalize(song)
        messageSongId = done.song.id
        _message.value = song.fileName + volumeNote(done.volume)
    }

    /** Measures again and replaces the song's ReplayGain tags. */
    fun remeasure(song: Song) = work("Couldn't measure it") {
        val done = repo.remeasure(song)
        messageSongId = done.song.id
        _message.value = done.song.loudnessLufs?.let { "Measured ${loudnessText(it)}" + volumeNote(done.volume) } ?: "The song couldn't be measured"
    }

    /** "Add cover only" / "Replace cover only" in the sheet (the old and new covers are on screen). */
    fun addCover(song: Song) = work("Couldn't add the cover") {
        val done = repo.addCover(song, replace = true)
        messageSongId = done.song.id
        _message.value = coverOnlyMessage(done.cover, hadCover = song.hasCover == true)
    }

    /** The URL of a small preview of the cover a fix would add; null when the album isn't known. */
    suspend fun coverPreview(releaseGroupId: String?, album: String?, artist: String?): String? =
        runCatching { repo.coverPreview(releaseGroupId, album, artist) }.getOrNull()

    /** Applies every sure suggestion with the default options. */
    fun applyAllSure() = BatchWorker.start(getApplication(), BatchKind.SURE)

    /** Songs whose names are right and only the year is wrong. */
    val toCorrectYear: StateFlow<Int> = repo.songs.map { SongRepository.yearOnly(it).size }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    /** Writes the match's year into every song whose only problem is the year; nothing else is changed. */
    fun correctYears() = BatchWorker.start(getApplication(), BatchKind.YEARS)

    /** Adds lyrics to the songs that are named right but have none in the file yet. */
    fun addLyricsToAll() = BatchWorker.start(getApplication(), BatchKind.LYRICS)

    private val _lyricsSearch = MutableStateFlow(LyricsSearch())
    /** The "Find lyrics" dialog's search. */
    val lyricsSearch: StateFlow<LyricsSearch> = _lyricsSearch.asStateFlow()
    private var searchJob: kotlinx.coroutines.Job? = null

    fun searchLyrics(query: String, durationSec: Int?) {
        if (query.isBlank()) return
        searchJob?.cancel()
        _lyricsSearch.value = LyricsSearch(query = query, loading = true)
        searchJob = viewModelScope.launch {
            _lyricsSearch.value = try {
                LyricsSearch(query = query, results = repo.searchLyrics(query, durationSec), searched = true)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                LyricsSearch(query = query, error = "LRCLIB can't be reached right now. Try again later, or paste the lyrics.")
            }
        }
    }

    fun clearLyricsSearch() {
        searchJob?.cancel()
        _lyricsSearch.value = LyricsSearch()
    }

    /** Saves the lyrics of a search result the user picked. */
    fun chooseLyrics(song: Song, track: LrclibTrack) {
        val text = LyricsFinder.text(track) ?: return
        saveLyrics(song, text)
    }

    fun pasteLyrics(song: Song, text: String) = saveLyrics(song, text.trim())

    private fun saveLyrics(song: Song, text: String) = work("Couldn't save the lyrics") {
        repo.saveLyrics(song, text)
        _message.value = "Lyrics saved"
    }

    fun addLyrics(song: Song) = work("Couldn't add lyrics") {
        _message.value = when (repo.addLyrics(song).lyrics) {
            SongRepository.LyricsOutcome.ADDED -> "Lyrics added"
            SongRepository.LyricsOutcome.ALREADY_THERE -> "This song already has lyrics"
            SongRepository.LyricsOutcome.NOT_ONLINE -> "No lyrics online for this song"
            else -> "The lyrics site can't be reached, try again later"
        }
    }

    private fun work(failure: String, block: suspend () -> Unit) = viewModelScope.launch {
        _busy.value = true
        try {
            block()
        } catch (e: Exception) {
            _message.value = "$failure: ${e.message}"
        } finally {
            _busy.value = false
        }
    }
}

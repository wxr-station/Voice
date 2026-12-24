package voice.core.audiobookshelf.sync

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import kotlin.math.abs
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.SyncedProgress
import voice.core.audiobookshelf.account.SyncedProgressStore
import voice.core.audiobookshelf.api.AbsMediaProgress
import voice.core.audiobookshelf.api.ProgressUpdate
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.itemId
import voice.core.data.Book
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.ListeningEvent
import voice.core.data.isRemote
import voice.core.data.repo.BookRepository
import voice.core.logging.api.Logger
import voice.core.playback.PlayerController
import voice.core.playback.overlay
import voice.core.playback.playstate.PlayStateManager

/**
 * product: Keeps the position of server books in step with the server. The newest position wins:
 * what was played on this device goes up, what was played on another device comes down. A position
 * that couldn't be sent stays different from the [SyncedProgress] and goes up with the next sync.
 */
@SingleIn(AppScope::class)
@Inject
internal class ProgressSync(
  private val http: AudiobookshelfHttp,
  private val bookRepository: BookRepository,
  private val syncedProgressStore: SyncedProgressStore,
  private val playStateManager: PlayStateManager,
  private val playerController: PlayerController,
  private val clock: Clock,
) {

  private val mutex = Mutex()
  private var failedSend = false

  /** product: The books whose last try to send their place failed. */
  val unsent: StateFlow<Set<BookId>>
    field = MutableStateFlow(emptySet())

  /** product: Returns whether every place that had to go up went up. */
  @IgnorableReturnValue
  suspend fun syncAll(
    account: Account,
    serverProgress: List<AbsMediaProgress>,
    fetchedAt: Long? = null,
  ): Boolean = mutex.withLock {
    failedSend = false
    val progressByItem =
      serverProgress
        .filter { it.episodeId == null && it.libraryItemId != null }
        .associateBy { it.libraryItemId!! }
    val syncedProgress = syncedProgressStore.data.first()
    val changes = Changes()
    bookRepository
      .all()
      .filter { it.id.isRemote }
      .forEach { stale ->
        val itemId = stale.id.itemId ?: return@forEach
        // guard: read right before deciding, as sending the books before can take a while
        val book = bookRepository.get(stale.id) ?: return@forEach
        val synced = syncedProgress[book.id.value]
        // guard: a place this phone sent after the snapshot is newer than what the snapshot says
        // guard: a time later than now comes from a clock that went back since, and says nothing
        val sentAfter = synced?.confirmedAt?.takeIf { it <= now() }
        if (fetchedAt != null && sentAfter != null && sentAfter > fetchedAt) return@forEach
        sync(account, book, synced, progressByItem[itemId], changes)
      }
    // perf: one write each, as each write of a book updates the whole library
    bookRepository.updateBooks(changes.positions.keys) { changes.positions.getValue(it.id)(it) }
    if (changes.synced.isNotEmpty()) syncedProgressStore.updateData { it + changes.synced }
    !failedSend
  }

  suspend fun push(
    account: Account,
    bookId: BookId,
  ): Boolean = mutex.withLock {
    val book = bookRepository.get(bookId) ?: return@withLock true
    val synced = syncedProgressStore.data.first()[bookId.value]
    if (!book.movedAwayFrom(synced) || book.id.itemId == null) {
      if (!isPlaying(bookId)) unsent.update { it - bookId }
      return@withLock true
    }
    val sent = send(account, book, serverLastUpdate = synced?.serverLastUpdate ?: 0)
    if (sent != null) remember(bookId, sent)
    sent != null
  }

  fun markUnsent(bookId: BookId) {
    unsent.update { it + bookId }
  }

  suspend fun markSent(book: Book) = mutex.withLock {
    val previous = syncedProgressStore.data.first()[book.id.value]
    remember(
      book.id,
      book.syncedProgress(serverLastUpdate = previous?.serverLastUpdate ?: 0, now()),
    )
    unsent.update { it - book.id }
  }

  private suspend fun sync(
    account: Account,
    book: Book,
    synced: SyncedProgress?,
    server: AbsMediaProgress?,
    changes: Changes,
  ) {
    val localChanged = book.movedAwayFrom(synced)
    val serverProgress = server?.let(book::progressOnServer)
    // guard: what Voice sent itself comes back with a newer time, which isn't a change of another
    // device
    val serverChanged =
      server != null &&
        serverProgress != null &&
        server.lastUpdate > (synced?.serverLastUpdate ?: -1) &&
        (synced == null || serverProgress.differsFrom(synced))
    if (server != null && synced != null && !serverChanged) {
      // guard: while playing, the stored position lags behind what the server should have
      val agrees =
        !localChanged && !isPlaying(book.id) && serverProgress?.differsFrom(synced) == false
      if (agrees || server.lastUpdate > synced.serverLastUpdate) {
        changes.synced[book.id.value] =
          synced.copy(
            serverLastUpdate = maxOf(server.lastUpdate, synced.serverLastUpdate),
            confirmedAt = if (agrees) now() else synced.confirmedAt,
          )
      }
      if (agrees) unsent.update { it - book.id }
    }
    // product: the server lost the place, for example after a restore, so it isn't confirmed
    // anymore
    if (
      synced?.confirmedAt != null &&
        !localChanged &&
        (serverProgress == null || (!serverChanged && serverProgress.differsFrom(synced)))
    ) {
      changes.synced[book.id.value] = synced.copy(confirmedAt = null)
    }

    when {
      serverChanged && !localChanged -> applyServer(book, synced, server, changes)
      serverChanged && localChanged -> {
        if (
          isPlaying(book.id) || book.content.lastPlayedAt.toEpochMilliseconds() > server.lastUpdate
        ) {
          send(account, book, server.lastUpdate)?.let { changes.synced[book.id.value] = it }
        } else {
          applyServer(book, synced, server, changes)
        }
      }
      localChanged -> {
        send(account, book, synced?.serverLastUpdate ?: 0)?.let {
          changes.synced[book.id.value] = it
        }
      }
    }
  }

  private suspend fun applyServer(
    book: Book,
    synced: SyncedProgress?,
    server: AbsMediaProgress,
    changes: Changes,
  ) {
    val serverProgress = book.progressOnServer(server)
    if (isPlaying(book.id)) {
      // product: what plays here is newer than anything on the server
      return
    }
    if (book.movedAwayFrom(serverProgress)) {
      val position = book.positionAt(serverProgress.positionMs)
      Logger.d("Taking over the position ${serverProgress.positionMs} from the server")
      val live = playerController.livePlaybackState(book.id)
      if (live != null) {
        playerController.setPosition(
          time = position.positionInChapter,
          id = position.chapterId,
          source = ListeningEvent.Source.OtherDevice,
        )
      }
      changes.positions[book.id] = { content ->
        // guard: a pause, a seek or a play since then is newer
        if (
          content.currentChapter != book.content.currentChapter ||
            content.positionInChapter != book.content.positionInChapter ||
            content.lastPlayedAt != book.content.lastPlayedAt
        ) {
          content
        } else {
          content.copy(
            currentChapter = position.chapterId,
            positionInChapter = position.positionInChapter,
            lastPlayedAt =
              maxOf(content.lastPlayedAt, Instant.fromEpochMilliseconds(server.lastUpdate)),
          )
        }
      }
    }
    val moved = book.movedAwayFrom(serverProgress)
    // product: only a place this phone had agreed on can be gone back to, and after a second move
    // the place of this phone stays the one from before the first
    val previous = synced?.let {
      it.movedFromMs?.takeIf { _ -> !book.movedAwayFrom(it) } ?: book.position
    }
    changes.synced[book.id.value] =
      serverProgress.copy(
        confirmedAt = now(),
        fromOtherDevice = moved,
        movedFromMs = previous.takeIf { moved },
      )
    unsent.update { it - book.id }
  }

  private suspend fun send(
    account: Account,
    stored: Book,
    serverLastUpdate: Long,
  ): SyncedProgress? {
    // guard: while the book plays, the stored position lags behind
    val book =
      playerController.livePlaybackState(stored.id)?.takeIf { it.isPlaying }?.let(stored::overlay)
        ?: stored
    val itemId = book.id.itemId ?: return null
    val durationSeconds = book.duration / 1000.0
    val finished = book.isFinished
    val update =
      ProgressUpdate(
        currentTime = book.position / 1000.0,
        duration = durationSeconds,
        progress =
          if (finished) 1.0 else (book.position.toDouble() / book.duration).coerceIn(0.0, 1.0),
        isFinished =
          when {
            finished -> true
            // format: told that a finished book isn't, the server starts it over, which is right
            // for a book at its start
            book.position < BOOK_START_MS -> false
            else -> null
          },
      )
    val sent =
      try {
        val response = http.authenticatedApi(account.serverUrl).updateProgress(itemId, update)
        if (response.reachedServer()) {
          book.syncedProgress(serverLastUpdate, now())
        } else {
          Logger.w("Could not send the progress: HTTP ${response.code()}")
          null
        }
      } catch (_: IOException) {
        null
      }
    unsent.update { if (sent == null) it + book.id else it - book.id }
    if (sent == null) failedSend = true
    return sent
  }

  private fun now(): Long = clock.now().toEpochMilliseconds()

  private fun isPlaying(bookId: BookId): Boolean {
    return playStateManager.playState == PlayStateManager.PlayState.Playing(bookId)
  }

  private suspend fun remember(
    bookId: BookId,
    progress: SyncedProgress,
  ) {
    syncedProgressStore.updateData { it + (bookId.value to progress) }
  }

  /**
   * product: Returns false when the server has a newer place than the move, which then comes with
   * the next sync. Nothing changes here then.
   */
  @IgnorableReturnValue
  suspend fun dismissMoved(
    account: Account?,
    bookId: BookId,
    previousMs: Long,
    movedToMs: Long,
    undo: Boolean,
  ): Boolean = mutex.withLock {
    val synced = syncedProgressStore.data.first()[bookId.value] ?: return@withLock true
    // guard: a newer move came in since the popup showed, it shows again with that one
    if (synced.movedFromMs != previousMs) return@withLock true
    if (abs(synced.positionMs - movedToMs) > SAME_MOVE_MS) return@withLock true
    if (undo && account != null) {
      val book = bookRepository.get(bookId) ?: return@withLock true
      if (serverMovedOn(account, book, synced)) return@withLock false
    }
    // order: read after the request, as the listener may have pressed play while it ran
    val book = bookRepository.get(bookId) ?: return@withLock true
    if (undo && !isPlaying(bookId) && !book.movedAwayFrom(synced)) {
      val position = book.positionAt(previousMs)
      if (playerController.livePlaybackState(bookId) != null) {
        playerController.setPosition(time = position.positionInChapter, id = position.chapterId)
      }
      bookRepository.updateBook(bookId) {
        it.copy(currentChapter = position.chapterId, positionInChapter = position.positionInChapter)
      }
    }
    remember(bookId, synced.copy(movedFromMs = null))
    true
  }

  private suspend fun serverMovedOn(
    account: Account,
    book: Book,
    synced: SyncedProgress,
  ): Boolean {
    val itemId = book.id.itemId ?: return false
    val server =
      try {
        withTimeoutOrNull(MOVED_ON_TIMEOUT) {
          http
            .authenticatedApi(account.serverUrl)
            .progress(itemId)
            .takeIf { it.isSuccessful }
            ?.body()
        }
      } catch (_: IOException) {
        null
      } catch (_: SerializationException) {
        null
      } ?: return false
    return server.lastUpdate > synced.serverLastUpdate &&
      book.progressOnServer(server).differsFrom(synced)
  }

  suspend fun forget(bookIds: Set<BookId>) {
    val keys = bookIds.map { it.value }.toSet()
    syncedProgressStore.updateData { it - keys }
  }
}

private fun Book.syncedProgress(
  serverLastUpdate: Long,
  confirmedAt: Long,
) =
  SyncedProgress(
    positionMs = position,
    finished = isFinished,
    serverLastUpdate = serverLastUpdate,
    confirmedAt = confirmedAt,
    sentHere = true,
  )

internal fun Book.progressOnServer(server: AbsMediaProgress): SyncedProgress {
  val serverPosition = (server.currentTime * 1000).toLong().coerceIn(0, duration)
  return SyncedProgress(
    // product: a book finished elsewhere ends up at its end here, unless it is already in its last
    // seconds
    positionMs =
      if (server.isFinished && duration - serverPosition >= FINISHED_REMAINING_MS) {
        duration
      } else {
        serverPosition
      },
    finished = server.isFinished,
    serverLastUpdate = server.lastUpdate,
  )
}

/** format: Small differences come from rounding the position to the seconds the server stores. */
internal fun Book.movedAwayFrom(
  progress: SyncedProgress?,
  slackMs: Long = 0,
): Boolean {
  if (progress == null) return position > slackMs
  return isFinished != progress.finished ||
    abs(position - progress.positionMs) > POSITION_TOLERANCE_MS + slackMs
}

private fun SyncedProgress.differsFrom(other: SyncedProgress): Boolean {
  return finished != other.finished || abs(positionMs - other.positionMs) > POSITION_TOLERANCE_MS
}

private const val POSITION_TOLERANCE_MS = 1_500

private const val BOOK_START_MS = 1_000

private class Changes {
  val synced = mutableMapOf<String, SyncedProgress>()
  val positions = mutableMapOf<BookId, (BookContent) -> BookContent>()
}

/**
 * guard: OkHttp follows a 302 as a GET, so the 200 of a sign-in page in front of the server would
 * look like the server took the place.
 */
internal fun retrofit2.Response<*>.reachedServer(): Boolean {
  val sent = raw().request.method
  return isSuccessful && sent != "GET"
}

private val MOVED_ON_TIMEOUT = 5.seconds
private const val SAME_MOVE_MS = 5_000L

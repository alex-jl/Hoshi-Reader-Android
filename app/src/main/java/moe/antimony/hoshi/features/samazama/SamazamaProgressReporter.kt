package moe.antimony.hoshi.features.samazama

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.Lazy
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import moe.antimony.hoshi.R
import moe.antimony.hoshi.di.ApplicationScope
import moe.antimony.hoshi.di.FilesDir
import moe.antimony.hoshi.epub.BookRepository
import moe.antimony.hoshi.ui.ErrorDiagnosticEvents
import moe.antimony.hoshi.ui.UiText

internal data class SamazamaProgressUpdate(val bookmeterId: Long, val charactersRead: Int, val totalCharacters: Int)

/**
 * Decides what to send for a book. Only books linked to Bookmeter with a known
 * length are reported, and only when the position or length differs from what was
 * last sent, so moving back (rereading, Mark Unread) also moves samazama's progress back.
 */
internal fun samazamaProgressUpdate(
    bookmeterId: String?,
    totalCharacters: Int?,
    position: Int?,
    lastSent: SamazamaSentProgress?,
): SamazamaProgressUpdate? {
    val id = bookmeterId?.toLongOrNull()?.takeIf { it > 0 } ?: return null
    val total = totalCharacters?.takeIf { it > 0 } ?: return null
    val charactersRead = (position ?: return null).coerceIn(0, total)
    // An unread book that was never reported has nothing to tell samazama.
    if (lastSent == null && charactersRead == 0) return null
    if (lastSent == SamazamaSentProgress(charactersRead, total)) return null
    return SamazamaProgressUpdate(id, charactersRead, total)
}

/**
 * Sends reading positions of Bookmeter-linked books to samazama. Each saved
 * position change schedules one delayed job per book; the job reads the latest
 * position when it runs, so a reading session becomes a few updates.
 */
@Singleton
class SamazamaProgressReporter @Inject constructor(
    private val auth: SamazamaAuth,
    private val client: SamazamaClient,
    private val books: BookRepository,
    private val workManager: Lazy<WorkManager>,
    @param:FilesDir private val filesDir: File,
    @param:ApplicationScope private val appScope: CoroutineScope,
) {
    fun register() {
        appScope.launch {
            books.readingPositionChanges.collect { bookRoot ->
                val account = auth.account.first()
                if (account.signedIn && account.reportProgress) enqueue(bookRoot.name)
            }
        }
    }

    private fun enqueue(folder: String) {
        val request = OneTimeWorkRequestBuilder<SamazamaProgressWorker>()
            .setInitialDelay(ReportDelaySeconds, TimeUnit.SECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(workDataOf(SamazamaProgressWorker.FolderKey to folder))
            .build()
        // KEEP: saves during the delay are picked up when the job reads the latest position.
        workManager.get().enqueueUniqueWork("$UniqueWorkPrefix$folder", ExistingWorkPolicy.KEEP, request)
    }

    /** Sends the book's latest position, repeating while it moved during the request. */
    internal suspend fun report(folder: String) {
        val bookRoot = filesDir.resolve("Books").resolve(folder)
        if (!bookRoot.isDirectory) return
        repeat(MaxSendsPerRun) {
            val account = auth.account.first()
            if (!account.signedIn || !account.reportProgress) return
            val metadata = books.loadMetadata(bookRoot) ?: return
            val bookmeterId = metadata.bookmeterId?.toLongOrNull()
            val update = samazamaProgressUpdate(
                bookmeterId = metadata.bookmeterId,
                totalCharacters = books.loadBookInfo(bookRoot)?.characterCount ?: metadata.characterCount,
                position = books.loadBookmark(bookRoot)?.characterCount,
                lastSent = bookmeterId?.let { auth.sentProgress(it) },
            ) ?: return
            auth.withAccessToken { serverUrl, token ->
                client.recordCharacterProgress(serverUrl, token, update.bookmeterId, update.charactersRead, update.totalCharacters)
            }
            auth.recordSentProgress(update.bookmeterId, SamazamaSentProgress(update.charactersRead, update.totalCharacters))
        }
    }

    private companion object {
        const val UniqueWorkPrefix = "samazama-progress:"
        const val ReportDelaySeconds = 60L
        const val MaxSendsPerRun = 3
    }
}

@HiltWorker
internal class SamazamaProgressWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val reporter: SamazamaProgressReporter,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val folder = inputData.getString(FolderKey) ?: return Result.failure()
        return runSamazamaProgressWork { reporter.report(folder) }
    }

    companion object {
        const val FolderKey = "folder"
    }
}

internal suspend fun runSamazamaProgressWork(report: suspend () -> Unit): ListenableWorker.Result =
    try {
        report()
        ListenableWorker.Result.success()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: SamazamaSignedOutException) {
        ListenableWorker.Result.success()
    } catch (error: SamazamaFunctionException) {
        // The server rejected the values themselves; sending them again won't help.
        ErrorDiagnosticEvents.buffer.record(UiText.Resource(R.string.samazama_progress_failed), error)
        ListenableWorker.Result.failure()
    } catch (error: IOException) {
        ErrorDiagnosticEvents.buffer.record(UiText.Resource(R.string.samazama_progress_failed), error)
        ListenableWorker.Result.retry()
    } catch (error: Exception) {
        ErrorDiagnosticEvents.buffer.record(UiText.Resource(R.string.samazama_progress_failed), error)
        ListenableWorker.Result.failure()
    }

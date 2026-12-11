package moe.antimony.hoshi.features.samazama

import androidx.work.ListenableWorker
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SamazamaProgressReporterTest {
    @Test
    fun reportsOnlyLinkedBooksWithKnownLength() {
        assertNull(samazamaProgressUpdate(bookmeterId = null, totalCharacters = 100, position = 10, lastSent = null))
        assertNull(samazamaProgressUpdate(bookmeterId = "abc", totalCharacters = 100, position = 10, lastSent = null))
        assertNull(samazamaProgressUpdate(bookmeterId = "12", totalCharacters = 0, position = 10, lastSent = null))
        assertNull(samazamaProgressUpdate(bookmeterId = "12", totalCharacters = 100, position = null, lastSent = null))
        assertEquals(
            SamazamaProgressUpdate(12, 10, 100),
            samazamaProgressUpdate(bookmeterId = "12", totalCharacters = 100, position = 10, lastSent = null),
        )
    }

    @Test
    fun sendsAnyChangeFromTheLastSentProgressIncludingDecreases() {
        val sent = SamazamaSentProgress(50, 100)
        assertNull(samazamaProgressUpdate("12", 100, position = 0, lastSent = null))
        assertNull(samazamaProgressUpdate("12", 100, position = 50, lastSent = sent))
        assertEquals(SamazamaProgressUpdate(12, 51, 100), samazamaProgressUpdate("12", 100, position = 51, lastSent = sent))
        assertEquals(SamazamaProgressUpdate(12, 40, 100), samazamaProgressUpdate("12", 100, position = 40, lastSent = sent))
        assertEquals(SamazamaProgressUpdate(12, 0, 100), samazamaProgressUpdate("12", 100, position = 0, lastSent = sent))
        assertEquals(SamazamaProgressUpdate(12, 50, 90), samazamaProgressUpdate("12", 90, position = 50, lastSent = sent))
    }

    @Test
    fun clampsPositionToBookLength() {
        assertEquals(SamazamaProgressUpdate(12, 100, 100), samazamaProgressUpdate("12", 100, position = 150, lastSent = null))
    }

    @Test
    fun workRetriesNetworkFailuresButNotRejectedValues() = runTest {
        assertEquals(ListenableWorker.Result.success(), runSamazamaProgressWork { })
        assertEquals(ListenableWorker.Result.success(), runSamazamaProgressWork { throw SamazamaSignedOutException() })
        assertEquals(ListenableWorker.Result.retry(), runSamazamaProgressWork { throw java.io.IOException("offline") })
        assertEquals(
            ListenableWorker.Result.failure(),
            runSamazamaProgressWork { throw SamazamaFunctionException("books:recordProgress failed: bad") },
        )
    }
}

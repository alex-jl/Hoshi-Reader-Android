package moe.antimony.hoshi.features.samazama

import androidx.work.ListenableWorker
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SamazamaProgressReporterTest {
    @Test
    fun reportsOnlyLinkedBooksWithKnownLength() {
        assertNull(samazamaProgressUpdate(bookmeterId = null, totalCharacters = 100, position = 10, alreadySent = null))
        assertNull(samazamaProgressUpdate(bookmeterId = "abc", totalCharacters = 100, position = 10, alreadySent = null))
        assertNull(samazamaProgressUpdate(bookmeterId = "12", totalCharacters = 0, position = 10, alreadySent = null))
        assertNull(samazamaProgressUpdate(bookmeterId = "12", totalCharacters = 100, position = null, alreadySent = null))
        assertEquals(
            SamazamaProgressUpdate(12, 10, 100),
            samazamaProgressUpdate(bookmeterId = "12", totalCharacters = 100, position = 10, alreadySent = null),
        )
    }

    @Test
    fun sendsOnlyPositionsPastTheFurthestSent() {
        assertNull(samazamaProgressUpdate("12", 100, position = 0, alreadySent = null))
        assertNull(samazamaProgressUpdate("12", 100, position = 40, alreadySent = 50))
        assertNull(samazamaProgressUpdate("12", 100, position = 50, alreadySent = 50))
        assertEquals(SamazamaProgressUpdate(12, 51, 100), samazamaProgressUpdate("12", 100, position = 51, alreadySent = 50))
    }

    @Test
    fun clampsPositionToBookLength() {
        assertEquals(SamazamaProgressUpdate(12, 100, 100), samazamaProgressUpdate("12", 100, position = 150, alreadySent = null))
    }

    @Test
    fun workRetriesNetworkFailuresButNotRejectedValues() = runTest {
        assertEquals(ListenableWorker.Result.success(), runSamazamaProgressWork { })
        assertEquals(ListenableWorker.Result.success(), runSamazamaProgressWork { throw SamazamaSignedOutException() })
        assertEquals(ListenableWorker.Result.retry(), runSamazamaProgressWork { throw java.io.IOException("offline") })
        assertEquals(
            ListenableWorker.Result.failure(),
            runSamazamaProgressWork { throw SamazamaFunctionException("books:setCharactersRead failed: bad") },
        )
    }
}

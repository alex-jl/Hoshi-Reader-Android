package moe.antimony.hoshi.features.bookshelf

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import moe.antimony.hoshi.R
import moe.antimony.hoshi.epub.BookEntry
import moe.antimony.hoshi.epub.BookRepository
import moe.antimony.hoshi.epub.BookSortOption
import moe.antimony.hoshi.ui.UiText
import moe.antimony.hoshi.ui.withErrorDetails

internal sealed interface BookmeterLinkResolution {
    data class Open(val bookId: String) : BookmeterLinkResolution

    /** No book has the ID yet; [candidates] are the books without any Bookmeter link, most recent first. */
    data class Unlinked(val bookmeterId: String, val candidates: List<BookEntry>) : BookmeterLinkResolution
}

/**
 * Picks the book a `hoshi://bookmeter/books/<id>` link opens. [entries] must be in
 * [BookSortOption.Recent] order, so the most recently read book wins when several share the ID.
 */
internal fun resolveBookmeterLink(bookmeterId: String, entries: List<BookEntry>): BookmeterLinkResolution =
    entries.firstOrNull { it.metadata.bookmeterId == bookmeterId }
        ?.let { BookmeterLinkResolution.Open(it.metadata.id) }
        ?: BookmeterLinkResolution.Unlinked(
            bookmeterId = bookmeterId,
            candidates = entries.filter { it.metadata.bookmeterId == null },
        )

internal sealed interface BookmeterLinkEvent {
    data class OpenBook(val bookId: String, val linked: Boolean) : BookmeterLinkEvent
    data class Message(val text: UiText) : BookmeterLinkEvent
}

/** Resolves Bookmeter deep links and lets the user link an unknown ID to an unlinked book. */
@HiltViewModel
internal class BookmeterLinkRequestViewModel @Inject constructor(
    private val bookRepository: BookRepository,
    private val bookshelfRepository: BookshelfRepository,
) : ViewModel() {
    private val _choice = MutableStateFlow<BookmeterLinkResolution.Unlinked?>(null)

    /** Non-null while the user is choosing a book for an unknown ID. */
    val choice: StateFlow<BookmeterLinkResolution.Unlinked?> = _choice.asStateFlow()

    private val _events = Channel<BookmeterLinkEvent>(Channel.BUFFERED)
    val events: Flow<BookmeterLinkEvent> = _events.receiveAsFlow()

    fun open(bookmeterId: String) {
        _choice.value = null
        viewModelScope.launch {
            try {
                val entries = bookRepository.loadBookEntries(BookSortOption.Recent)
                when (val resolution = resolveBookmeterLink(bookmeterId, entries)) {
                    is BookmeterLinkResolution.Open -> _events.send(BookmeterLinkEvent.OpenBook(resolution.bookId, linked = false))
                    is BookmeterLinkResolution.Unlinked -> if (resolution.candidates.isEmpty()) {
                        _events.send(BookmeterLinkEvent.Message(UiText.Resource(R.string.bookshelf_bookmeter_not_found, listOf(bookmeterId))))
                    } else {
                        _choice.value = resolution
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _events.send(BookmeterLinkEvent.Message(UiText.Resource(R.string.bookshelf_bookmeter_open_failed).withErrorDetails(error)))
            }
        }
    }

    fun link(entry: BookEntry) {
        val bookmeterId = _choice.value?.bookmeterId ?: return
        _choice.value = null
        viewModelScope.launch {
            try {
                bookshelfRepository.setBookmeterId(entry, bookmeterId)
                _events.send(BookmeterLinkEvent.OpenBook(entry.metadata.id, linked = true))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _events.send(BookmeterLinkEvent.Message(UiText.Resource(R.string.bookshelf_bookmeter_link_failed).withErrorDetails(error)))
            }
        }
    }

    fun dismiss() {
        _choice.value = null
    }
}

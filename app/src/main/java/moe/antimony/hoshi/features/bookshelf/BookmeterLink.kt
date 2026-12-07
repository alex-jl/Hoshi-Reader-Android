package moe.antimony.hoshi.features.bookshelf

/**
 * Bookmeter book links: `https://bookmeter.com/books/<numeric id>`, and the matching app deep link
 * `hoshi://bookmeter/books/<numeric id>` that opens the book linked to that ID.
 */
internal object BookmeterLink {
    private val bareId = Regex("""\d+""")
    private val bookUrl = Regex(
        """(?:https?://)?(?:www\.)?bookmeter\.com/books/(\d+)(?:[/?#].*)?""",
        RegexOption.IGNORE_CASE,
    )
    private val deepLink = Regex("""hoshi://bookmeter/books/(\d+)/?(?:[?#].*)?""")

    fun url(id: String): String = "https://bookmeter.com/books/$id"

    /**
     * Parses user input into a Bookmeter book ID, ignoring whitespace that keyboards may insert.
     * Returns [Parsed.Cleared] for blank input and [Parsed.Invalid] when nothing matches.
     */
    fun parse(input: String): Parsed {
        val text = input.filterNot(Char::isWhitespace)
        if (text.isEmpty()) return Parsed.Cleared
        val id = bareId.matchEntire(text)?.value
            ?: bookUrl.matchEntire(text)?.groupValues?.get(1)
            ?: return Parsed.Invalid
        return Parsed.Id(id)
    }

    /** The bare ID to show in place of [text] while editing, or null when [text] should stay as typed. */
    fun editTextId(text: String): String? =
        (parse(text) as? Parsed.Id)?.value?.takeIf { it != text }

    /** Returns the Bookmeter ID of a `hoshi://bookmeter/books/<id>` deep link, or null for any other URI. */
    fun idFromDeepLink(uri: String?): String? =
        uri?.let { deepLink.matchEntire(it)?.groupValues?.get(1) }

    sealed interface Parsed {
        data object Cleared : Parsed
        data object Invalid : Parsed
        data class Id(val value: String) : Parsed
    }
}

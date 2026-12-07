package moe.antimony.hoshi.features.bookshelf

/** Bookmeter book links: `https://bookmeter.com/books/<numeric id>`. */
internal object BookmeterLink {
    private val bareId = Regex("""\d+""")
    private val bookUrl = Regex(
        """(?:https?://)?(?:www\.)?bookmeter\.com/books/(\d+)(?:[/?#].*)?""",
        RegexOption.IGNORE_CASE,
    )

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

    sealed interface Parsed {
        data object Cleared : Parsed
        data object Invalid : Parsed
        data class Id(val value: String) : Parsed
    }
}

package app.hearth.domain

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * Finds and fills the blanks of a saved prompt, each written as a name between doubled braces: `{{topic}}`.
 *
 * A name is one to thirty letters, digits, spaces, hyphens or underscores once the spaces around it are taken off,
 * and is the same name whatever its case. Anything else between braces is plain text and is left as it is written.
 * Three names are filled in by the app and never asked for: `date`, `time` and `clipboard`.
 */
object PromptBlanks {
    /** The most characters a blank's name may hold. */
    const val MAXIMUM_NAME_LENGTH = 30

    /** What the app fills in for itself, already written out as it is to appear. */
    data class BuiltIns(
        /** Today's date, written out: "30 December 2026". */
        val date: String,
        /** The time now, in the short style: "14:05". */
        val time: String,
        /** The text on the clipboard, empty when it holds none or the prompt does not ask for it. */
        val clipboard: String,
    ) {
        companion object {
            /** The date and time of a moment, written as the given locale writes them in the given time zone. */
            fun at(now: Long, clipboard: String, locale: Locale = Locale.getDefault(), zone: ZoneId = ZoneId.systemDefault()): BuiltIns {
                val moment = Instant.ofEpochMilli(now).atZone(zone)
                return BuiltIns(
                    date = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale).format(moment),
                    time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).format(moment),
                    clipboard = clipboard,
                )
            }
        }
    }

    private const val DATE = "date"
    private const val TIME = "time"
    private const val CLIPBOARD = "clipboard"

    /** Doubled braces with no brace between them: what may be a blank. */
    private val PATTERN = Regex("\\{\\{([^\\{\\}]*)\\}\\}")

    /**
     * The blanks to ask the user for, in the order they first appear. A name used again, in whatever case, is listed
     * once, as it was first written; the names the app fills in for itself are left out.
     */
    fun names(text: String): List<String> {
        val seen = mutableSetOf(DATE, TIME, CLIPBOARD)
        return allNames(text).filter { seen.add(it.lowercase(Locale.ROOT)) }
    }

    /** Whether the text asks for what is on the clipboard, which is not to be read unless it does. */
    fun usesClipboard(text: String): Boolean = allNames(text).any { it.lowercase(Locale.ROOT) == CLIPBOARD }

    /**
     * The text with every blank filled: the app's own from [builtIns], the others from [values] by name, whatever
     * its case. A blank with no value is filled with nothing. What is filled in is not read again for blanks.
     */
    fun filling(text: String, values: Map<String, String>, builtIns: BuiltIns): String {
        val byName = values.entries.associate { it.key.lowercase(Locale.ROOT) to it.value }
        return PATTERN.replace(text) { match ->
            when (val name = name(match.groupValues[1])?.lowercase(Locale.ROOT)) {
                null -> match.value
                DATE -> builtIns.date
                TIME -> builtIns.time
                CLIPBOARD -> builtIns.clipboard
                else -> byName[name].orEmpty()
            }
        }
    }

    /** The name of every blank in the text, in order, repeats and the app's own among them. */
    private fun allNames(text: String): List<String> = PATTERN.findAll(text).mapNotNull { name(it.groupValues[1]) }.toList()

    /** The name written between a pair of braces, trimmed, or `null` if what is written there is not a name. */
    private fun name(content: String): String? {
        val name = content.trim { Character.isSpaceChar(it) || it == '\t' }
        val isName = name.all { it.isLetterOrDigit() || it == ' ' || it == '-' || it == '_' }
        return name.takeIf { isName && it.length in 1..MAXIMUM_NAME_LENGTH }
    }
}

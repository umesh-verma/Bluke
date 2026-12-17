package dev.arnv.bluke.ui

import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

// ── Macros shared by the controller and the keyboard ──

/** Quick-play slots M1-M4: on-screen buttons on the controller, Fn+1-4 on the keyboard. */
internal const val MACRO_SLOT_COUNT = 4
internal const val MACRO_MAX_COUNT = 16
internal const val MACRO_MAX_DURATION_MILLIS = 60_000L
internal const val MACRO_MAX_NAME_LENGTH = 32

/**
 * Pause between the end of one loop and the start of the next. A loop that ends by
 * releasing a key and restarts by pressing it again needs a visible gap, or hosts
 * that poll once per frame never see the release.
 */
internal const val MACRO_LOOP_GAP_MILLIS = 50L

/** What the shared macro menus, dialogs and settings rows need to know about a macro. */
internal interface SavedMacro {
    val id: String
    val name: String
    val loop: Boolean
    /** Quick-play slot (0 = M1), or null when the macro has none. */
    val slot: Int?
    val durationMillis: Long
    val pressCount: Int
}

/**
 * Plays [items] on their recorded schedule, emitting each one when it is due. Waits
 * are measured from the start of each pass rather than from the previous item, so
 * timing does not drift over a long macro or many loops.
 */
internal suspend fun <T> playMacroTimeline(
    items: List<T>,
    timeOf: (T) -> Long,
    loop: Boolean,
    clock: () -> Long,
    waitUntil: suspend (Long) -> Unit,
    emit: (T) -> Unit,
) {
    if (items.isEmpty()) return
    val passLength = timeOf(items.last()) + MACRO_LOOP_GAP_MILLIS
    var passStart = clock()
    while (true) {
        for (item in items) {
            waitUntil(passStart + timeOf(item))
            emit(item)
        }
        if (!loop) return
        // If playback fell behind (a long pause), restart from now instead of rushing.
        passStart = maxOf(passStart + passLength, clock())
    }
}

/** First free quick-play slot, or null when all are taken. */
internal fun firstFreeMacroSlot(macros: List<SavedMacro>): Int? {
    val used = macros.mapNotNullTo(HashSet()) { it.slot }
    return (0 until MACRO_SLOT_COUNT).firstOrNull { it !in used }
}

/** Gives [slot] to the macro with [id]; whichever macro held that slot loses it. */
internal inline fun <T : SavedMacro> assignMacroSlot(
    macros: List<T>,
    id: String,
    slot: Int?,
    withSlot: (T, Int?) -> T,
): List<T> = macros.map { macro ->
    when {
        macro.id == id -> withSlot(macro, slot)
        slot != null && macro.slot == slot -> withSlot(macro, null)
        else -> macro
    }
}

/** "Macro 1", "Macro 2"... using the first number whose name is not taken yet. */
internal fun nextMacroName(existingNames: Collection<String>, format: (Int) -> String): String {
    val taken = existingNames.mapTo(HashSet()) { it.trim().lowercase() }
    var number = 1
    while (format(number).trim().lowercase() in taken) number++
    return format(number)
}

internal fun cleanMacroName(name: String): String =
    name.replace(Regex("\\s+"), " ").trim().take(MACRO_MAX_NAME_LENGTH)

/** Recording timer text, "0:07". */
internal fun formatMacroClock(millis: Long): String {
    val seconds = (millis / 1000L).coerceAtLeast(0L)
    return "%d:%02d".format(Locale.ROOT, seconds / 60, seconds % 60)
}

// ── Storage helpers shared by both formats ──
// Each macro is one line: id <TAB> url-encoded name <TAB> loop (0/1) <TAB> slot (- for none) <TAB> body

internal fun encodeMacroLine(macro: SavedMacro, body: String): String = buildString {
    append(macro.id.filter { it.isLetterOrDigit() || it == '-' })
    append('\t')
    append(URLEncoder.encode(macro.name, "UTF-8"))
    append('\t')
    append(if (macro.loop) '1' else '0')
    append('\t')
    append(macro.slot?.toString() ?: "-")
    append('\t')
    append(body)
}

internal class MacroLineFields(
    val id: String,
    val name: String,
    val loop: Boolean,
    val slot: Int?,
    val body: String,
)

internal fun decodeMacroLine(line: String): MacroLineFields? = runCatching {
    val fields = line.split('\t')
    if (fields.size != 5) return null
    val id = fields[0].takeIf { it.isNotEmpty() } ?: return null
    MacroLineFields(
        id = id,
        name = cleanMacroName(URLDecoder.decode(fields[1], "UTF-8")).ifEmpty { id.take(8) },
        loop = fields[2] == "1",
        slot = fields[3].toIntOrNull()?.takeIf { it in 0 until MACRO_SLOT_COUNT },
        body = fields[4],
    )
}.getOrNull()

/** Decodes every line after [header], keeping ids and slots unique and the count capped. */
internal inline fun <T : SavedMacro> decodeMacroLines(
    encoded: String?,
    header: String,
    decode: (MacroLineFields) -> T?,
    crossinline withoutSlot: (T) -> T,
): List<T> {
    if (encoded.isNullOrBlank()) return emptyList()
    val lines = encoded.split('\n')
    if (lines.first().trim() != header) return emptyList()
    val usedSlots = HashSet<Int>()
    val usedIds = HashSet<String>()
    val result = ArrayList<T>()
    for (line in lines.drop(1)) {
        val fields = decodeMacroLine(line) ?: continue
        val macro = runCatching { decode(fields) }.getOrNull() ?: continue
        if (!usedIds.add(macro.id)) continue
        val slot = macro.slot
        result += if (slot != null && !usedSlots.add(slot)) withoutSlot(macro) else macro
        if (result.size >= MACRO_MAX_COUNT) break
    }
    return result
}

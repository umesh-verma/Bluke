package dev.arnv.bluke.ui

// ── Keyboard macros ──
//
// A keyboard macro is a recording of key presses and releases on the on-screen
// keyboard, stamped with milliseconds since the first press. Playback sends the same
// key events on the same schedule, alongside whatever the user is typing.

internal const val KEYBOARD_MACRO_MAX_EVENTS = 2_000

/** Gap before the releases added to a recording that ended with keys still held. */
internal const val KEYBOARD_MACRO_RELEASE_GAP_MILLIS = 16L

private const val KEYBOARD_CODEC_HEADER = "bluke-keyboard-macros 1"

// HID usage of the "1" key; 1-4 are consecutive.
private const val HID_KEY_1 = 0x1E

internal data class KeyboardMacroEvent(val atMillis: Long, val keyCode: Int, val pressed: Boolean)

internal data class KeyboardMacro(
    override val id: String,
    override val name: String,
    val events: List<KeyboardMacroEvent>,
    override val loop: Boolean = false,
    /** Fn shortcut (0 = Fn+1), or null when the macro has none. */
    override val slot: Int? = null,
) : SavedMacro {
    override val durationMillis: Long get() = events.lastOrNull()?.atMillis ?: 0L
    override val pressCount: Int get() = events.count { it.pressed }
}

/**
 * Keys a macro may contain: standard keys and modifiers. The local-only Fn key and
 * media keys are never recorded, since they are not part of the keyboard report.
 */
internal fun isRecordableKeyCode(keyCode: Int): Boolean = keyCode in 0x04..0xE7

/** Fn + 1-4 play the keyboard macros in slots M1-M4. */
internal fun keyboardMacroSlotForFnKey(keyCode: Int): Int? =
    (keyCode - HID_KEY_1).takeIf { it in 0 until MACRO_SLOT_COUNT }

internal fun keyboardMacroFnKeyForSlot(slot: Int): Int = HID_KEY_1 + slot

/**
 * Records key presses and releases. Timing starts at the first press, so the pause
 * between tapping Record and typing the first key is not kept.
 */
internal class KeyboardMacroRecorder(private val clock: () -> Long) {
    private val events = ArrayList<KeyboardMacroEvent>()
    private val held = LinkedHashSet<Int>()
    private var originAt: Long? = null

    var isRecording: Boolean = false
        private set

    fun start() {
        events.clear()
        held.clear()
        originAt = null
        isRecording = true
    }

    /** Milliseconds recorded since the first press; 0 until a key is pressed. */
    fun elapsedMillis(): Long = originAt?.let { (clock() - it).coerceAtLeast(0L) } ?: 0L

    /** Recordings have no time limit; they stop only when they hold as many events as can be stored. */
    val isFull: Boolean
        get() = events.size >= KEYBOARD_MACRO_MAX_EVENTS

    /**
     * Adds one key event. Returns false when the recording has hit its size
     * limit and should be stopped.
     */
    fun capture(keyCode: Int, pressed: Boolean): Boolean {
        if (!isRecording) return false
        if (!isRecordableKeyCode(keyCode)) return true
        val now = clock()
        val origin = originAt
        if (origin == null) {
            if (!pressed) return true
            originAt = now
            held += keyCode
            events += KeyboardMacroEvent(0L, keyCode, true)
            return true
        }
        if (isFull) return false
        val changed = if (pressed) held.add(keyCode) else held.remove(keyCode)
        if (changed) events += KeyboardMacroEvent(now - origin, keyCode, pressed)
        return !isFull
    }

    /** Ends the recording and returns its events, or an empty list if nothing was pressed. */
    fun stop(): List<KeyboardMacroEvent> {
        if (!isRecording) return emptyList()
        isRecording = false
        val origin = originAt ?: return emptyList()
        val stoppedAt = (clock() - origin).coerceAtLeast(0L)
        val result = sanitizeKeyboardMacroEvents(events, stoppedAt)
        events.clear()
        held.clear()
        originAt = null
        return result
    }

    fun cancel() {
        isRecording = false
        events.clear()
        held.clear()
        originAt = null
    }
}

/**
 * Makes a key sequence safe to play: drops presses of keys already down and releases
 * of keys that are up, starts it at 0 ms, and releases every key still down at the
 * end, so a macro can never leave a key held on the host.
 */
internal fun sanitizeKeyboardMacroEvents(
    events: List<KeyboardMacroEvent>,
    endAtMillis: Long = 0L,
): List<KeyboardMacroEvent> {
    val held = LinkedHashSet<Int>()
    val result = ArrayList<KeyboardMacroEvent>(events.size + 2)
    var offset: Long? = null
    var lastAt = 0L
    for (event in events) {
        if (!isRecordableKeyCode(event.keyCode)) continue
        val changed = if (event.pressed) held.add(event.keyCode) else held.remove(event.keyCode)
        if (!changed) continue
        val base = offset ?: event.atMillis.also { offset = it }
        val at = (event.atMillis - base).coerceAtLeast(lastAt)
        result += KeyboardMacroEvent(at, event.keyCode, event.pressed)
        lastAt = at
    }
    if (held.isNotEmpty()) {
        val releaseAt = maxOf(endAtMillis - (offset ?: 0L), lastAt + KEYBOARD_MACRO_RELEASE_GAP_MILLIS)
        // Newest first, so modifiers pressed before a key come up after it.
        for (keyCode in held.toList().asReversed()) result += KeyboardMacroEvent(releaseAt, keyCode, false)
    }
    return result
}

/**
 * Sends a playing macro's key events alongside what the user is holding. A key the
 * user is already holding is not pressed or released again by the macro, and the
 * screen skips the user's release of a key the macro still holds, so neither side
 * lets go of the other's key.
 */
internal class KeyboardMacroOutput(
    private val isHeldByUser: (Int) -> Boolean,
    private val sendKey: (Int, Boolean) -> Unit,
) {
    private val held = LinkedHashSet<Int>()

    val heldKeys: List<Int> get() = held.toList()

    fun holds(keyCode: Int): Boolean = keyCode in held

    fun apply(event: KeyboardMacroEvent) {
        val changed = if (event.pressed) held.add(event.keyCode) else held.remove(event.keyCode)
        if (changed && !isHeldByUser(event.keyCode)) sendKey(event.keyCode, event.pressed)
    }

    /** Releases everything the macro still holds, newest first. */
    fun releaseAll() {
        for (keyCode in held.toList().asReversed()) apply(KeyboardMacroEvent(0L, keyCode, false))
    }
}

// ── Storage format ──
// One header line, then one line per macro (see encodeMacroLine) whose body holds the
// events, separated by ';' as "delta ms,key code,d|u" (down or up).

internal fun encodeKeyboardMacros(macros: List<KeyboardMacro>): String = buildString {
    append(KEYBOARD_CODEC_HEADER)
    for (macro in macros) {
        var previousAt = 0L
        val body = macro.events.joinToString(";") { event ->
            val delta = event.atMillis - previousAt
            previousAt = event.atMillis
            "$delta,${event.keyCode},${if (event.pressed) 'd' else 'u'}"
        }
        append('\n').append(encodeMacroLine(macro, body))
    }
}

/** Reads macros written by [encodeKeyboardMacros]. Damaged lines are skipped, never fatal. */
internal fun decodeKeyboardMacros(encoded: String?): List<KeyboardMacro> =
    decodeMacroLines(encoded, KEYBOARD_CODEC_HEADER, ::decodeKeyboardMacroFields) { it.copy(slot = null) }

private fun decodeKeyboardMacroFields(fields: MacroLineFields): KeyboardMacro? {
    var at = 0L
    val events = fields.body.split(';').take(KEYBOARD_MACRO_MAX_EVENTS + 1).map { token ->
        val parts = token.split(',')
        require(parts.size == 3)
        val delta = parts[0].toLong()
        require(delta >= 0)
        at += delta
        val pressed = when (parts[2]) {
            "d" -> true
            "u" -> false
            else -> throw IllegalArgumentException("bad key state")
        }
        KeyboardMacroEvent(at, parts[1].toInt(), pressed)
    }
    val safeEvents = sanitizeKeyboardMacroEvents(events)
    if (safeEvents.isEmpty()) return null
    return KeyboardMacro(
        id = fields.id,
        name = fields.name,
        events = safeEvents,
        loop = fields.loop,
        slot = fields.slot,
    )
}

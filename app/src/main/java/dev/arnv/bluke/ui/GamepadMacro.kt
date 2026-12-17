package dev.arnv.bluke.ui

import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.math.abs
import kotlin.math.roundToInt

// ── Controller macros ──
//
// A macro is a recording of the controller's complete input state over time: every
// button, D-pad and stick change, stamped with milliseconds since the first input.
// Playback replays the same states on the same schedule and merges them with
// whatever the player is doing live, so a stick can still be steered during a combo.

/** On-screen macro buttons (M1-M4) a macro can be pinned to. */
internal const val GAMEPAD_MACRO_SLOT_COUNT = 4
internal const val GAMEPAD_MACRO_MAX_COUNT = 16
internal const val GAMEPAD_MACRO_MAX_DURATION_MILLIS = 60_000L
internal const val GAMEPAD_MACRO_MAX_FRAMES = 3_000
internal const val GAMEPAD_MACRO_MAX_NAME_LENGTH = 32

/**
 * Stick-only changes closer together than this are folded into one frame. Sticks
 * report on every touch event; ~60 updates a second is plenty for playback and
 * keeps a minute of stick movement small enough to store.
 */
internal const val GAMEPAD_MACRO_STICK_SPACING_MILLIS = 16L

/**
 * Pause between the end of one loop and the start of the next. A loop that ends by
 * releasing a button and restarts by pressing it again needs a visible gap, or games
 * that poll once per frame never see the release.
 */
internal const val GAMEPAD_MACRO_LOOP_GAP_MILLIS = 50L

private const val STICK_DEAD_ZONE = 0.02f
private const val STICK_STORAGE_SCALE = 1000f
private const val CODEC_HEADER = "bluke-macros 1"

/** One complete controller state, the same fields a single gamepad HID report carries. */
internal data class GamepadInputState(
    val buttons: Int = 0,
    val dpad: Int = 0,
    val leftX: Float = 0f,
    val leftY: Float = 0f,
    val rightX: Float = 0f,
    val rightY: Float = 0f,
) {
    val leftStickActive: Boolean get() = abs(leftX) > STICK_DEAD_ZONE || abs(leftY) > STICK_DEAD_ZONE
    val rightStickActive: Boolean get() = abs(rightX) > STICK_DEAD_ZONE || abs(rightY) > STICK_DEAD_ZONE
    val isNeutral: Boolean get() = buttons == 0 && dpad == 0 && !leftStickActive && !rightStickActive

    /** Rounds sticks to the stored resolution so a saved macro replays exactly as recorded. */
    fun quantized(): GamepadInputState = copy(
        leftX = quantizeStick(leftX),
        leftY = quantizeStick(leftY),
        rightX = quantizeStick(rightX),
        rightY = quantizeStick(rightY),
    )

    companion object {
        val NEUTRAL = GamepadInputState()
    }
}

private fun quantizeStick(value: Float): Float =
    (value.coerceIn(-1f, 1f) * STICK_STORAGE_SCALE).roundToInt() / STICK_STORAGE_SCALE

internal data class GamepadMacroFrame(val atMillis: Long, val state: GamepadInputState)

internal data class GamepadMacro(
    val id: String,
    val name: String,
    val frames: List<GamepadMacroFrame>,
    val loop: Boolean = false,
    /** Index of the on-screen macro button (0 = M1), or null when not on the controller. */
    val slot: Int? = null,
) {
    val durationMillis: Long get() = frames.lastOrNull()?.atMillis ?: 0L
    val pressCount: Int get() = gamepadMacroPressCount(frames)
}

/** Number of button and D-pad presses (rising edges) in a recording. */
internal fun gamepadMacroPressCount(frames: List<GamepadMacroFrame>): Int {
    var previous = GamepadInputState.NEUTRAL
    var presses = 0
    for (frame in frames) {
        presses += (frame.state.buttons and previous.buttons.inv()).countOneBits()
        presses += (frame.state.dpad and previous.dpad.inv()).countOneBits()
        previous = frame.state
    }
    return presses
}

/**
 * The report actually sent while a macro plays: the macro's buttons are added to the
 * player's, and a macro's D-pad or stick takes over only while the macro is using it.
 */
internal fun mergeGamepadInput(live: GamepadInputState, macro: GamepadInputState?): GamepadInputState {
    if (macro == null) return live
    val leftFromMacro = macro.leftStickActive
    val rightFromMacro = macro.rightStickActive
    return GamepadInputState(
        buttons = live.buttons or macro.buttons,
        dpad = if (macro.dpad != 0) macro.dpad else live.dpad,
        leftX = if (leftFromMacro) macro.leftX else live.leftX,
        leftY = if (leftFromMacro) macro.leftY else live.leftY,
        rightX = if (rightFromMacro) macro.rightX else live.rightX,
        rightY = if (rightFromMacro) macro.rightY else live.rightY,
    )
}

/**
 * Records controller states as they change. Timing starts at the first input, so
 * the pause between tapping Record and pressing the first button is not kept.
 */
internal class GamepadMacroRecorder(private val clock: () -> Long) {
    private val frames = ArrayList<GamepadMacroFrame>()
    private var originAt: Long? = null

    var isRecording: Boolean = false
        private set

    fun start() {
        frames.clear()
        originAt = null
        isRecording = true
    }

    /** Milliseconds recorded since the first input; 0 until something is pressed. */
    fun elapsedMillis(): Long = originAt?.let { (clock() - it).coerceAtLeast(0L) } ?: 0L

    val isFull: Boolean
        get() = frames.size >= GAMEPAD_MACRO_MAX_FRAMES ||
            elapsedMillis() >= GAMEPAD_MACRO_MAX_DURATION_MILLIS

    /**
     * Adds the controller's current state. Returns false when the recording has hit
     * its length or size limit and should be stopped.
     */
    fun capture(state: GamepadInputState): Boolean {
        if (!isRecording) return false
        val current = state.quantized()
        val now = clock()
        val origin = originAt
        if (origin == null) {
            if (current.isNeutral) return true
            originAt = now
            frames += GamepadMacroFrame(0L, current)
            return true
        }
        if (isFull) return false

        val at = now - origin
        val last = frames.last()
        if (last.state == current) return true
        val stickOnlyChange = last.state.buttons == current.buttons && last.state.dpad == current.dpad
        if (stickOnlyChange && at - last.atMillis < GAMEPAD_MACRO_STICK_SPACING_MILLIS) {
            // Keep the newest stick position; it moves less than one spacing earlier.
            frames[frames.lastIndex] = last.copy(state = current)
        } else {
            frames += GamepadMacroFrame(at, current)
        }
        return !isFull
    }

    /** Ends the recording and returns its frames, or an empty list if nothing was pressed. */
    fun stop(): List<GamepadMacroFrame> {
        if (!isRecording) return emptyList()
        isRecording = false
        val origin = originAt ?: return emptyList()
        val stoppedAt = (clock() - origin).coerceIn(0L, GAMEPAD_MACRO_MAX_DURATION_MILLIS)
        val result = normalizeGamepadMacroFrames(frames, stoppedAt)
        frames.clear()
        originAt = null
        return result
    }

    fun cancel() {
        isRecording = false
        frames.clear()
        originAt = null
    }
}

/**
 * Cleans up a recording: drops repeats and leading idle time, starts it at 0 ms and
 * makes sure it ends with everything released, so a macro can never leave a button
 * held on the host.
 */
internal fun normalizeGamepadMacroFrames(
    frames: List<GamepadMacroFrame>,
    endAtMillis: Long,
): List<GamepadMacroFrame> {
    val firstActive = frames.indexOfFirst { !it.state.isNeutral }
    if (firstActive < 0) return emptyList()
    val offset = frames[firstActive].atMillis
    val result = ArrayList<GamepadMacroFrame>(frames.size - firstActive + 1)
    for (index in firstActive until frames.size) {
        val frame = frames[index]
        if (result.isNotEmpty() && result.last().state == frame.state) continue
        val at = (frame.atMillis - offset).coerceAtLeast(result.lastOrNull()?.atMillis ?: 0L)
        result += GamepadMacroFrame(at, frame.state)
    }
    val last = result.last()
    if (!last.state.isNeutral) {
        val releaseAt = maxOf(endAtMillis - offset, last.atMillis + GAMEPAD_MACRO_STICK_SPACING_MILLIS)
        result += GamepadMacroFrame(releaseAt, GamepadInputState.NEUTRAL)
    }
    return result
}

/**
 * Plays [frames] on their recorded schedule, emitting each state when it is due.
 * Waits are measured from the start of each pass rather than from the previous
 * frame, so timing does not drift over a long macro or many loops.
 */
internal suspend fun playGamepadMacro(
    frames: List<GamepadMacroFrame>,
    loop: Boolean,
    clock: () -> Long,
    waitUntil: suspend (Long) -> Unit,
    emit: (GamepadInputState) -> Unit,
) {
    if (frames.isEmpty()) return
    val passLength = frames.last().atMillis + GAMEPAD_MACRO_LOOP_GAP_MILLIS
    var passStart = clock()
    while (true) {
        for (frame in frames) {
            waitUntil(passStart + frame.atMillis)
            emit(frame.state)
        }
        if (!loop) return
        // If playback fell behind (a long pause), restart from now instead of rushing.
        passStart = maxOf(passStart + passLength, clock())
    }
}

/** First free on-screen macro button, or null when all are taken. */
internal fun firstFreeGamepadMacroSlot(macros: List<GamepadMacro>): Int? {
    val used = macros.mapNotNullTo(HashSet()) { it.slot }
    return (0 until GAMEPAD_MACRO_SLOT_COUNT).firstOrNull { it !in used }
}

/** Gives [slot] to the macro with [id]; whichever macro held that slot loses it. */
internal fun assignGamepadMacroSlot(
    macros: List<GamepadMacro>,
    id: String,
    slot: Int?,
): List<GamepadMacro> = macros.map { macro ->
    when {
        macro.id == id -> macro.copy(slot = slot)
        slot != null && macro.slot == slot -> macro.copy(slot = null)
        else -> macro
    }
}

/** "Macro 1", "Macro 2"... using the first number whose name is not taken yet. */
internal fun nextGamepadMacroName(existingNames: Collection<String>, format: (Int) -> String): String {
    val taken = existingNames.mapTo(HashSet()) { it.trim().lowercase() }
    var number = 1
    while (format(number).trim().lowercase() in taken) number++
    return format(number)
}

internal fun cleanGamepadMacroName(name: String): String =
    name.replace(Regex("\\s+"), " ").trim().take(GAMEPAD_MACRO_MAX_NAME_LENGTH)

/** Recording timer text, "0:07". */
internal fun formatGamepadMacroClock(millis: Long): String {
    val seconds = (millis / 1000L).coerceAtLeast(0L)
    return "%d:%02d".format(java.util.Locale.ROOT, seconds / 60, seconds % 60)
}

// ── Storage format ──
// One header line, then one line per macro:
//   id <TAB> url-encoded name <TAB> loop (0/1) <TAB> slot (- for none) <TAB> frames
// Frames are separated by ';' as "delta ms,buttons,dpad" with ",lx,ly,rx,ry" added
// only when a stick is off centre. Stick values are stored as thousandths.

internal fun encodeGamepadMacros(macros: List<GamepadMacro>): String = buildString {
    append(CODEC_HEADER)
    for (macro in macros) {
        append('\n')
        append(macro.id.filter { it.isLetterOrDigit() || it == '-' })
        append('\t')
        append(URLEncoder.encode(macro.name, "UTF-8"))
        append('\t')
        append(if (macro.loop) '1' else '0')
        append('\t')
        append(macro.slot?.toString() ?: "-")
        append('\t')
        var previousAt = 0L
        macro.frames.forEachIndexed { index, frame ->
            if (index > 0) append(';')
            val state = frame.state
            append(frame.atMillis - previousAt).append(',')
            append(state.buttons).append(',')
            append(state.dpad)
            if (state.leftStickActive || state.rightStickActive) {
                for (value in floatArrayOf(state.leftX, state.leftY, state.rightX, state.rightY)) {
                    append(',').append((value * STICK_STORAGE_SCALE).roundToInt())
                }
            }
            previousAt = frame.atMillis
        }
    }
}

/** Reads macros written by [encodeGamepadMacros]. Damaged lines are skipped, never fatal. */
internal fun decodeGamepadMacros(encoded: String?): List<GamepadMacro> {
    if (encoded.isNullOrBlank()) return emptyList()
    val lines = encoded.split('\n')
    if (lines.first().trim() != CODEC_HEADER) return emptyList()
    val usedSlots = HashSet<Int>()
    val usedIds = HashSet<String>()
    return lines.drop(1).mapNotNull { line ->
        decodeGamepadMacroLine(line)?.let { macro ->
            if (!usedIds.add(macro.id)) return@let null
            if (macro.slot != null && !usedSlots.add(macro.slot)) macro.copy(slot = null) else macro
        }
    }.take(GAMEPAD_MACRO_MAX_COUNT)
}

private fun decodeGamepadMacroLine(line: String): GamepadMacro? = runCatching {
    val fields = line.split('\t')
    if (fields.size != 5) return null
    val id = fields[0].takeIf { it.isNotEmpty() } ?: return null
    val name = cleanGamepadMacroName(URLDecoder.decode(fields[1], "UTF-8"))
    val loop = fields[2] == "1"
    val slot = fields[3].toIntOrNull()?.takeIf { it in 0 until GAMEPAD_MACRO_SLOT_COUNT }
    var at = 0L
    val frames = fields[4].split(';').take(GAMEPAD_MACRO_MAX_FRAMES + 1).map { token ->
        val parts = token.split(',')
        require(parts.size == 3 || parts.size == 7)
        val delta = parts[0].toLong()
        require(delta >= 0)
        at += delta
        val sticks = if (parts.size == 7) {
            (3..6).map { (parts[it].toInt() / STICK_STORAGE_SCALE).coerceIn(-1f, 1f) }
        } else {
            listOf(0f, 0f, 0f, 0f)
        }
        GamepadMacroFrame(
            atMillis = at,
            state = GamepadInputState(
                buttons = parts[1].toInt(),
                dpad = parts[2].toInt() and 0x0F,
                leftX = sticks[0],
                leftY = sticks[1],
                rightX = sticks[2],
                rightY = sticks[3],
            ),
        )
    }
    // Recordings always end released; repair one that does not so playback cannot stick.
    val safeFrames = if (frames.last().state.isNeutral) frames
    else frames + GamepadMacroFrame(frames.last().atMillis + GAMEPAD_MACRO_STICK_SPACING_MILLIS, GamepadInputState.NEUTRAL)
    GamepadMacro(
        id = id,
        name = name.ifEmpty { id.take(8) },
        frames = safeFrames,
        loop = loop,
        slot = slot,
    )
}.getOrNull()

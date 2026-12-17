package dev.arnv.bluke.ui

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import dev.arnv.bluke.BlukeApplication
import dev.arnv.bluke.bluetooth.BluetoothKeyboardManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Wake lock time taken at once; refreshed while a macro keeps playing. */
private const val WAKE_LOCK_CHUNK_MILLIS = 10 * 60_000L
private const val WAKE_LOCK_SLACK_MILLIS = 30_000L

/**
 * Plays controller and keyboard macros for the whole app, so a macro keeps running
 * when Bluke goes to the background, the screen turns off or the app is closed while
 * a host stays connected. While playing it holds a partial wake lock, so the CPU does
 * not sleep in the middle of a macro and its timing stays exact.
 *
 * The screens send their live input through here too, so every report carries the
 * user's input and the macro's together.
 */
internal class MacroPlayer(context: Context, val btManager: BluetoothKeyboardManager) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val wakeLock: PowerManager.WakeLock? = context.getSystemService(PowerManager::class.java)
        ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Bluke:macro")
        ?.apply { setReferenceCounted(false) }
    private var wakeLockExpiresAt = 0L

    private val _playing = MutableStateFlow<SavedMacro?>(null)

    /** The macro playing now, or null. */
    val playing: StateFlow<SavedMacro?> = _playing.asStateFlow()
    private var job: Job? = null

    // Controller: the latest live input, merged into every report.
    private var gamepadLive = GamepadInputState.NEUTRAL
    private var gamepadMacro: GamepadInputState? = null

    // Keyboard: which keys the user holds on screen, so the macro never lets go of them.
    private var userHoldsKey: (Int) -> Boolean = { false }
    private val keyboardOutput = KeyboardMacroOutput(
        isHeldByUser = { keyCode -> userHoldsKey(keyCode) },
        sendKey = btManager::sendKey,
    )
    private val _keyboardKeys = MutableStateFlow<List<Int>>(emptyList())

    /** Keys a playing keyboard macro is holding, for drawing them pressed. */
    val keyboardKeys: StateFlow<List<Int>> = _keyboardKeys.asStateFlow()

    init {
        // There is nothing to play into once the host is gone.
        scope.launch { btManager.connectedDevice.collect { device -> if (device == null) stop() } }
    }

    fun isPlaying(id: String): Boolean = _playing.value?.id == id

    /** Sends the controller's live input, with any playing controller macro layered on top. */
    fun sendGamepad(live: GamepadInputState) {
        gamepadLive = live
        sendGamepadOutput()
    }

    private fun sendGamepadOutput() {
        val output = mergeGamepadInput(gamepadLive, gamepadMacro)
        btManager.sendGamepadReport(output.buttons, output.dpad, output.leftX, output.leftY, output.rightX, output.rightY)
    }

    /** Which keys the user is holding on the keyboard screen, or null while it is not shown. */
    fun setKeyboardUserKeys(holds: ((Int) -> Boolean)?) {
        userHoldsKey = holds ?: { false }
    }

    /** True while a playing keyboard macro holds [keyCode]; the screen then keeps it down. */
    fun holdsKeyboardKey(keyCode: Int): Boolean = keyboardOutput.holds(keyCode)

    fun play(macro: GamepadMacro) {
        start(macro, macro.frames, GamepadMacroFrame::atMillis) { frame ->
            gamepadMacro = frame.state
            sendGamepadOutput()
        }
    }

    fun play(macro: KeyboardMacro) {
        start(macro, macro.events, KeyboardMacroEvent::atMillis) { event ->
            keyboardOutput.apply(event)
            _keyboardKeys.value = keyboardOutput.heldKeys
        }
    }

    private fun <T> start(macro: SavedMacro, items: List<T>, timeOf: (T) -> Long, emit: (T) -> Unit) {
        stop()
        if (items.isEmpty()) return
        _playing.value = macro
        keepAwakeFor(0L)
        val run = scope.launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            try {
                playMacroTimeline(
                    items = items,
                    timeOf = timeOf,
                    loop = macro.loop,
                    clock = SystemClock::uptimeMillis,
                    waitUntil = { at ->
                        val wait = at - SystemClock.uptimeMillis()
                        keepAwakeFor(wait)
                        if (wait > 0) delay(wait)
                    },
                    emit = emit,
                )
            } finally {
                // Stop or a newer macro may already own playback; only clean up this run.
                if (job === self) finish()
            }
        }
        job = run
        run.start()
    }

    /** Stops playback and releases whatever the macro was holding. */
    fun stop() {
        val running = job
        job = null
        running?.cancel()
        finish()
    }

    private fun finish() {
        job = null
        _playing.value = null
        if (gamepadMacro != null) {
            gamepadMacro = null
            sendGamepadOutput()
        }
        keyboardOutput.releaseAll()
        _keyboardKeys.value = emptyList()
        if (wakeLock?.isHeld == true) wakeLock.release()
        wakeLockExpiresAt = 0L
    }

    /**
     * Called when Bluke leaves the screen: releases everything the user was touching,
     * but keeps a playing macro's keys and buttons down so it carries on in the background.
     */
    fun releaseUserInputs() {
        userHoldsKey = { false }
        gamepadLive = GamepadInputState.NEUTRAL
        if (_playing.value == null) {
            btManager.releaseAllInputs()
            return
        }
        btManager.discardPendingInputReports()
        btManager.setHeldKeyboardKeys(keyboardOutput.heldKeys)
        btManager.sendMouseReport(0, 0, 0, 0)
        btManager.sendConsumerControl(null)
        sendGamepadOutput()
    }

    private fun keepAwakeFor(millis: Long) {
        val lock = wakeLock ?: return
        val now = SystemClock.uptimeMillis()
        val needed = now + millis.coerceAtLeast(0L) + WAKE_LOCK_SLACK_MILLIS
        if (lock.isHeld && needed <= wakeLockExpiresAt) return
        val timeout = maxOf(needed - now, WAKE_LOCK_CHUNK_MILLIS)
        lock.acquire(timeout)
        wakeLockExpiresAt = now + timeout
    }
}

/** The app's macro player, shared by every screen. */
@Composable
internal fun rememberMacroPlayer(btManager: BluetoothKeyboardManager): MacroPlayer {
    val context = LocalContext.current
    return remember(context, btManager) {
        (context.applicationContext as? BlukeApplication)?.macroPlayer?.takeIf { it.btManager === btManager }
            ?: MacroPlayer(context.applicationContext, btManager)
    }
}

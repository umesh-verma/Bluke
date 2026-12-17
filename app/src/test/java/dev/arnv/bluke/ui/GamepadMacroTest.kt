package dev.arnv.bluke.ui

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GamepadMacroTest {
    private var now = 1_000L
    private val recorder = GamepadMacroRecorder { now }

    private fun press(buttons: Int = 0, dpad: Int = 0, leftX: Float = 0f, leftY: Float = 0f) =
        GamepadInputState(buttons = buttons, dpad = dpad, leftX = leftX, leftY = leftY)

    @Test
    fun recordingStartsAtFirstInputAndEndsReleased() {
        recorder.start()
        now += 2_000 // idle time after tapping Record is not kept
        recorder.capture(GamepadInputState.NEUTRAL)
        recorder.capture(press(buttons = 1))
        now += 120
        recorder.capture(GamepadInputState.NEUTRAL)
        now += 80
        recorder.capture(press(buttons = 2))
        now += 100
        recorder.capture(GamepadInputState.NEUTRAL)
        now += 5_000 // idle time before tapping Stop is not kept either

        val frames = recorder.stop()

        assertEquals(listOf(0L, 120L, 200L, 300L), frames.map { it.atMillis })
        assertEquals(listOf(1, 0, 2, 0), frames.map { it.state.buttons })
        assertFalse(recorder.isRecording)
    }

    @Test
    fun stoppingWhileHoldingAddsARelease() {
        recorder.start()
        recorder.capture(press(dpad = 0x08))
        now += 400

        val frames = recorder.stop()

        assertEquals(2, frames.size)
        assertEquals(400L, frames.last().atMillis)
        assertTrue(frames.last().state.isNeutral)
    }

    @Test
    fun nothingPressedRecordsNothing() {
        recorder.start()
        recorder.capture(GamepadInputState.NEUTRAL)
        now += 1_000
        assertTrue(recorder.stop().isEmpty())
    }

    @Test
    fun rapidStickMovesAreFoldedButButtonsKeepExactTiming() {
        recorder.start()
        recorder.capture(press(leftX = 0.1f))
        now += 4
        recorder.capture(press(leftX = 0.5f))
        now += 4
        recorder.capture(press(leftX = 0.9f)) // still within one stick spacing: folded
        now += 3
        recorder.capture(press(buttons = 1, leftX = 0.9f)) // a button press is always its own frame
        now += GAMEPAD_MACRO_STICK_SPACING_MILLIS
        recorder.capture(press(buttons = 1, leftX = 0.2f))
        now += 50
        recorder.capture(GamepadInputState.NEUTRAL)

        val frames = recorder.stop()

        assertEquals(listOf(0L, 11L, 27L, 77L), frames.map { it.atMillis })
        assertEquals(0.9f, frames[0].state.leftX, 0f)
        assertEquals(1, frames[1].state.buttons)
        assertEquals(0.2f, frames[2].state.leftX, 0f)
    }

    @Test
    fun longPausesNeverEndARecordingOnlyTheSizeCapDoes() {
        recorder.start()
        assertTrue(recorder.capture(press(buttons = 1)))
        now += 10 * 60_000L // ten idle minutes
        assertTrue(recorder.capture(GamepadInputState.NEUTRAL))
        assertFalse(recorder.isFull)

        var presses = 0
        while (recorder.capture(press(buttons = if (presses % 2 == 0) 1 else 0))) {
            presses++
            now += 20
        }
        assertTrue(recorder.isFull)
        assertFalse(recorder.capture(press(buttons = 2)))

        val frames = recorder.stop()
        assertEquals(600_000L, frames[1].atMillis)
        assertTrue(frames.size <= GAMEPAD_MACRO_MAX_FRAMES + 1)
        assertTrue(frames.last().state.isNeutral)
    }

    @Test
    fun cancelDropsTheRecording() {
        recorder.start()
        recorder.capture(press(buttons = 1))
        recorder.cancel()
        assertFalse(recorder.isRecording)
        assertTrue(recorder.stop().isEmpty())
    }

    @Test
    fun liveInputIsMergedWithThePlayingMacro() {
        val live = GamepadInputState(buttons = 0b0001, dpad = 0x01, leftX = 0.5f, leftY = -0.5f, rightX = 0.3f)
        val macro = GamepadInputState(buttons = 0b0100, rightX = -1f, rightY = 0.4f)

        val merged = mergeGamepadInput(live, macro)

        assertEquals(0b0101, merged.buttons)
        assertEquals(0x01, merged.dpad) // macro is not using the D-pad
        assertEquals(0.5f, merged.leftX, 0f) // nor the left stick
        assertEquals(-0.5f, merged.leftY, 0f)
        assertEquals(-1f, merged.rightX, 0f) // but it does own the right stick
        assertEquals(0.4f, merged.rightY, 0f)
        assertEquals(0x08, mergeGamepadInput(live, macro.copy(dpad = 0x08)).dpad)
        assertEquals(live, mergeGamepadInput(live, null))
    }

    @Test
    fun playbackFollowsTheRecordedSchedule() {
        val frames = listOf(
            GamepadMacroFrame(0, press(buttons = 1)),
            GamepadMacroFrame(120, GamepadInputState.NEUTRAL),
            GamepadMacroFrame(300, press(buttons = 2)),
            GamepadMacroFrame(400, GamepadInputState.NEUTRAL),
        )
        val emitted = mutableListOf<Pair<Long, Int>>()
        runBlocking {
            playGamepadMacro(
                frames = frames,
                loop = false,
                clock = { now },
                waitUntil = { at -> now = maxOf(now, at) },
                emit = { emitted += (now - 1_000L) to it.buttons },
            )
        }
        assertEquals(listOf(0L to 1, 120L to 0, 300L to 2, 400L to 0), emitted)
    }

    @Test
    fun loopingWaitsAGapBetweenPassesAndCatchesUpAfterAStall() {
        val frames = listOf(
            GamepadMacroFrame(0, press(buttons = 1)),
            GamepadMacroFrame(100, GamepadInputState.NEUTRAL),
        )
        val pressTimes = mutableListOf<Long>()
        runBlocking {
            try {
                playGamepadMacro(
                    frames = frames,
                    loop = true,
                    clock = { now },
                    waitUntil = { at -> now = maxOf(now, at) },
                    emit = { state ->
                        if (state.buttons == 1) {
                            pressTimes += now - 1_000L
                            if (pressTimes.size == 2) now += 10_000 // the app stalls for 10 s
                            if (pressTimes.size == 3) throw StopPlayback()
                        }
                    },
                )
            } catch (_: StopPlayback) {
            }
        }
        val pass = 100L + MACRO_LOOP_GAP_MILLIS
        assertEquals(0L, pressTimes[0])
        assertEquals(pass, pressTimes[1])
        // The stall hit right after the second press. The next pass starts as soon as the app
        // is back instead of firing a catch-up burst on the old schedule.
        assertEquals(pass + 10_000L, pressTimes[2])
    }

    private class StopPlayback : RuntimeException()

    @Test
    fun macrosSurviveAStorageRoundTrip() {
        val macros = listOf(
            GamepadMacro(
                id = "a1b2-c3",
                name = "Hadouken\t↓↘→ + P 100%",
                frames = listOf(
                    GamepadMacroFrame(0, GamepadInputState(dpad = 0x02)),
                    GamepadMacroFrame(33, GamepadInputState(dpad = 0x0A, leftX = 0.707f, leftY = -0.25f, rightX = -1f, rightY = 1f)),
                    GamepadMacroFrame(66, GamepadInputState(buttons = 1 shl 18 or 1, dpad = 0x08)),
                    GamepadMacroFrame(150, GamepadInputState.NEUTRAL),
                ),
                loop = true,
                slot = 2,
            ),
            GamepadMacro(
                id = "zz",
                name = "Jump",
                frames = listOf(
                    GamepadMacroFrame(0, GamepadInputState(buttons = 1)),
                    GamepadMacroFrame(90, GamepadInputState.NEUTRAL),
                ),
            ),
        )

        val decoded = decodeGamepadMacros(encodeGamepadMacros(macros))

        assertEquals(macros.map { it.copy(name = cleanMacroName(it.name)) }, decoded)
        assertEquals("Hadouken ↓↘→ + P 100%", decoded[0].name)
    }

    @Test
    fun damagedStorageIsSkippedAndRepaired() {
        assertTrue(decodeGamepadMacros(null).isEmpty())
        assertTrue(decodeGamepadMacros("something else\nx\tName\t0\t-\t0,1,0").isEmpty())

        val stored = listOf(
            "bluke-macros 1",
            "ok\tGood\t0\t1\t0,1,0;50,0,0",
            "bad\tBroken\t0\t-\t0,1,zero",
            "held\tNever%20released\t0\t1\t0,4,0", // slot 1 again, and no release
            "ok\tDuplicate%20id\t0\t-\t0,1,0;10,0,0",
            "",
        ).joinToString("\n")

        val decoded = decodeGamepadMacros(stored)

        assertEquals(listOf("Good", "Never released"), decoded.map { it.name })
        assertEquals(1, decoded[0].slot)
        assertNull(decoded[1].slot)
        assertTrue(decoded[1].frames.last().state.isNeutral)
    }

    @Test
    fun slotsNamesAndPressCounts() {
        fun macro(id: String, slot: Int?) = GamepadMacro(id, id, emptyList(), slot = slot)
        val macros = listOf(macro("a", 0), macro("b", 1), macro("c", null))

        assertEquals(2, firstFreeMacroSlot(macros))
        assertNull(firstFreeMacroSlot((0 until MACRO_SLOT_COUNT).map { macro("m$it", it) }))

        val moved = assignMacroSlot(macros, "c", 0) { m, s -> m.copy(slot = s) }
        assertEquals(listOf(null, 1, 0), moved.map { it.slot })
        assertEquals(listOf(null, 1, null), assignMacroSlot(moved, "c", null) { m, s -> m.copy(slot = s) }.map { it.slot })

        assertEquals("Macro 3", nextMacroName(listOf("Macro 1", " macro 2 ", "Combo")) { "Macro $it" })
        assertEquals("A b", cleanMacroName("  A \n  b "))

        val frames = listOf(
            GamepadMacroFrame(0, GamepadInputState(buttons = 0b011, dpad = 0x01)),
            GamepadMacroFrame(10, GamepadInputState(buttons = 0b001, dpad = 0x09)),
            GamepadMacroFrame(20, GamepadInputState(buttons = 0b101)),
            GamepadMacroFrame(30, GamepadInputState.NEUTRAL),
        )
        assertEquals(5, gamepadMacroPressCount(frames))

        assertEquals("0:07", formatMacroClock(7_900))
        assertEquals("1:05", formatMacroClock(65_000))
    }
}

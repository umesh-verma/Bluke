package dev.arnv.bluke.ui

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardMacroTest {
    private var now = 5_000L
    private val recorder = KeyboardMacroRecorder { now }

    private val ctrl = 0xE0
    private val shift = 0xE1
    private val keyA = 0x04
    private val keyC = 0x06
    private val keyV = 0x19
    private val fn = 0x100

    private fun down(at: Long, key: Int) = KeyboardMacroEvent(at, key, true)
    private fun up(at: Long, key: Int) = KeyboardMacroEvent(at, key, false)

    @Test
    fun recordingStartsAtFirstPressAndKeepsTiming() {
        recorder.start()
        now += 3_000 // idle time after tapping Record is not kept
        recorder.capture(keyA, false) // a stray release before anything is down
        recorder.capture(ctrl, true)
        now += 40
        recorder.capture(keyC, true)
        now += 60
        recorder.capture(keyC, false)
        now += 10
        recorder.capture(ctrl, false)
        now += 4_000

        val events = recorder.stop()

        assertEquals(listOf(down(0, ctrl), down(40, keyC), up(100, keyC), up(110, ctrl)), events)
        assertFalse(recorder.isRecording)
    }

    @Test
    fun repeatsAndTheLocalFnKeyAreIgnored() {
        recorder.start()
        recorder.capture(fn, true)
        recorder.capture(keyA, true)
        recorder.capture(keyA, true) // already down
        now += 20
        recorder.capture(keyA, false)
        recorder.capture(keyA, false) // already up
        recorder.capture(fn, false)

        assertEquals(listOf(down(0, keyA), up(20, keyA)), recorder.stop())
    }

    @Test
    fun stoppingWithKeysDownReleasesThemNewestFirst() {
        recorder.start()
        recorder.capture(ctrl, true)
        now += 30
        recorder.capture(shift, true)
        now += 30
        recorder.capture(keyV, true)
        now += 500

        val events = recorder.stop()

        assertEquals(
            listOf(down(0, ctrl), down(30, shift), down(60, keyV), up(560, keyV), up(560, shift), up(560, ctrl)),
            events
        )
    }

    @Test
    fun nothingPressedRecordsNothing() {
        recorder.start()
        recorder.capture(keyA, false)
        now += 1_000
        assertTrue(recorder.stop().isEmpty())
    }

    @Test
    fun longPausesNeverEndARecordingOnlyTheSizeCapDoes() {
        recorder.start()
        assertTrue(recorder.capture(keyA, true))
        now += 10 * 60_000L // ten idle minutes
        assertTrue(recorder.capture(keyA, false))
        assertFalse(recorder.isFull)

        var down = true
        while (recorder.capture(keyC, down)) {
            down = !down
            now += 10
        }
        assertTrue(recorder.isFull)
        assertFalse(recorder.capture(keyV, true))

        val events = recorder.stop()
        assertEquals(up(600_000L, keyA), events[1])
        assertTrue(events.size <= KEYBOARD_MACRO_MAX_EVENTS + 1)
        assertFalse(events.last().pressed)
    }

    @Test
    fun macroAndUserNeverReleaseEachOthersKeys() {
        val userHeld = mutableSetOf(shift)
        val sent = mutableListOf<Pair<Int, Boolean>>()
        val output = KeyboardMacroOutput(isHeldByUser = { it in userHeld }, sendKey = { key, down -> sent += key to down })

        output.apply(down(0, shift)) // the user already holds Shift: nothing to send
        output.apply(down(0, keyA))
        output.apply(up(10, shift)) // the user still holds Shift: keep it down
        assertTrue(output.holds(keyA))
        output.apply(down(20, ctrl))
        output.releaseAll()

        assertEquals(listOf(keyA to true, ctrl to true, ctrl to false, keyA to false), sent)
        assertTrue(output.heldKeys.isEmpty())
    }

    @Test
    fun playbackFollowsTheRecordedSchedule() {
        val events = listOf(down(0, keyA), up(80, keyA), down(200, keyC), up(260, keyC))
        val emitted = mutableListOf<Pair<Long, KeyboardMacroEvent>>()
        runBlocking {
            playMacroTimeline(
                items = events,
                timeOf = KeyboardMacroEvent::atMillis,
                loop = false,
                clock = { now },
                waitUntil = { at -> now = maxOf(now, at) },
                emit = { emitted += (now - 5_000L) to it },
            )
        }
        assertEquals(listOf(0L, 80L, 200L, 260L), emitted.map { it.first })
        assertEquals(events, emitted.map { it.second })
    }

    @Test
    fun macrosSurviveAStorageRoundTrip() {
        val macros = listOf(
            KeyboardMacro(
                id = "k-1",
                name = "Copy & paste 50%",
                events = listOf(down(0, ctrl), down(35, keyC), up(90, keyC), down(400, keyV), up(450, keyV), up(470, ctrl)),
                loop = true,
                slot = 3,
            ),
            KeyboardMacro(id = "k-2", name = "A", events = listOf(down(0, keyA), up(15, keyA))),
        )

        assertEquals(macros, decodeKeyboardMacros(encodeKeyboardMacros(macros)))
    }

    @Test
    fun damagedStorageIsSkippedAndRepaired() {
        assertTrue(decodeKeyboardMacros("bluke-macros 1\nx\tA\t0\t-\t0,1,0").isEmpty())

        val stored = listOf(
            "bluke-keyboard-macros 1",
            "ok\tGood\t0\t0\t0,4,d;20,4,u",
            "bad\tBroken\t0\t-\t0,4,x",
            "held\tStuck\t0\t0\t0,225,d;5,4,d", // slot 0 again, and never released
            "fn\tOnly%20Fn\t0\t-\t0,256,d;5,256,u", // nothing a host would receive
        ).joinToString("\n")

        val decoded = decodeKeyboardMacros(stored)

        assertEquals(listOf("Good", "Stuck"), decoded.map { it.name })
        assertNull(decoded[1].slot)
        assertEquals(listOf(up(21, keyA), up(21, shift)), decoded[1].events.takeLast(2))
    }

    @Test
    fun fnShortcutsMapToTheFirstFourSlots() {
        assertEquals(0, keyboardMacroSlotForFnKey(0x1E))
        assertEquals(3, keyboardMacroSlotForFnKey(0x21))
        assertNull(keyboardMacroSlotForFnKey(0x22)) // 5
        assertNull(keyboardMacroSlotForFnKey(keyA))
        assertEquals(0x20, keyboardMacroFnKeyForSlot(2))

        val macro = KeyboardMacro("x", "x", listOf(down(0, keyA), down(10, keyC), up(30, keyC), up(40, keyA)))
        assertEquals(2, macro.pressCount)
        assertEquals(40L, macro.durationMillis)
    }
}

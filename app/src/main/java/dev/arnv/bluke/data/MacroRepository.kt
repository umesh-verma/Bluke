package dev.arnv.bluke.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.arnv.bluke.ui.GamepadMacro
import dev.arnv.bluke.ui.KeyboardMacro
import dev.arnv.bluke.ui.decodeGamepadMacros
import dev.arnv.bluke.ui.decodeKeyboardMacros
import dev.arnv.bluke.ui.encodeGamepadMacros
import dev.arnv.bluke.ui.encodeKeyboardMacros
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.gamepadMacroDataStore by preferencesDataStore(name = "gamepad_macros")

/** Saved controller and keyboard macros, shared by their screens and settings. */
internal class MacroRepository(context: Context) {
    private val dataStore = context.applicationContext.gamepadMacroDataStore

    private val preferences: Flow<Preferences> = dataStore.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }

    val macros: Flow<List<GamepadMacro>> = preferences
        .map { decodeGamepadMacros(it[MACROS]) }
        .distinctUntilChanged()

    val keyboardMacros: Flow<List<KeyboardMacro>> = preferences
        .map { decodeKeyboardMacros(it[KEYBOARD_MACROS]) }
        .distinctUntilChanged()

    /** Applies [transform] to the stored controller macros in one atomic edit. */
    suspend fun update(transform: (List<GamepadMacro>) -> List<GamepadMacro>) {
        dataStore.edit { stored ->
            val current = decodeGamepadMacros(stored[MACROS])
            val updated = transform(current)
            if (updated != current) stored[MACROS] = encodeGamepadMacros(updated)
        }
    }

    /** Applies [transform] to the stored keyboard macros in one atomic edit. */
    suspend fun updateKeyboard(transform: (List<KeyboardMacro>) -> List<KeyboardMacro>) {
        dataStore.edit { stored ->
            val current = decodeKeyboardMacros(stored[KEYBOARD_MACROS])
            val updated = transform(current)
            if (updated != current) stored[KEYBOARD_MACROS] = encodeKeyboardMacros(updated)
        }
    }

    private companion object {
        val MACROS = stringPreferencesKey("macros")
        val KEYBOARD_MACROS = stringPreferencesKey("keyboard_macros")
    }
}

package dev.arnv.bluke.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.arnv.bluke.ui.GamepadMacro
import dev.arnv.bluke.ui.decodeGamepadMacros
import dev.arnv.bluke.ui.encodeGamepadMacros
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.gamepadMacroDataStore by preferencesDataStore(name = "gamepad_macros")

/** Saved controller macros. Shared by the controller screen and Controller settings. */
internal class MacroRepository(context: Context) {
    private val dataStore = context.applicationContext.gamepadMacroDataStore

    val macros: Flow<List<GamepadMacro>> = dataStore.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { preferences -> decodeGamepadMacros(preferences[MACROS]) }
        .distinctUntilChanged()

    /** Applies [transform] to the stored list in one atomic edit. */
    suspend fun update(transform: (List<GamepadMacro>) -> List<GamepadMacro>) {
        dataStore.edit { preferences ->
            val current = decodeGamepadMacros(preferences[MACROS])
            val updated = transform(current)
            if (updated != current) preferences[MACROS] = encodeGamepadMacros(updated)
        }
    }

    private companion object {
        val MACROS = stringPreferencesKey("macros")
    }
}

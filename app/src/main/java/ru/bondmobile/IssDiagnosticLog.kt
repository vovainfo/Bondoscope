package ru.bondmobile

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class IssDiagnosticLog(private val preferences: SharedPreferences) {
    private val recent = MutableStateFlow(
        preferences.getString(ENTRIES, null)?.lineSequence()?.filter(String::isNotBlank)
            ?.take(LIMIT)?.toList().orEmpty()
    )
    val entries = recent.asStateFlow()

    @Synchronized
    fun record(message: String) {
        val entry = "${instantLabel(System.currentTimeMillis())} · $message"
        val updated = listOf(entry) + recent.value.take(LIMIT - 1)
        preferences.edit().putString(ENTRIES, updated.joinToString("\n")).apply()
        recent.value = updated
    }

    private companion object {
        const val ENTRIES = "entries"
        const val LIMIT = 100
    }
}

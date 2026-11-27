package com.reelit.app.data

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object DebugLogger {
    private const val MAX_ENTRIES = 120
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val lock = Any()
    private val buffer = ArrayDeque<String>(MAX_ENTRIES)

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    fun log(tag: String, message: String) {
        val line = synchronized(lock) {
            val stamp = timeFormat.format(Date())
            val formatted = "[$stamp] [$tag] $message"
            if (buffer.size >= MAX_ENTRIES) {
                buffer.removeFirst()
            }
            buffer.addLast(formatted)
            _logs.value = buffer.toList()
            formatted
        }
        runCatching { Log.d("Reelit/$tag", line) }
    }

    fun error(tag: String, message: String, throwable: Throwable? = null) {
        val suffix = throwable?.message?.let { ": $it" } ?: ""
        log(tag, "ERR $message$suffix")
        if (throwable != null) {
            runCatching { Log.e("Reelit/$tag", message, throwable) }
        }
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _logs.value = emptyList()
        }
    }
}

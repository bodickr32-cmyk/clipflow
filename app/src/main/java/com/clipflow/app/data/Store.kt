package com.clipflow.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Whole app state in one JSON file in app-private storage (tokens never leave the device).
 * Small and simple on purpose: a handful of accounts and a queue of clips.
 */
class Store(context: Context) {
    private val file = File(context.filesDir, "state.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _state = MutableStateFlow(load())
    val state: StateFlow<AppState> = _state.asStateFlow()
    val current: AppState get() = _state.value

    private fun load(): AppState = runCatching {
        if (file.exists()) json.decodeFromString(AppState.serializer(), file.readText()) else AppState()
    }.getOrDefault(AppState())

    @Synchronized
    fun update(change: (AppState) -> AppState) {
        val next = change(_state.value)
        _state.value = next
        val tmp = File(file.parentFile, "state.json.tmp")
        tmp.writeText(json.encodeToString(AppState.serializer(), next))
        tmp.renameTo(file)
    }

    fun upsertAccount(a: Account) = update { s ->
        s.copy(accounts = s.accounts.filterNot { it.openId == a.openId } + a)
    }

    fun removeAccount(openId: String) = update { s ->
        s.copy(accounts = s.accounts.filterNot { it.openId == openId })
    }

    fun addClips(clips: List<Clip>) = update { s -> s.copy(clips = s.clips + clips) }

    fun updateClip(id: String, change: (Clip) -> Clip) = update { s ->
        s.copy(clips = s.clips.map { if (it.id == id) change(it).copy(updatedAt = System.currentTimeMillis()) else it })
    }

    fun removeClip(id: String) = update { s -> s.copy(clips = s.clips.filterNot { it.id == id }) }

    fun account(openId: String): Account? = current.accounts.firstOrNull { it.openId == openId }
    fun clip(id: String): Clip? = current.clips.firstOrNull { it.id == id }
}

package com.lakshyakumar.flmw.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

private val Context.flmwDataStore: DataStore<Preferences> by preferencesDataStore(name = "flmw_prefs")

class FocusRepository(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateMutex = Mutex()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val stateKey = stringPreferencesKey("focus_state_json")
    private val syncPrefs = context.getSharedPreferences(SYNC_PREFS_NAME, Context.MODE_PRIVATE)

    private val _focusState = MutableStateFlow(loadSyncSnapshot())
    val focusState: StateFlow<FocusState> = _focusState.asStateFlow()

    init {
        // Reconcile DataStore into the synchronous cache on startup (handles upgrades
        // from earlier versions that only persisted to DataStore).
        scope.launch {
            stateMutex.withLock {
                val prefs = runCatching { context.flmwDataStore.data.first() }.getOrNull()
                val raw = prefs?.get(stateKey)
                if (!raw.isNullOrBlank()) {
                    val parsed = runCatching { json.decodeFromString<FocusState>(raw) }.getOrNull()
                    if (parsed != null && syncPrefs.getString(SYNC_STATE_KEY, null) == null) {
                        _focusState.value = parsed
                        writeSyncSnapshot(parsed)
                    }
                }
            }
        }
    }

    private fun loadSyncSnapshot(): FocusState {
        val raw = syncPrefs.getString(SYNC_STATE_KEY, null)
        if (raw.isNullOrBlank()) return FocusState()
        return runCatching { json.decodeFromString<FocusState>(raw) }.getOrDefault(FocusState())
    }

    private fun writeSyncSnapshot(state: FocusState) {
        val encoded = json.encodeToString(FocusState.serializer(), state)
        syncPrefs.edit().putString(SYNC_STATE_KEY, encoded).apply()
    }

    private suspend fun updateState(transform: (FocusState) -> FocusState) {
        stateMutex.withLock {
            val updated = transform(_focusState.value)
            // Update in-memory StateFlow and synchronous mirror immediately so
            // AccessibilityService and VpnService never read a stale blocklist.
            _focusState.value = updated
            val encoded = json.encodeToString(FocusState.serializer(), updated)
            syncPrefs.edit().putString(SYNC_STATE_KEY, encoded).apply()
            context.flmwDataStore.edit { prefs ->
                prefs[stateKey] = encoded
            }
        }
    }

    suspend fun startFocus(durationMinutes: Int?) {
        val now = System.currentTimeMillis()
        updateState { state ->
            if (durationMinutes == null || durationMinutes <= 0) {
                state.copy(
                    active = true,
                    indefinite = true,
                    startedAtMillis = now,
                    endsAtMillis = null,
                    totalDurationMillis = 0L
                )
            } else {
                val totalMs = durationMinutes * 60_000L
                state.copy(
                    active = true,
                    indefinite = false,
                    startedAtMillis = now,
                    endsAtMillis = now + totalMs,
                    totalDurationMillis = totalMs
                )
            }
        }
    }

    suspend fun extendFocus(extraMinutes: Int) {
        val addMs = extraMinutes * 60_000L
        updateState { state ->
            if (!state.active || state.indefinite || state.endsAtMillis == null) return@updateState state
            state.copy(
                endsAtMillis = state.endsAtMillis + addMs,
                totalDurationMillis = state.totalDurationMillis + addMs
            )
        }
    }

    suspend fun stopFocus() {
        val now = System.currentTimeMillis()
        updateState { state ->
            val elapsedMin = if (state.active && state.startedAtMillis != null) {
                ((now - state.startedAtMillis) / 60_000L).toInt().coerceAtLeast(1)
            } else {
                0
            }
            state.copy(
                active = false,
                indefinite = false,
                startedAtMillis = null,
                endsAtMillis = null,
                totalDurationMillis = 0L,
                focusedMinutesToday = state.focusedMinutesToday + elapsedMin
            )
        }
    }

    suspend fun setStrictFriction(enabled: Boolean) {
        updateState { it.copy(strictFriction = enabled) }
    }

    suspend fun toggleTheme(systemDark: Boolean) {
        updateState { state ->
            val next = when (state.themeMode) {
                ThemeMode.SYSTEM -> if (systemDark) ThemeMode.LIGHT else ThemeMode.DARK
                ThemeMode.DARK -> ThemeMode.LIGHT
                ThemeMode.LIGHT -> ThemeMode.DARK
            }
            state.copy(themeMode = next)
        }
    }

    suspend fun addSite(rawDomain: String) {
        val clean = normalizeDomain(rawDomain)
        if (clean.isBlank() || !clean.contains('.')) return
        updateState { state ->
            if (state.blockedSites.contains(clean)) state
            else state.copy(blockedSites = listOf(clean) + state.blockedSites)
        }
    }

    suspend fun removeSite(domain: String) {
        updateState { state ->
            state.copy(blockedSites = state.blockedSites.filterNot { it == domain })
        }
    }

    suspend fun togglePackage(packageName: String) {
        updateState { state ->
            val exists = state.blockedPackages.contains(packageName)
            val next = if (exists) {
                state.blockedPackages - packageName
            } else {
                listOf(packageName) + state.blockedPackages
            }
            state.copy(blockedPackages = next)
        }
    }

    suspend fun addSchedule(label: String, hour: Int, minute: Int, durationMinutes: Int, days: List<Int>) {
        if (durationMinutes <= 0 || days.isEmpty()) return
        val newItem = FocusSchedule(
            id = "sch-${System.currentTimeMillis()}",
            label = label.ifBlank { "Focus window" },
            hour = hour.coerceIn(0, 23),
            minute = minute.coerceIn(0, 59),
            durationMinutes = durationMinutes,
            daysOfWeek = days.sorted(),
            enabled = true
        )
        updateState { state ->
            state.copy(schedules = listOf(newItem) + state.schedules)
        }
    }

    suspend fun toggleSchedule(id: String) {
        updateState { state ->
            state.copy(
                schedules = state.schedules.map {
                    if (it.id == id) it.copy(enabled = !it.enabled) else it
                }
            )
        }
    }

    suspend fun removeSchedule(id: String) {
        updateState { state ->
            state.copy(schedules = state.schedules.filterNot { it.id == id })
        }
    }

    companion object {
        private const val SYNC_PREFS_NAME = "flmw_sync_cache"
        private const val SYNC_STATE_KEY = "focus_state_json"

        fun normalizeDomain(raw: String): String {
            return raw.trim()
                .lowercase()
                .removePrefix("https://")
                .removePrefix("http://")
                .removePrefix("www.")
                .substringBefore('/')
                .substringBefore('?')
                .substringBefore('#')
                .substringBefore(':')
                .filter { it.isLetterOrDigit() || it == '.' || it == '-' }
                .trim('.')
        }
    }
}

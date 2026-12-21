package com.sheepguard.app.ui

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.sheepguard.app.MainActivity
import com.sheepguard.app.ai.OnDeviceDetection
import com.sheepguard.app.ai.OnDeviceDetector
import com.sheepguard.app.ai.OnDeviceGateProcessor
import com.sheepguard.app.ai.V380Client
import com.sheepguard.app.ai.V380Config
import com.sheepguard.app.ai.V380DiscoveredCamera
import com.sheepguard.app.data.CameraInfo
import com.sheepguard.app.data.AppThemeMode
import com.sheepguard.app.data.CameraPreset
import com.sheepguard.app.data.CameraTestResult
import com.sheepguard.app.data.ConnectionMode
import com.sheepguard.app.data.FlockHistoryEntry
import com.sheepguard.app.data.GateJobStatus
import com.sheepguard.app.data.GuardEvent
import com.sheepguard.app.data.NormPoint
import com.sheepguard.app.data.PendingGateVideo
import com.sheepguard.app.data.PhotoPreviewResult
import com.sheepguard.app.data.ServerStatus
import com.sheepguard.app.network.ServerClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.WebSocket
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences("sheep_guard_prefs", Context.MODE_PRIVATE)
    private val client = ServerClient()
    private val onDeviceDetector = OnDeviceDetector(application)

    private val _useOnDeviceGate = MutableStateFlow(prefs.getBoolean("use_on_device_gate", true))
    val useOnDeviceGate: StateFlow<Boolean> = _useOnDeviceGate.asStateFlow()

    private val _voiceReadoutEnabled = MutableStateFlow(prefs.getBoolean("voice_readout", true))
    val voiceReadoutEnabled: StateFlow<Boolean> = _voiceReadoutEnabled.asStateFlow()

    private var ttsReady = false
    private var ttsEngine: TextToSpeech? = null

    private val defaultLocalUrl = if (
        Build.FINGERPRINT.contains("generic", ignoreCase = true) ||
        Build.MODEL.contains("Emulator", ignoreCase = true) ||
        Build.MODEL.contains("Android SDK", ignoreCase = true) ||
        Build.HARDWARE.contains("ranchu", ignoreCase = true) ||
        Build.HARDWARE.contains("goldfish", ignoreCase = true)
    ) {
        "http://10.0.2.2:8000"
    } else {
        ""
    }

    private val _localUrl = MutableStateFlow(
        prefs.getString("local_url", defaultLocalUrl) ?: defaultLocalUrl
    )
    val localUrl: StateFlow<String> = _localUrl.asStateFlow()

    private val _remoteUrl = MutableStateFlow(
        prefs.getString("remote_url", DEFAULT_RENDER_URL).takeUnless { it.isNullOrBlank() } ?: DEFAULT_RENDER_URL
    )
    val remoteUrl: StateFlow<String> = _remoteUrl.asStateFlow()

    private val _authToken = MutableStateFlow(prefs.getString("api_auth_token", "") ?: "")
    val authToken: StateFlow<String> = _authToken.asStateFlow()

    private val _ntfyUrl = MutableStateFlow(prefs.getString("ntfy_url", "") ?: "")
    val ntfyUrl: StateFlow<String> = _ntfyUrl.asStateFlow()

    private val _connectionTestStatus = MutableStateFlow<String?>(null)
    val connectionTestStatus: StateFlow<String?> = _connectionTestStatus.asStateFlow()

    private val _countingOnDemand = MutableStateFlow(false)
    val countingOnDemand: StateFlow<Boolean> = _countingOnDemand.asStateFlow()

    private val _selectedCamId = MutableStateFlow("cam_1")
    val selectedCamId: StateFlow<String> = _selectedCamId.asStateFlow()

    private val _mode = MutableStateFlow(
        if (prefs.getString("mode", "REMOTE") == "LOCAL") ConnectionMode.LOCAL else ConnectionMode.REMOTE
    )
    val mode: StateFlow<ConnectionMode> = _mode.asStateFlow()

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val _status = MutableStateFlow(ServerStatus())
    val status: StateFlow<ServerStatus> = _status.asStateFlow()

    private val _events = MutableStateFlow<List<GuardEvent>>(emptyList())
    val events: StateFlow<List<GuardEvent>> = _events.asStateFlow()

    private val _unreadAlertsCount = MutableStateFlow(0)
    val unreadAlertsCount: StateFlow<Int> = _unreadAlertsCount.asStateFlow()

    private val _cameraPresets = MutableStateFlow<List<CameraPreset>>(emptyList())
    val cameraPresets: StateFlow<List<CameraPreset>> = _cameraPresets.asStateFlow()

    private val _cameraTestResult = MutableStateFlow<CameraTestResult?>(null)
    val cameraTestResult: StateFlow<CameraTestResult?> = _cameraTestResult.asStateFlow()

    private val _testingCamera = MutableStateFlow(false)
    val testingCamera: StateFlow<Boolean> = _testingCamera.asStateFlow()

    private val _v380Config = MutableStateFlow(loadV380Config())
    val v380Config: StateFlow<V380Config> = _v380Config.asStateFlow()

    private val _v380Discovering = MutableStateFlow(false)
    val v380Discovering: StateFlow<Boolean> = _v380Discovering.asStateFlow()

    private val _v380Discovered = MutableStateFlow<List<V380DiscoveredCamera>>(emptyList())
    val v380Discovered: StateFlow<List<V380DiscoveredCamera>> = _v380Discovered.asStateFlow()

    private var lastLocalThiefBeepMs = 0L

    private val _liveFrame = MutableStateFlow<Bitmap?>(null)
    val liveFrame: StateFlow<Bitmap?> = _liveFrame.asStateFlow()

    private val _streamError = MutableStateFlow<String?>(null)
    val streamError: StateFlow<String?> = _streamError.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val _autoRefreshEnabled = MutableStateFlow(prefs.getBoolean("auto_refresh", true))
    val autoRefreshEnabled: StateFlow<Boolean> = _autoRefreshEnabled.asStateFlow()

    private val _lastSyncTimeText = MutableStateFlow("")
    val lastSyncTimeText: StateFlow<String> = _lastSyncTimeText.asStateFlow()

    private val _gateRecordingActive = MutableStateFlow(false)
    val gateRecordingActive: StateFlow<Boolean> = _gateRecordingActive.asStateFlow()

    private val _gateRecordingSeconds = MutableStateFlow(0)
    val gateRecordingSeconds: StateFlow<Int> = _gateRecordingSeconds.asStateFlow()

    private val _activeGateJob = MutableStateFlow<GateJobStatus?>(null)
    val activeGateJob: StateFlow<GateJobStatus?> = _activeGateJob.asStateFlow()

    private val _pendingGateVideo = MutableStateFlow<PendingGateVideo?>(null)
    val pendingGateVideo: StateFlow<PendingGateVideo?> = _pendingGateVideo.asStateFlow()

    private val _photoPreview = MutableStateFlow<PhotoPreviewResult?>(null)
    val photoPreview: StateFlow<PhotoPreviewResult?> = _photoPreview.asStateFlow()

    private val _themeMode = MutableStateFlow(
        runCatching { AppThemeMode.valueOf(prefs.getString("theme_mode", "AUTO") ?: "AUTO") }
            .getOrDefault(AppThemeMode.AUTO)
    )
    val themeMode: StateFlow<AppThemeMode> = _themeMode.asStateFlow()

    private val _flockTarget = MutableStateFlow(prefs.getInt("flock_target", 0))
    val flockTarget: StateFlow<Int> = _flockTarget.asStateFlow()

    private val _sessionTag = MutableStateFlow(prefs.getString("session_tag", "مساء") ?: "مساء")
    val sessionTag: StateFlow<String> = _sessionTag.asStateFlow()

    private val _flockHistory = MutableStateFlow(loadHistoryFromPrefs())
    val flockHistory: StateFlow<List<FlockHistoryEntry>> = _flockHistory.asStateFlow()

    // Persisted Hero count so server polling (0 when idle) never wipes out phone/last count!
    private val _displayFlockCount = MutableStateFlow(
        prefs.getInt("last_display_count", _flockHistory.value.firstOrNull()?.count ?: 0)
    )
    val displayFlockCount: StateFlow<Int> = _displayFlockCount.asStateFlow()

    private val _displayCountSource = MutableStateFlow(
        prefs.getString("last_display_source", null)
            ?: if (_useOnDeviceGate.value) "ذكاء بالهاتف" else "سحابي"
    )
    val displayCountSource: StateFlow<String> = _displayCountSource.asStateFlow()

    private val _displayCountTimeMs = MutableStateFlow(
        prefs.getLong("last_display_time_ms", _flockHistory.value.firstOrNull()?.timestampMs ?: 0L)
    )
    val displayCountTimeMs: StateFlow<Long> = _displayCountTimeMs.asStateFlow()

    private val _savingReplay = MutableStateFlow(false)
    val savingReplay: StateFlow<Boolean> = _savingReplay.asStateFlow()

    private val _replayJob = MutableStateFlow<GateJobStatus?>(null)
    val replayJob: StateFlow<GateJobStatus?> = _replayJob.asStateFlow()

    private val _replayFrame = MutableStateFlow<Bitmap?>(null)
    val replayFrame: StateFlow<Bitmap?> = _replayFrame.asStateFlow()

    private val _replayPaused = MutableStateFlow(false)
    val replayPaused: StateFlow<Boolean> = _replayPaused.asStateFlow()

    private val _replaySlow = MutableStateFlow(false)
    val replaySlow: StateFlow<Boolean> = _replaySlow.asStateFlow()

    private val wsGeneration = AtomicInteger(0)
    private var webSocket: WebSocket? = null
    private var streamJob: Job? = null
    private var reconnectJob: Job? = null
    private var autoRefreshJob: Job? = null
    private var recTimerJob: Job? = null
    private var gateJobPoll: Job? = null
    private var onDeviceGateJob: Job? = null
    private var replayStreamJob: Job? = null
    private var v380GuardJob: Job? = null
    @Volatile private var lastServerEvents: List<GuardEvent> = emptyList()
    private val localGuardEvents = loadLocalEventsFromPrefs().toMutableList()

    init {
        client.setAuthToken(_authToken.value)
        cleanupOldTempFiles()
        createNotificationChannel()
        initTts(application)
        applyServerStatusPreservingHero(_status.value)
        updateEventsList(emptyList())
        syncV380GuardLoop()
        reconnect()
        startAutoRefreshLoop()
    }

    private fun initTts(ctx: Context) {
        runCatching {
            ttsEngine = TextToSpeech(ctx) { st ->
                if (st == TextToSpeech.SUCCESS) {
                    runCatching { ttsEngine?.language = Locale("ar") }
                    ttsReady = true
                }
            }
        }
    }

    fun speakArabicNotice(text: String) {
        if (!_voiceReadoutEnabled.value || !ttsReady) return
        runCatching {
            ttsEngine?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "sg_${System.currentTimeMillis()}")
        }
    }

    fun setVoiceReadoutEnabled(enabled: Boolean) {
        _voiceReadoutEnabled.value = enabled
        prefs.edit().putBoolean("voice_readout", enabled).apply()
    }

    private fun cleanupOldTempFiles() {
        viewModelScope.launch(Dispatchers.IO) {
            val cache = getApplication<Application>().cacheDir
            val cutoff = System.currentTimeMillis() - 6L * 3600_000L
            cache.listFiles()?.forEach { f ->
                if (f.isFile && (f.name.startsWith("gate_") || f.name.startsWith("share_") || f.name.startsWith("photo_")) && f.lastModified() < cutoff) {
                    f.delete()
                }
            }
        }
    }

    fun activeBaseUrl(): String {
        val chosen = if (_mode.value == ConnectionMode.REMOTE) _remoteUrl.value else _localUrl.value
        return chosen.ifBlank { _remoteUrl.value.ifBlank { _localUrl.value } }
    }

    fun saveConnection(local: String, remote: String, newMode: ConnectionMode, token: String = _authToken.value) {
        val cleanLocal = local.trim()
        val cleanRemote = remote.trim().ifBlank { DEFAULT_RENDER_URL }
        val cleanTok = token.trim()
        _localUrl.value = cleanLocal
        _remoteUrl.value = cleanRemote
        _authToken.value = cleanTok
        _mode.value = newMode
        client.setAuthToken(cleanTok)
        prefs.edit()
            .putString("local_url", cleanLocal)
            .putString("remote_url", cleanRemote)
            .putString("api_auth_token", cleanTok)
            .putString("mode", newMode.name)
            .apply()
        _toastMessage.value = "تم حفظ إعدادات السيرفر والأمان"
        reconnect()
    }

    fun testConnectionUrl(urlInput: String, tokenInput: String) {
        val cleanUrl = urlInput.trim()
        if (cleanUrl.isBlank()) {
            _connectionTestStatus.value = "أدخل رابط السيرفر أولاً"
            return
        }
        _connectionTestStatus.value = "جاري الاختبار..."
        viewModelScope.launch(Dispatchers.IO) {
            client.setAuthToken(tokenInput.trim())
            val res = runCatching { client.testConnection(cleanUrl) }
                .getOrElse { false to "تعذّر الوصول: ${it.message}" }
            client.setAuthToken(_authToken.value)
            _connectionTestStatus.value = res.second
        }
    }

    fun loadServerConfigMeta() {
        val base = activeBaseUrl()
        if (base.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { client.fetchConfigMeta(base) }.getOrNull()?.let { meta ->
                if (meta.ntfyTopicUrl.isNotBlank()) {
                    _ntfyUrl.value = meta.ntfyTopicUrl
                    prefs.edit().putString("ntfy_url", meta.ntfyTopicUrl).apply()
                }
            }
        }
    }

    fun saveNtfyTopic(url: String) {
        val clean = url.trim()
        _ntfyUrl.value = clean
        prefs.edit().putString("ntfy_url", clean).apply()
        val base = activeBaseUrl()
        if (base.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            val res = runCatching { client.updateNtfyTopicUrl(base, clean) }
                .getOrElse { false to "تعذّر الحفظ: ${it.message}" }
            _toastMessage.value = res.second
        }
    }

    fun reconnect() {
        val gen = wsGeneration.incrementAndGet()
        reconnectJob?.cancel()
        webSocket?.close(1000, "reconnecting")
        webSocket = null
        _connected.value = false
        val base = activeBaseUrl()
        if (base.isBlank()) return

        viewModelScope.launch(Dispatchers.IO) {
            if (gen != wsGeneration.get()) return@launch
            try {
                client.fetchStatus(base)?.let { st ->
                    applyServerStatusPreservingHero(st)
                    _connected.value = true
                    markSyncedNow()
                }
                val evs = client.fetchEvents(base)
                updateEventsList(evs)
                _cameraPresets.value = client.fetchCameraPresets(base)
            } catch (_: Exception) {
            }

            if (gen != wsGeneration.get()) return@launch
            webSocket = client.connectWebSocket(
                baseUrl = base,
                onStatus = { s ->
                    applyServerStatusPreservingHero(s)
                    markSyncedNow()
                },
                onThiefAlert = { msg, _ ->
                    showThiefNotification(msg)
                    playQuickSirenBeep()
                    speakArabicNotice("تنبيه أمني! تم رصد شخص في الحظيرة")
                    refreshEvents()
                },
                onConnectionChanged = { ok ->
                    if (gen != wsGeneration.get()) return@connectWebSocket
                    _connected.value = ok
                    if (ok) markSyncedNow() else scheduleReconnect()
                }
            )
        }
    }

    private fun loadV380Config(): V380Config {
        return V380Config(
            enabled = prefs.getBoolean("v380_enabled", false),
            name = prefs.getString("v380_name", "كاميرا اللمبة V380") ?: "كاميرا اللمبة V380",
            ip = prefs.getString("v380_ip", "") ?: "",
            port = prefs.getInt("v380_port", 8800),
            deviceId = prefs.getLong("v380_id", 0L),
            username = prefs.getString("v380_user", "admin") ?: "admin",
            password = prefs.getString("v380_pass", "") ?: "",
            role = prefs.getString("v380_role", "both") ?: "both"
        )
    }

    private fun saveV380Config(cfg: V380Config) {
        _v380Config.value = cfg
        prefs.edit()
            .putBoolean("v380_enabled", cfg.enabled)
            .putString("v380_name", cfg.name)
            .putString("v380_ip", cfg.ip)
            .putInt("v380_port", cfg.port)
            .putLong("v380_id", cfg.deviceId)
            .putString("v380_user", cfg.username)
            .putString("v380_pass", cfg.password)
            .putString("v380_role", cfg.role)
            .apply()
    }

    private fun mergeLocalV380Camera(st: ServerStatus): ServerStatus {
        val cfg = _v380Config.value
        val remoteCams = st.cameras.filter { it.id != "v380_local" }
        if (!cfg.enabled || cfg.ip.isBlank() || cfg.deviceId <= 0L) {
            return st.copy(cameras = remoteCams)
        }
        val prevLocal = _status.value.cameras.find { it.id == "v380_local" }
        val localCam = CameraInfo(
            id = "v380_local",
            name = cfg.name.ifBlank { "كاميرا V380 (${cfg.deviceId})" },
            role = cfg.role,
            status = "running",
            videoSource = "v380://${cfg.ip}:${cfg.port}?id=${cfg.deviceId}",
            armed = prevLocal?.armed ?: true,
            pointMode = prevLocal?.pointMode ?: true,
            liveSheep = prevLocal?.liveSheep ?: 0,
            intruderActive = prevLocal?.intruderActive ?: false
        )
        if (_selectedCamId.value == "cam_1" && remoteCams.none { it.id == "cam_1" && it.videoSource.isNotBlank() }) {
            _selectedCamId.value = "v380_local"
        }
        return st.copy(cameras = listOf(localCam) + remoteCams)
    }

    private fun applyServerStatusPreservingHero(st: ServerStatus) {
        val merged = mergeLocalV380Camera(st)
        val anyLocalIntruder = merged.cameras.any { it.id == "v380_local" && it.intruderActive }
        _status.value = merged.copy(intruderActive = merged.intruderActive || anyLocalIntruder)
        if (st.liveSheep > 0) {
            persistDisplayCount(st.liveSheep, "كاميرا الزريبة")
        }
    }

    private fun persistDisplayCount(count: Int, sourceLabel: String) {
        val clean = count.coerceAtLeast(0)
        val now = System.currentTimeMillis()
        _displayFlockCount.value = clean
        _displayCountSource.value = sourceLabel
        _displayCountTimeMs.value = now
        prefs.edit()
            .putInt("last_display_count", clean)
            .putString("last_display_source", sourceLabel)
            .putLong("last_display_time_ms", now)
            .apply()
    }

    private fun updateEventsList(serverEvs: List<GuardEvent>) {
        lastServerEvents = serverEvs
        val merged = synchronized(localGuardEvents) {
            (localGuardEvents + serverEvs)
                .distinctBy { it.id to it.message }
                .sortedByDescending { it.createdAt }
                .take(80)
        }
        _events.value = merged
        val lastSeenId = prefs.getLong("last_seen_alert_id", 0L)
        _unreadAlertsCount.value = merged.count { it.eventType == "thief_alert" && it.id > lastSeenId }
    }

    private fun loadLocalEventsFromPrefs(): List<GuardEvent> {
        val raw = prefs.getString("local_guard_events", null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val list = ArrayList<GuardEvent>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val snap = o.optString("snapshot", "").takeIf { it.isNotBlank() }
                list.add(
                    GuardEvent(
                        id = o.optLong("id", 0L),
                        createdAt = o.optDouble("created_at", 0.0),
                        eventType = o.optString("event_type", "info"),
                        message = o.optString("message", ""),
                        snapshotFilename = snap
                    )
                )
            }
            list
        }.getOrDefault(emptyList())
    }

    private fun saveLocalEventsToPrefs() {
        val snapshotCopy = synchronized(localGuardEvents) { localGuardEvents.take(30) }
        val arr = JSONArray()
        snapshotCopy.forEach { ev ->
            arr.put(
                JSONObject().apply {
                    put("id", ev.id)
                    put("created_at", ev.createdAt)
                    put("event_type", ev.eventType)
                    put("message", ev.message)
                    put("snapshot", ev.snapshotFilename ?: "")
                }
            )
        }
        prefs.edit().putString("local_guard_events", arr.toString()).apply()
    }

    private fun recordLocalGuardEvent(eventType: String, message: String, snapshot: Bitmap? = null) {
        val nowMs = System.currentTimeMillis()
        var snapRef: String? = null
        if (snapshot != null) {
            runCatching {
                val dir = File(getApplication<Application>().filesDir, "local_alerts").apply { mkdirs() }
                val fname = "alert_$nowMs.jpg"
                File(dir, fname).outputStream().use { out ->
                    snapshot.compress(Bitmap.CompressFormat.JPEG, 88, out)
                }
                snapRef = "local:$fname"
                // Keep disk clean: prune old local alert JPEGs beyond 30
                dir.listFiles()
                    ?.sortedByDescending { it.lastModified() }
                    ?.drop(30)
                    ?.forEach { it.delete() }
            }
        }
        val ev = GuardEvent(
            id = nowMs,
            createdAt = nowMs / 1000.0,
            eventType = eventType,
            message = message,
            snapshotFilename = snapRef
        )
        synchronized(localGuardEvents) {
            localGuardEvents.add(0, ev)
            if (localGuardEvents.size > 30) {
                localGuardEvents.subList(30, localGuardEvents.size).clear()
            }
        }
        saveLocalEventsToPrefs()
        updateEventsList(lastServerEvents)
    }

    fun markAlertsSeen() {
        val maxId = _events.value.maxOfOrNull { it.id } ?: return
        val prev = prefs.getLong("last_seen_alert_id", 0L)
        if (maxId > prev) {
            prefs.edit().putLong("last_seen_alert_id", maxId).apply()
        }
        _unreadAlertsCount.value = 0
    }

    private fun markSyncedNow() {
        val fmt = java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        _lastSyncTimeText.value = fmt.format(java.util.Date())
    }

    fun toggleAutoRefresh(enabled: Boolean) {
        _autoRefreshEnabled.value = enabled
        prefs.edit().putBoolean("auto_refresh", enabled).apply()
        if (enabled) startAutoRefreshLoop() else autoRefreshJob?.cancel()
    }

    fun refreshNow() {
        val base = activeBaseUrl()
        if (base.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                client.fetchStatus(base)?.let { st ->
                    applyServerStatusPreservingHero(st)
                    _connected.value = true
                    markSyncedNow()
                }
                updateEventsList(client.fetchEvents(base))
            } catch (_: Exception) {
            }
        }
    }

    private fun startAutoRefreshLoop() {
        autoRefreshJob?.cancel()
        autoRefreshJob = viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(10000)
                if (_autoRefreshEnabled.value) {
                    val base = activeBaseUrl()
                    if (base.isNotBlank()) {
                        try {
                            client.fetchStatus(base)?.let { st ->
                                applyServerStatusPreservingHero(st)
                                _connected.value = true
                                markSyncedNow()
                            }
                            updateEventsList(client.fetchEvents(base))
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }
    }

    private fun scheduleReconnect() {
        if (reconnectJob?.isActive == true) return
        reconnectJob = viewModelScope.launch(Dispatchers.IO) {
            delay(3500)
            if (!_connected.value) {
                reconnect()
            }
        }
    }

    fun toggleArmed() {
        val target = !_status.value.armed
        _status.value = _status.value.copy(armed = target, intruderActive = if (target) _status.value.intruderActive else false)
        syncV380GuardLoop()
        recordLocalGuardEvent(
            eventType = "info",
            message = if (target) "تم تفعيل الحراسة الليلية" else "تم إيقاف الحراسة مؤقتاً"
        )
        val base = activeBaseUrl()
        if (base.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (client.setArmed(base, target)) {
                    refreshEvents()
                }
            } catch (_: Exception) {
                // Local guard already toggled cleanly
            }
        }
    }

    fun setCountingMode(
        denseFlockMode: Boolean? = null,
        pointMode: Boolean? = null,
        roiYMin: Double? = null
    ) {
        val base = activeBaseUrl()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                client.updateMode(base, denseFlockMode, pointMode, roiYMin)?.let {
                    applyServerStatusPreservingHero(it)
                }
            } catch (e: Exception) {
                _toastMessage.value = "تعذّر تحديث الوضع: ${e.message}"
            }
        }
    }

    fun discoverV380Cameras() {
        if (_v380Discovering.value) return
        _v380Discovering.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val found = V380Client.discoverCameras(timeoutMs = 1500)
                _v380Discovered.value = found
                _toastMessage.value = if (found.isNotEmpty()) {
                    "تم العثور على ${found.size} كاميرا V380 على الشبكة"
                } else {
                    "لم تُكتشف كاميرا تلقائياً — تأكد من اتصالها بنفس الواي فاي"
                }
            } finally {
                _v380Discovering.value = false
            }
        }
    }

    fun testAndConnectCamera(
        brand: String,
        ip: String,
        port: Int,
        username: String,
        password: String,
        channel: Int,
        quality: String,
        applyImmediately: Boolean,
        role: String = "both",
        cameraName: String = "",
        createNew: Boolean = false,
        cameraId: String = "",
        v380DeviceId: Long = 0L
    ) {
        _testingCamera.value = true
        _cameraTestResult.value = null
        if (brand == "v380_bulb") {
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    val cfg = V380Config(
                        enabled = true,
                        name = cameraName.ifBlank { "كاميرا اللمبة V380" },
                        ip = ip.trim(),
                        port = if (port in 1..65535) port else 8800,
                        deviceId = v380DeviceId,
                        username = username.ifBlank { "admin" },
                        password = password,
                        role = role
                    )
                    val res = V380Client.testAndCaptureFrame(cfg, highRes = true)
                    if (res.ok) {
                        saveV380Config(cfg)
                        _selectedCamId.value = "v380_local"
                        res.snapshot?.let { _liveFrame.value = it }
                        _status.value = mergeLocalV380Camera(_status.value)
                        recordLocalGuardEvent("info", "تم ربط ${cfg.name} (${cfg.deviceId}) بنجاح", res.snapshot)
                        syncV380GuardLoop()
                        _cameraTestResult.value = CameraTestResult(true, "v380://${cfg.ip}:${cfg.port}", res.message)
                        _toastMessage.value = "تم ربط كاميرا V380 بنجاح"
                    } else {
                        _cameraTestResult.value = CameraTestResult(false, "", res.message)
                    }
                } catch (e: Exception) {
                    _cameraTestResult.value = CameraTestResult(false, "", "تعذّر فحص V380: ${e.message}")
                } finally {
                    _testingCamera.value = false
                }
            }
            return
        }
        val base = activeBaseUrl()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val res = client.buildAndTestCamera(
                    base, brand, ip, port, username, password, channel, quality,
                    applyImmediately, role, cameraName, createNew, cameraId
                )
                _cameraTestResult.value = res
                if (res.ok && applyImmediately) {
                    client.fetchStatus(base)?.let { st -> applyServerStatusPreservingHero(st) }
                    _toastMessage.value = "تم ربط الكاميرا وتشغيل المراقبة"
                }
            } catch (e: Exception) {
                _cameraTestResult.value = CameraTestResult(false, "", "خطأ في الاتصال بالسيرفر: ${e.message}")
            } finally {
                _testingCamera.value = false
            }
        }
    }

    fun toggleCameraArmed(camId: String, armed: Boolean) {
        if (camId == "v380_local") {
            _status.value = _status.value.copy(
                cameras = _status.value.cameras.map { if (it.id == camId) it.copy(armed = armed, intruderActive = if (armed) it.intruderActive else false) else it }
            )
            syncV380GuardLoop()
            _toastMessage.value = if (armed) "تم تفعيل حراسة الكاميرا" else "تم إيقاف حراسة الكاميرا"
            return
        }
        val base = activeBaseUrl()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (client.setCameraArmed(base, camId, armed)) {
                    client.fetchStatus(base)?.let { applyServerStatusPreservingHero(it) }
                    refreshEvents()
                    _toastMessage.value = if (armed) "تم تفعيل حراسة الكاميرا" else "تم إيقاف حراسة الكاميرا"
                }
            } catch (e: Exception) {
                _toastMessage.value = "خطأ: ${e.message}"
            }
        }
    }

    fun setCameraCountingMode(camId: String, denseFlockMode: Boolean? = null, pointMode: Boolean? = null) {
        if (camId == "v380_local") {
            _status.value = _status.value.copy(
                cameras = _status.value.cameras.map {
                    if (it.id == camId) it.copy(pointMode = pointMode ?: it.pointMode) else it
                }
            )
            return
        }
        val base = activeBaseUrl()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (client.updateCameraMode(base, camId, denseFlockMode, pointMode)) {
                    client.fetchStatus(base)?.let { applyServerStatusPreservingHero(it) }
                }
            } catch (e: Exception) {
                _toastMessage.value = "خطأ: ${e.message}"
            }
        }
    }

    fun resetCameraCounts(camId: String) {
        val base = activeBaseUrl()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (client.resetCameraCounts(base, camId)) {
                    client.fetchStatus(base)?.let { applyServerStatusPreservingHero(it) }
                    _toastMessage.value = "تم تصفير عدّاد الكاميرا"
                }
            } catch (e: Exception) {
                _toastMessage.value = "خطأ: ${e.message}"
            }
        }
    }

    fun setCameraRole(camId: String, role: String) {
        if (camId == "v380_local") {
            saveV380Config(_v380Config.value.copy(role = role))
            _status.value = mergeLocalV380Camera(_status.value)
            syncV380GuardLoop()
            _toastMessage.value = "تم تحديث دور الكاميرا"
            return
        }
        val base = activeBaseUrl()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (client.updateCameraRole(base, camId, role)) {
                    client.fetchStatus(base)?.let { applyServerStatusPreservingHero(it) }
                    _toastMessage.value = "تم تحديث دور الكاميرا"
                }
            } catch (e: Exception) {
                _toastMessage.value = "خطأ: ${e.message}"
            }
        }
    }

    fun deleteCamera(camId: String) {
        if (camId == "v380_local") {
            if (streamJob?.isActive == true && _selectedCamId.value == "v380_local") stopLiveStream()
            saveV380Config(_v380Config.value.copy(enabled = false))
            _status.value = mergeLocalV380Camera(_status.value)
            syncV380GuardLoop()
            _selectedCamId.value = _status.value.cameras.firstOrNull()?.id ?: "cam_1"
            _toastMessage.value = "تم فصل كاميرا V380"
            return
        }
        val base = activeBaseUrl()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (client.deleteCamera(base, camId)) {
                    client.fetchStatus(base)?.let { applyServerStatusPreservingHero(it) }
                    _toastMessage.value = "تم حذف الكاميرا"
                } else {
                    _toastMessage.value = "لا يمكن حذف آخر كاميرا"
                }
            } catch (e: Exception) {
                _toastMessage.value = "تعذّر الحذف: ${e.message}"
            }
        }
    }

    fun saveCameraZones(camId: String, gateStart: NormPoint?, gateEnd: NormPoint?, roiPolygon: List<NormPoint>) {
        val base = activeBaseUrl()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val ok = client.saveCameraZones(base, camId, gateStart, gateEnd, roiPolygon)
                if (ok) {
                    client.fetchStatus(base)?.let { applyServerStatusPreservingHero(it) }
                    _toastMessage.value = "تم حفظ حدود الحراسة وخط البوابة"
                } else {
                    _toastMessage.value = "تعذّر حفظ الحدود"
                }
            } catch (e: Exception) {
                _toastMessage.value = "خطأ: ${e.message}"
            }
        }
    }

    private fun readUriBytesAndName(uri: Uri): Pair<ByteArray, String>? {
        val cr = getApplication<Application>().contentResolver
        var fileName = "upload_${System.currentTimeMillis()}.jpg"
        cr.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) {
                fileName = cursor.getString(idx) ?: fileName
            }
        }
        val bytes = cr.openInputStream(uri)?.use { it.readBytes() } ?: return null
        return bytes to fileName
    }

    private fun resolveDisplayName(uri: Uri, fallback: String): String {
        val cr = getApplication<Application>().contentResolver
        cr.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) {
                return cursor.getString(idx) ?: fallback
            }
        }
        return fallback
    }

    // Instant On-Device Photo Preview Count (works offline too!) + Optional Modal Cloud SAHI Upgrade
    fun countImageFromPhoneUri(uri: Uri, useSahi: Boolean = true, camId: String? = null) {
        _countingOnDemand.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val cr = getApplication<Application>().contentResolver
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                val maxSide = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
                var sample = 1
                while (maxSide / sample > 1280) sample *= 2
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                val rawBmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                if (rawBmp == null) {
                    _toastMessage.value = "تعذّر قراءة الصورة"
                    return@launch
                }

                val dets = onDeviceDetector.detect(
                    bitmap = rawBmp,
                    sheepConf = 0.20f,
                    personConf = 0.40f,
                    iouThreshold = 0.55f,
                    targetClasses = intArrayOf(18)
                )
                val annotated = rawBmp.copy(Bitmap.Config.ARGB_8888, true)
                rawBmp.recycle()
                drawCountDots(annotated, dets)

                _photoPreview.value = PhotoPreviewResult(
                    uri = uri,
                    localCount = dets.size,
                    annotatedBitmap = annotated,
                    cloudCount = null,
                    upgradingCloud = useSahi && _connected.value
                )

                // If internet connected and SAHI requested, auto-upgrade via Modal GPU for +100 dense flocks!
                if (useSahi && _connected.value) {
                    upgradePhotoPreviewToCloud()
                }
            } catch (e: Exception) {
                _toastMessage.value = "خطأ في عدّ الصورة: ${e.message}"
            } finally {
                _countingOnDemand.value = false
            }
        }
    }

    fun upgradePhotoPreviewToCloud() {
        val current = _photoPreview.value ?: return
        val base = activeBaseUrl()
        if (base.isBlank()) return
        _photoPreview.value = current.copy(upgradingCloud = true, note = "")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val pair = readUriBytesAndName(current.uri)
                if (pair == null) {
                    _photoPreview.value = _photoPreview.value?.copy(upgradingCloud = false, note = "تعذّرت قراءة ملف الصورة")
                    return@launch
                }
                val roi = _status.value.roiYMin
                val res = client.countUploadedImage(base, pair.first, pair.second, useSahi = true, roiYMin = roi, camId = null)
                if (res.ok) {
                    _photoPreview.value = _photoPreview.value?.copy(
                        cloudCount = res.count,
                        upgradingCloud = false,
                        note = ""
                    )
                } else {
                    _photoPreview.value = _photoPreview.value?.copy(
                        upgradingCloud = false,
                        note = "بقي العدد المحلي (${res.message})"
                    )
                }
            } catch (e: Exception) {
                _photoPreview.value = _photoPreview.value?.copy(
                    upgradingCloud = false,
                    note = "السحابة غير متاحة الآن — استعمل النتيجة المحلية"
                )
            }
        }
    }

    fun commitPhotoPreviewCount() {
        val p = _photoPreview.value ?: return
        val count = p.cloudCount ?: p.localCount
        val srcLabel = if (p.cloudCount != null) "سحابة SAHI" else "ذكاء بالهاتف"
        _photoPreview.value = null
        persistDisplayCount(count, srcLabel)
        appendHistoryEntry(
            count = count,
            sourceKind = "photo",
            label = if (p.cloudCount != null) "صورة بالسحابة SAHI" else "صورة سريعة على الهاتف"
        )
        announceCountResult(count)
        _toastMessage.value = "تم اعتماد العدد: $count خروف"
    }

    fun dismissPhotoPreview() {
        _photoPreview.value = null
    }

    private fun drawCountDots(bmp: Bitmap, dets: List<OnDeviceDetection>) {
        val canvas = Canvas(bmp)
        val radius = (minOf(bmp.width, bmp.height) * 0.015f).coerceIn(7f, 16f)
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(34, 197, 94)
            style = Paint.Style.FILL
        }
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            strokeWidth = 2.5f
            style = Paint.Style.STROKE
        }
        dets.forEach { d ->
            val cx = (d.left + d.right) * 0.5f
            val cy = d.top + (d.bottom - d.top) * 0.42f
            canvas.drawCircle(cx, cy, radius, fillPaint)
            canvas.drawCircle(cx, cy, radius, ringPaint)
        }
    }

    fun uploadMediaFromPhoneUri(camId: String?, uri: Uri) {
        val base = activeBaseUrl()
        if (base.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val pair = readUriBytesAndName(uri)
                if (pair == null) {
                    _toastMessage.value = "تعذّر قراءة الملف"
                    return@launch
                }
                val ok = client.uploadCameraMedia(base, camId, pair.first, pair.second)
                if (ok) {
                    client.fetchStatus(base)?.let { applyServerStatusPreservingHero(it) }
                    _toastMessage.value = "تم رفع وتشغيل الملف على الكاميرا"
                } else {
                    _toastMessage.value = "فشل رفع الملف"
                }
            } catch (e: Exception) {
                _toastMessage.value = "خطأ: ${e.message}"
            }
        }
    }

    private fun isLocalV380Target(camId: String?): Boolean {
        val cfg = _v380Config.value
        if (!cfg.enabled || cfg.ip.isBlank() || cfg.deviceId <= 0L) return false
        if (camId == "v380_local") return true
        val chosen = camId ?: _selectedCamId.value
        if (chosen == "v380_local") return true
        val match = _status.value.cameras.find { it.id == chosen }
        return match?.videoSource?.startsWith("v380://") == true || _status.value.cameras.none { it.id != "v380_local" && it.videoSource.isNotBlank() }
    }

    fun triggerOnDemandCount(camId: String? = null, useSahi: Boolean = true) {
        if (isLocalV380Target(camId)) {
            _countingOnDemand.value = true
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    val res = V380Client.testAndCaptureFrame(_v380Config.value, highRes = true)
                    val bmp = res.snapshot
                    if (bmp == null) {
                        _toastMessage.value = res.message.ifBlank { "تعذّر التقاط لقطة من كاميرا V380" }
                        return@launch
                    }
                    val tmpFile = File(getApplication<Application>().cacheDir, "v380_snap_${System.currentTimeMillis()}.jpg")
                    java.io.FileOutputStream(tmpFile).use { out ->
                        bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
                    }
                    bmp.recycle()
                    countImageFromPhoneUri(Uri.fromFile(tmpFile), useSahi = useSahi, camId = "v380_local")
                } catch (e: Exception) {
                    _toastMessage.value = "خطأ في لقطة V380: ${e.message}"
                } finally {
                    _countingOnDemand.value = false
                }
            }
            return
        }
        val base = activeBaseUrl()
        if (base.isBlank()) return
        _countingOnDemand.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val res = client.triggerOnDemandCount(base, camId, useSahi)
                _toastMessage.value = if (res.ok) {
                    persistDisplayCount(res.count, "سحابة SAHI")
                    appendHistoryEntry(
                        count = res.count,
                        sourceKind = "live",
                        label = "لقطة الكاميرا (SAHI)"
                    )
                    announceCountResult(res.count)
                    client.fetchStatus(base)?.let { applyServerStatusPreservingHero(it) }
                    refreshEvents()
                    "تم عدّ ${res.count} خروف بنجاح"
                } else {
                    if (res.message.contains("لا يوجد إطار") || res.message.contains("تعذّر التقاط")) {
                        "الكاميرا غير مربوطة بعد — اربط الكاميرا أو اختر صورة من هاتفك"
                    } else {
                        "تعذّر العدّ: ${res.message}"
                    }
                }
            } catch (e: Exception) {
                _toastMessage.value = "خطأ أثناء عدّ الأغنام: ${e.message}"
            } finally {
                _countingOnDemand.value = false
            }
        }
    }

    fun startGateRecording(camId: String? = null) {
        val base = activeBaseUrl()
        if (base.isBlank()) return
        val targetCam = camId ?: _status.value.cameras.firstOrNull { it.videoSource.isNotBlank() }?.id ?: "cam_1"
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val (ok, err) = client.startCameraRecording(base, targetCam)
                if (ok) {
                    _gateRecordingActive.value = true
                    _gateRecordingSeconds.value = 0
                    recTimerJob?.cancel()
                    recTimerJob = viewModelScope.launch {
                        while (isActive && _gateRecordingActive.value) {
                            delay(1000)
                            _gateRecordingSeconds.value += 1
                        }
                    }
                    _toastMessage.value = "بدأ تسجيل دخول الغنم — اضغط انتهاء عند اكتمال الدخول"
                } else {
                    _toastMessage.value = err ?: "تعذر بدء التسجيل"
                }
            } catch (e: Exception) {
                _toastMessage.value = "خطأ أثناء بدء التسجيل: ${e.message}"
            }
        }
    }

    fun stopGateRecordingAndCount(camId: String? = null) {
        val base = activeBaseUrl()
        if (base.isBlank()) return
        val targetCam = camId ?: _status.value.cameras.firstOrNull { it.recordingActive }?.id
            ?: _status.value.cameras.firstOrNull { it.videoSource.isNotBlank() }?.id
            ?: "cam_1"
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val job = client.stopCameraRecording(base, targetCam)
                if (job == null || job.jobId.isBlank()) {
                    _toastMessage.value = "تعذّر إنهاء التسجيل أو الفيديو قصير جداً"
                    return@launch
                }
                _gateRecordingActive.value = false
                recTimerJob?.cancel()
                _activeGateJob.value = job
                pollGateJob(job.jobId)
            } catch (e: Exception) {
                _toastMessage.value = "خطأ: ${e.message}"
            }
        }
    }

    fun prepareGateVideoForLineEdit(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            var bmp: Bitmap? = null
            var ratio = 9f / 16f
            var durationMs = 0L
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(getApplication(), uri)
                durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()
                    ?.coerceAtLeast(0L)
                    ?: 0L
                val sampleUs = if (durationMs > 1500L) 1_000_000L else 200_000L
                val raw = retriever.getFrameAtTime(sampleUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.frameAtTime
                if (raw != null) {
                    bmp = scaleBitmapDown(raw, 960)
                    if (bmp != raw) raw.recycle()
                    if (bmp.width > 0 && bmp.height > 0) {
                        ratio = (bmp.width.toFloat() / bmp.height.toFloat()).coerceIn(0.45f, 2.2f)
                    }
                }
            } catch (_: Exception) {
            } finally {
                runCatching { retriever.release() }
            }
            _pendingGateVideo.value = PendingGateVideo(
                uri = uri,
                preview = bmp,
                aspectRatio = ratio,
                durationMs = durationMs
            )
        }
    }

    fun updatePendingGatePreviewAt(timeMs: Long) {
        val current = _pendingGateVideo.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(getApplication(), current.uri)
                val raw = retriever.getFrameAtTime(
                    (timeMs * 1000L).coerceAtLeast(0L),
                    MediaMetadataRetriever.OPTION_CLOSEST
                ) ?: retriever.getFrameAtTime(
                    (timeMs * 1000L).coerceAtLeast(0L),
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                )
                if (raw != null) {
                    val scaled = scaleBitmapDown(raw, 960)
                    if (scaled != raw) raw.recycle()
                    if (_pendingGateVideo.value?.uri == current.uri) {
                        _pendingGateVideo.value = _pendingGateVideo.value?.copy(preview = scaled)
                    }
                }
            } catch (_: Exception) {
            } finally {
                runCatching { retriever.release() }
            }
        }
    }

    private fun scaleBitmapDown(raw: Bitmap, maxDim: Int): Bitmap {
        if (raw.width <= maxDim && raw.height <= maxDim) return raw
        val sc = minOf(maxDim.toFloat() / raw.width, maxDim.toFloat() / raw.height)
        return Bitmap.createScaledBitmap(
            raw,
            (raw.width * sc).toInt().coerceAtLeast(1),
            (raw.height * sc).toInt().coerceAtLeast(1),
            true
        )
    }

    fun dismissPendingGateVideo() {
        _pendingGateVideo.value = null
    }

    fun submitPendingGateVideo(
        startPt: NormPoint,
        endPt: NormPoint,
        inDirection: String,
        oneWay: Boolean,
        highAccuracy: Boolean = true
    ) {
        val pending = _pendingGateVideo.value ?: return
        _pendingGateVideo.value = null
        if (_useOnDeviceGate.value) {
            runOnDeviceGateCount(
                uri = pending.uri,
                gateStart = startPt,
                gateEnd = endPt,
                inDirection = inDirection,
                oneWay = oneWay,
                highAccuracy = highAccuracy
            )
        } else {
            uploadGateVideoUri(
                uri = pending.uri,
                gateStart = startPt,
                gateEnd = endPt,
                inDirection = inDirection,
                oneWay = oneWay,
                highAccuracy = highAccuracy,
                camId = null
            )
        }
    }

    fun cancelActiveGateJob() {
        onDeviceGateJob?.cancel()
        onDeviceGateJob = null
        gateJobPoll?.cancel()
        gateJobPoll = null
        _activeGateJob.value = null
        _toastMessage.value = "تم إلغاء عدّ الفيديو"
    }

    private fun runOnDeviceGateCount(
        uri: Uri,
        gateStart: NormPoint,
        gateEnd: NormPoint,
        inDirection: String,
        oneWay: Boolean,
        highAccuracy: Boolean
    ) {
        gateJobPoll?.cancel()
        onDeviceGateJob?.cancel()
        onDeviceGateJob = viewModelScope.launch(Dispatchers.IO) {
            _activeGateJob.value = GateJobStatus(
                jobId = "local_init",
                status = "running",
                progress = 2,
                highAccuracy = highAccuracy,
                onDevice = true,
                message = "جاري تشغيل نموذج الذكاء على الهاتف مباشرة..."
            )
            val res = OnDeviceGateProcessor.processVideoUri(
                context = getApplication(),
                detector = onDeviceDetector,
                uri = uri,
                gateStart = gateStart,
                gateEnd = gateEnd,
                inDirection = inDirection,
                oneWay = oneWay,
                highAccuracy = highAccuracy,
                isCancelled = { !isActive },
                onProgress = { done, total, sIn, sOut, elapsed ->
                    if (!isActive) return@processVideoUri
                    val net = maxOf(0, sIn - sOut)
                    val pct = if (total > 0) ((done * 100) / total).coerceIn(3, 99) else 50
                    _activeGateJob.value = GateJobStatus(
                        jobId = "local_running",
                        status = "running",
                        progress = pct,
                        framesDone = done,
                        framesTotal = total,
                        sheepIn = sIn,
                        sheepOut = sOut,
                        netEntered = net,
                        elapsedSec = elapsed,
                        highAccuracy = highAccuracy,
                        onDevice = true,
                        message = "على الهاتف ($pct%): دخل $sIn • الصافي $net"
                    )
                }
            )
            if (!isActive) return@launch
            if (res == null) {
                _activeGateJob.value = null
                _toastMessage.value = "تعذّرت قراءة إطارات الفيديو على الهاتف"
                return@launch
            }
            val doneJob = GateJobStatus(
                jobId = res.jobId,
                status = "done",
                progress = 100,
                framesDone = res.framesDone,
                framesTotal = res.framesTotal,
                sheepIn = res.sheepIn,
                sheepOut = res.sheepOut,
                netEntered = res.netEntered,
                elapsedSec = res.elapsedSec,
                highAccuracy = highAccuracy,
                onDevice = true,
                localReplayDir = res.replayDir.absolutePath,
                replayReady = res.replayDir.listFiles()?.isNotEmpty() == true,
                message = "تم الحساب على الهاتف (${res.elapsedSec} ث): دخل ${res.netEntered} خروف"
            )
            _activeGateJob.value = doneJob
            persistDisplayCount(res.netEntered, "ذكاء بالهاتف")
            appendHistoryEntry(
                count = res.netEntered,
                sheepIn = res.sheepIn,
                sheepOut = res.sheepOut,
                sourceKind = "video",
                label = "فيديو على الهاتف (${res.elapsedSec}ث)"
            )
            announceCountResult(res.netEntered)
            showGateDoneNotification(doneJob.message)
            _toastMessage.value = doneJob.message
            if (doneJob.replayReady) {
                openGateReplay(doneJob)
            }
        }
    }

    // Real-time Live CameraX Gate Frame inference
    fun detectLiveGateFrame(bmp: Bitmap): List<OnDeviceDetection> {
        return onDeviceDetector.detect(
            bitmap = bmp,
            sheepConf = 0.22f,
            personConf = 0.40f,
            iouThreshold = 0.60f,
            targetClasses = intArrayOf(18)
        )
    }

    fun saveLiveCameraGateResult(sheepIn: Int, sheepOut: Int, elapsedSec: Int) {
        val net = maxOf(0, sheepIn - sheepOut)
        persistDisplayCount(net, "كاميرا مباشرة")
        appendHistoryEntry(
            count = net,
            sheepIn = sheepIn,
            sheepOut = sheepOut,
            sourceKind = "live",
            label = "عدّ مباشر بالكاميرا (${elapsedSec}ث)"
        )
        announceCountResult(net)
        _toastMessage.value = "تم حفظ نتيجة العدّ المباشر: $net خروف"
    }

    fun adjustFlockCount(delta: Int) {
        val next = (_displayFlockCount.value + delta).coerceIn(0, 9999)
        persistDisplayCount(next, "تعديل يدوي")
        val latest = _flockHistory.value.firstOrNull()
        if (latest != null && (System.currentTimeMillis() - latest.timestampMs) < 3600_000L) {
            val updatedFirst = latest.copy(count = next)
            val updatedList = listOf(updatedFirst) + _flockHistory.value.drop(1)
            saveHistoryList(updatedList)
        } else {
            appendHistoryEntry(
                count = next,
                sourceKind = "manual",
                label = "تعديل يدوي"
            )
        }
    }

    private fun announceCountResult(counted: Int) {
        val target = _flockTarget.value
        val msg = if (target > 0 && counted < target) {
            "تنبيه، نقص في القطيع! العدد $counted من أصل $target، ناقص ${target - counted} رأس"
        } else {
            "اكتمل العدّ، العدد $counted خروف"
        }
        speakArabicNotice(msg)
    }

    fun uploadGateVideoUri(
        uri: Uri,
        gateStart: NormPoint = NormPoint(0.10f, 0.62f),
        gateEnd: NormPoint = NormPoint(0.95f, 0.62f),
        inDirection: String = "right_to_left",
        oneWay: Boolean = true,
        highAccuracy: Boolean = true,
        camId: String? = null
    ) {
        val base = activeBaseUrl()
        if (base.isBlank()) {
            _toastMessage.value = "العمل بالإنترنت يتطلب رابط السيرفر أو فعّل ذكاء الهاتف"
            return
        }
        onDeviceGateJob?.cancel()
        onDeviceGateJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                _activeGateJob.value = GateJobStatus(
                    jobId = "uploading",
                    status = "running",
                    progress = 5,
                    message = "جاري رفع الفيديو لعدّ الداخلين..."
                )
                val fileName = resolveDisplayName(uri, "gate_${System.currentTimeMillis()}.mp4")
                val job = client.uploadGateVideoUriStream(
                    baseUrl = base,
                    cr = getApplication<Application>().contentResolver,
                    uri = uri,
                    fileName = fileName,
                    gateStart = gateStart,
                    gateEnd = gateEnd,
                    inDirection = inDirection,
                    oneWay = oneWay,
                    highAccuracy = highAccuracy,
                    camId = camId
                )
                if (!isActive) return@launch
                if (job == null || job.jobId.isBlank()) {
                    _activeGateJob.value = null
                    _toastMessage.value = "فشل إرسال الفيديو للعدّ"
                    return@launch
                }
                _activeGateJob.value = job
                pollGateJob(job.jobId)
            } catch (e: Exception) {
                if (isActive) {
                    _activeGateJob.value = null
                    _toastMessage.value = "خطأ أثناء رفع الفيديو: ${e.message}"
                }
            }
        }
    }

    private fun pollGateJob(jobId: String) {
        val base = activeBaseUrl()
        gateJobPoll?.cancel()
        gateJobPoll = viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                val cur = try {
                    client.fetchGateJobStatus(base, jobId)
                } catch (_: Exception) {
                    null
                }
                if (cur != null) {
                    _activeGateJob.value = cur
                    if (cur.status == "done" || cur.status == "error") {
                        client.fetchStatus(base)?.let {
                            applyServerStatusPreservingHero(it)
                            markSyncedNow()
                        }
                        refreshEvents()
                        _toastMessage.value = cur.message
                        if (cur.status == "done") {
                            persistDisplayCount(cur.netEntered, "سحابة Render")
                            appendHistoryEntry(
                                count = cur.netEntered,
                                sheepIn = cur.sheepIn,
                                sheepOut = cur.sheepOut,
                                sourceKind = "video",
                                label = "فيديو السحابة (${cur.jobId.takeLast(4)})"
                            )
                            announceCountResult(cur.netEntered)
                            showGateDoneNotification(cur.message)
                            if (cur.replayReady) {
                                openGateReplay(cur)
                            }
                        }
                        break
                    }
                }
                delay(900)
            }
        }
    }

    fun openGateReplay(job: GateJobStatus) {
        _replayJob.value = job
        _replayPaused.value = false
        startReplayStream()
    }

    fun closeGateReplay() {
        replayStreamJob?.cancel()
        replayStreamJob = null
        _replayJob.value = null
        _replayFrame.value = null
        _replayPaused.value = false
    }

    fun toggleReplayPause() {
        val next = !_replayPaused.value
        _replayPaused.value = next
        if (next) {
            replayStreamJob?.cancel()
        } else {
            startReplayStream()
        }
    }

    fun toggleReplaySpeed() {
        _replaySlow.value = !_replaySlow.value
        if (!_replayPaused.value) {
            startReplayStream()
        }
    }

    private fun startReplayStream() {
        val job = _replayJob.value ?: return
        val base = activeBaseUrl()
        val speed = if (_replaySlow.value) 0.5f else 1.0f
        replayStreamJob?.cancel()
        replayStreamJob = viewModelScope.launch(Dispatchers.IO) {
            val localDirPath = job.localReplayDir
            if (job.onDevice && !localDirPath.isNullOrBlank()) {
                val files = File(localDirPath).listFiles { f -> f.name.endsWith(".jpg") }
                    ?.sortedBy { it.name }
                    ?: emptyList()
                if (files.isEmpty()) return@launch
                val frameDelayMs = if (_replaySlow.value) 170L else 85L
                var idx = 0
                while (isActive && _replayJob.value != null && !_replayPaused.value) {
                    val f = files[idx % files.size]
                    val bmp = BitmapFactory.decodeFile(f.absolutePath)
                    if (bmp != null) _replayFrame.value = bmp
                    idx = (idx + 1) % files.size
                    delay(if (idx == 0) 650L else frameDelayMs)
                }
            } else {
                while (isActive && _replayJob.value != null && !_replayPaused.value) {
                    client.streamGateReplay(
                        baseUrl = base,
                        jobId = job.jobId,
                        speed = speed,
                        isActive = { isActive && _replayJob.value != null && !_replayPaused.value },
                        onFrame = { bmp -> _replayFrame.value = bmp },
                        onError = { }
                    )
                    delay(500)
                }
            }
        }
    }

    fun flipGateDirection(camId: String, currentDirection: String) {
        val base = activeBaseUrl()
        val next = if (currentDirection == "right_to_left") "left_to_right" else "right_to_left"
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (client.updateCameraMode(base, camId, gateInDirection = next)) {
                    client.fetchStatus(base)?.let { applyServerStatusPreservingHero(it) }
                    _toastMessage.value = if (next == "left_to_right") {
                        "اتجاه الدخول الآن: من اليسار لليمين (أو من الأعلى للأسفل)"
                    } else {
                        "اتجاه الدخول الآن: من اليمين لليسار (أو من الأسفل للأعلى)"
                    }
                }
            } catch (e: Exception) {
                _toastMessage.value = "خطأ: ${e.message}"
            }
        }
    }

    fun toggleGateOneWay(camId: String, enabled: Boolean) {
        val base = activeBaseUrl()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (client.updateCameraMode(base, camId, gateOneWay = enabled)) {
                    client.fetchStatus(base)?.let { applyServerStatusPreservingHero(it) }
                    _toastMessage.value = if (enabled) "تم تفعيل الدخول باتجاه واحد فقط" else "تم تفعيل احتساب الداخل والخارج"
                }
            } catch (e: Exception) {
                _toastMessage.value = "خطأ: ${e.message}"
            }
        }
    }

    fun selectCamera(camId: String) {
        _selectedCamId.value = camId
        if (streamJob?.isActive == true) {
            stopLiveStream()
            startLiveStream()
        }
    }

    fun updateServerSource(source: String, ntfyUrl: String) {
        val base = activeBaseUrl()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val ok = client.updateVideoSource(base, source, ntfyUrl)
                if (ok) {
                    client.fetchStatus(base)?.let { applyServerStatusPreservingHero(it) }
                }
                _toastMessage.value = if (ok) "تم تحديث مصدر الكاميرا وحفظه" else "فشل تحديث الإعدادات"
            } catch (e: Exception) {
                _toastMessage.value = "خطأ: ${e.message}"
            }
        }
    }

    fun refreshEvents() {
        val base = activeBaseUrl()
        if (base.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                updateEventsList(client.fetchEvents(base))
            } catch (_: Exception) {
            }
        }
    }

    suspend fun loadSnapshot(filename: String): Bitmap? {
        return kotlinx.coroutines.withContext(Dispatchers.IO) {
            try {
                if (filename.startsWith("local:")) {
                    val file = File(File(getApplication<Application>().filesDir, "local_alerts"), filename.removePrefix("local:"))
                    return@withContext if (file.exists()) BitmapFactory.decodeFile(file.absolutePath) else null
                }
                client.fetchSnapshot(activeBaseUrl(), filename)
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun drawPersonBoxes(bmp: Bitmap, persons: List<OnDeviceDetection>) {
        if (persons.isEmpty()) return
        val canvas = Canvas(bmp)
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFEF4444")
            strokeWidth = 5f
            style = Paint.Style.STROKE
        }
        val tagBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#DDEF4444")
            style = Paint.Style.FILL
        }
        val txtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 26f
            isFakeBoldText = true
        }
        persons.forEach { d ->
            canvas.drawRect(d.left, d.top, d.right, d.bottom, strokePaint)
            val label = "شخص ${(d.confidence * 100).toInt()}%"
            val tw = txtPaint.measureText(label) + 14f
            val ly = (d.top - 32f).coerceAtLeast(0f)
            canvas.drawRect(d.left, ly, d.left + tw, ly + 32f, tagBg)
            canvas.drawText(label, d.left + 7f, ly + 24f, txtPaint)
        }
    }

    private fun processV380FrameDetections(raw: Bitmap, cfg: V380Config, includeSheep: Boolean): Bitmap {
        val targetClasses = if (includeSheep) intArrayOf(0, 18) else intArrayOf(0)
        val dets = onDeviceDetector.detect(
            bitmap = raw,
            sheepConf = 0.25f,
            personConf = 0.40f,
            iouThreshold = 0.55f,
            targetClasses = targetClasses
        )
        val sheepDets = dets.filter { it.classId == 18 }
        val personDets = dets.filter { it.classId == 0 }
        val camState = _status.value.cameras.find { it.id == "v380_local" }
        val guardEnabled = _status.value.armed && (camState?.armed ?: true) && (cfg.role == "thief" || cfg.role == "both")
        val intruder = guardEnabled && personDets.isNotEmpty()

        var displayBmp = raw
        val drawDots = includeSheep && (camState?.pointMode != false) && sheepDets.isNotEmpty()
        if (drawDots || (guardEnabled && personDets.isNotEmpty())) {
            val annotated = raw.copy(Bitmap.Config.ARGB_8888, true)
            if (drawDots) drawCountDots(annotated, sheepDets)
            if (guardEnabled && personDets.isNotEmpty()) drawPersonBoxes(annotated, personDets)
            displayBmp = annotated
        }

        val updatedCams = _status.value.cameras.map {
            if (it.id == "v380_local") {
                it.copy(
                    liveSheep = if (includeSheep) sheepDets.size else it.liveSheep,
                    intruderActive = intruder
                )
            } else {
                it
            }
        }
        val serverOnlyIntruder = updatedCams.any { it.id != "v380_local" && it.intruderActive }
        _status.value = _status.value.copy(
            cameras = updatedCams,
            intruderActive = intruder || serverOnlyIntruder
        )

        val now = System.currentTimeMillis()
        if (intruder && now - lastLocalThiefBeepMs >= 10_000L) {
            lastLocalThiefBeepMs = now
            recordLocalGuardEvent(
                eventType = "thief_alert",
                message = "تنبيه: تم رصد شخص أمام ${cfg.name}!",
                snapshot = displayBmp
            )
            playQuickSirenBeep()
            showThiefNotification("تنبيه أمني! تم رصد شخص أمام ${cfg.name}")
            speakArabicNotice("تنبيه أمني! تم رصد شخص في الحظيرة")
        }
        return displayBmp
    }

    private fun syncV380GuardLoop() {
        val cfg = _v380Config.value
        val camState = _status.value.cameras.find { it.id == "v380_local" }
        val shouldGuard = cfg.enabled &&
            cfg.ip.isNotBlank() &&
            cfg.deviceId > 0L &&
            _status.value.armed &&
            (camState?.armed ?: true) &&
            (cfg.role == "thief" || cfg.role == "both")

        if (!shouldGuard) {
            v380GuardJob?.cancel()
            v380GuardJob = null
            return
        }
        if (v380GuardJob?.isActive == true) return
        v380GuardJob = viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                if (streamJob?.isActive != true) {
                    runCatching {
                        val res = V380Client.testAndCaptureFrame(_v380Config.value, highRes = false)
                        res.snapshot?.let { bmp ->
                            processV380FrameDetections(bmp, _v380Config.value, includeSheep = false)
                        }
                    }
                }
                delay(3500L)
            }
        }
    }

    fun startLiveStream() {
        if (streamJob?.isActive == true) return
        val camId = _selectedCamId.value
        _streamError.value = null
        if (isLocalV380Target(camId)) {
            val cfg = _v380Config.value
            streamJob = viewModelScope.launch(Dispatchers.IO) {
                var lastAiMs = 0L
                V380Client.streamFrames(
                    cfg = cfg,
                    highRes = false,
                    isActive = { isActive },
                    onFrame = { raw ->
                        var displayBmp = raw
                        val now = System.currentTimeMillis()
                        if (now - lastAiMs >= 1000L) {
                            lastAiMs = now
                            displayBmp = processV380FrameDetections(raw, _v380Config.value, includeSheep = true)
                        }
                        _liveFrame.value = displayBmp
                    },
                    onError = { err -> _streamError.value = err }
                )
            }
            return
        }
        val base = activeBaseUrl()
        if (base.isBlank()) return
        streamJob = viewModelScope.launch(Dispatchers.IO) {
            client.streamMjpeg(
                baseUrl = base,
                camId = camId,
                isActive = { isActive },
                onFrame = { bmp -> _liveFrame.value = bmp },
                onError = { err -> _streamError.value = err }
            )
        }
    }

    fun stopLiveStream() {
        streamJob?.cancel()
        streamJob = null
        _liveFrame.value = null
    }

    fun clearToast() {
        _toastMessage.value = null
    }

    fun setUseOnDeviceGate(enabled: Boolean) {
        _useOnDeviceGate.value = enabled
        prefs.edit().putBoolean("use_on_device_gate", enabled).apply()
        _toastMessage.value = if (enabled) "تم تفعيل التحليل السريع على الهاتف" else "تم التحويل للتحليل عبر السحابة"
    }

    fun setThemeMode(mode: AppThemeMode) {
        _themeMode.value = mode
        prefs.edit().putString("theme_mode", mode.name).apply()
    }

    fun cycleThemeMode() {
        val next = when (_themeMode.value) {
            AppThemeMode.AUTO -> AppThemeMode.LIGHT
            AppThemeMode.LIGHT -> AppThemeMode.DARK
            AppThemeMode.DARK -> AppThemeMode.AUTO
        }
        setThemeMode(next)
    }

    fun setFlockTarget(target: Int) {
        val clean = target.coerceIn(0, 9999)
        _flockTarget.value = clean
        prefs.edit().putInt("flock_target", clean).apply()
        _toastMessage.value = if (clean > 0) "تم تحديد هدف القطيع: $clean رأس" else "تم إلغاء هدف القطيع"
    }

    fun setSessionTag(tag: String) {
        _sessionTag.value = tag
        prefs.edit().putString("session_tag", tag).apply()
    }

    private fun loadHistoryFromPrefs(): List<FlockHistoryEntry> {
        val raw = prefs.getString("flock_history", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<FlockHistoryEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    FlockHistoryEntry(
                        id = o.optString("id", "$i"),
                        timestampMs = o.optLong("ts", 0L),
                        count = o.optInt("count", 0),
                        sheepIn = o.optInt("in", 0),
                        sheepOut = o.optInt("out", 0),
                        targetFlock = o.optInt("target", 0),
                        sourceKind = o.optString("kind", "video"),
                        sessionTag = o.optString("tag", "مساء"),
                        label = o.optString("label", "")
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveHistoryList(list: List<FlockHistoryEntry>) {
        val trimmed = list.take(20)
        _flockHistory.value = trimmed
        val arr = JSONArray()
        trimmed.forEach { item ->
            arr.put(
                JSONObject()
                    .put("id", item.id)
                    .put("ts", item.timestampMs)
                    .put("count", item.count)
                    .put("in", item.sheepIn)
                    .put("out", item.sheepOut)
                    .put("target", item.targetFlock)
                    .put("kind", item.sourceKind)
                    .put("tag", item.sessionTag)
                    .put("label", item.label)
            )
        }
        prefs.edit().putString("flock_history", arr.toString()).apply()
    }

    private fun appendHistoryEntry(
        count: Int,
        sheepIn: Int = 0,
        sheepOut: Int = 0,
        sourceKind: String,
        label: String
    ) {
        val tag = _sessionTag.value
        val fullLabel = if (tag != "حر" && label.isNotBlank()) "$tag • $label" else label
        val entry = FlockHistoryEntry(
            id = "${System.currentTimeMillis()}",
            timestampMs = System.currentTimeMillis(),
            count = count,
            sheepIn = sheepIn,
            sheepOut = sheepOut,
            targetFlock = _flockTarget.value,
            sourceKind = sourceKind,
            sessionTag = tag,
            label = fullLabel
        )
        saveHistoryList(listOf(entry) + _flockHistory.value)
    }

    fun clearFlockHistory() {
        _flockHistory.value = emptyList()
        prefs.edit().remove("flock_history").apply()
        _toastMessage.value = "تم مسح سجل العدّ"
    }

    fun saveGateReplayToGallery(jobId: String) {
        if (_savingReplay.value) return
        val base = activeBaseUrl()
        val job = _replayJob.value
        _savingReplay.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (job?.onDevice == true && !job.localReplayDir.isNullOrBlank()) {
                    // Pick peak-tracked middle frame rather than empty trailing barn frame
                    val files = File(job.localReplayDir).listFiles { f -> f.name.endsWith(".jpg") }
                        ?.sortedBy { it.name }
                        ?: emptyList()
                    val bestFile = files.getOrNull(files.size / 2) ?: files.lastOrNull()
                    val bmp = bestFile?.let { BitmapFactory.decodeFile(it.absolutePath) }
                    if (bmp != null) {
                        saveSnapshotToGallery(bmp, "gate_${job.netEntered}")
                        bmp.recycle()
                    } else {
                        _toastMessage.value = "لا توجد لقطة محفوظة"
                    }
                    return@launch
                }
                val bytes = client.downloadGateReplayBytes(base, jobId)
                if (bytes == null || bytes.isEmpty()) {
                    _toastMessage.value = "تعذّر تنزيل فيديو الإعادة"
                    return@launch
                }
                val fileName = "BarnGuard_${jobId}.mp4"
                val ctx = getApplication<Application>()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                        put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/BarnGuard")
                        put(MediaStore.Video.Media.IS_PENDING, 1)
                    }
                    val cr = ctx.contentResolver
                    val uri = cr.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) {
                        cr.openOutputStream(uri)?.use { it.write(bytes) }
                        values.clear()
                        values.put(MediaStore.Video.Media.IS_PENDING, 0)
                        cr.update(uri, values, null, null)
                        _toastMessage.value = "تم حفظ الفيديو في المعرض ($fileName)"
                    } else {
                        _toastMessage.value = "تعذّر الحفظ في المعرض"
                    }
                } else {
                    val out = File(ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES), fileName)
                    out.parentFile?.mkdirs()
                    out.writeBytes(bytes)
                    _toastMessage.value = "تم حفظ الملف: ${out.name}"
                }
            } catch (e: Exception) {
                _toastMessage.value = "خطأ أثناء حفظ الفيديو: ${e.message}"
            } finally {
                _savingReplay.value = false
            }
        }
    }

    fun saveSnapshotToGallery(bmp: Bitmap, tag: String = "snapshot") {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val ctx = getApplication<Application>()
                val fileName = "BarnGuard_${tag}_${System.currentTimeMillis()}.jpg"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/BarnGuard")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                    val cr = ctx.contentResolver
                    val uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) {
                        cr.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                        values.clear()
                        values.put(MediaStore.Images.Media.IS_PENDING, 0)
                        cr.update(uri, values, null, null)
                        _toastMessage.value = "تم حفظ اللقطة في المعرض"
                    }
                } else {
                    val out = File(ctx.getExternalFilesDir(Environment.DIRECTORY_PICTURES), fileName)
                    out.parentFile?.mkdirs()
                    out.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                    _toastMessage.value = "تم حفظ اللقطة: ${out.name}"
                }
            } catch (e: Exception) {
                _toastMessage.value = "تعذّر حفظ الصورة: ${e.message}"
            }
        }
    }

    fun shareSnapshotBitmap(bmp: Bitmap, caption: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val ctx = getApplication<Application>()
                val out = File(ctx.cacheDir, "share_${System.currentTimeMillis()}.jpg")
                out.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", out)
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "image/jpeg"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_TEXT, caption)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(sendIntent, "مشاركة اللقطة").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.startActivity(chooser)
            } catch (e: Exception) {
                _toastMessage.value = "تعذّر مشاركة الصورة: ${e.message}"
            }
        }
    }

    fun playQuickSirenBeep() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val tg = ToneGenerator(AudioManager.STREAM_ALARM, 95)
                repeat(3) {
                    tg.startTone(ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK, 350)
                    delay(450)
                }
                tg.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun openAppPendingIntent(ctx: Context): PendingIntent {
        val intent = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            ctx,
            100,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getApplication<Application>().getSystemService(NotificationManager::class.java)
            val sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val alarmAttrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val channel = NotificationChannel(
                CHANNEL_ID,
                "إنذارات كشف السارق",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "تنبيهات فورية عند اكتشاف شخص داخل الحظيرة"
                enableVibration(true)
                setSound(sound, alarmAttrs)
            }
            nm.createNotificationChannel(channel)

            val doneCh = NotificationChannel(
                DONE_CHANNEL_ID,
                "نتائج عدّ الغنم",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "إشعار عند انتهاء تحليل فيديو دخول الغنم"
            }
            nm.createNotificationChannel(doneCh)
        }
    }

    private fun showGateDoneNotification(message: String) {
        val ctx = getApplication<Application>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                ctx,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        val notif = NotificationCompat.Builder(ctx, DONE_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setContentTitle("اكتمل عدّ دخول الغنم")
            .setContentText(message)
            .setContentIntent(openAppPendingIntent(ctx))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(ctx).notify((System.currentTimeMillis() and 0x7FFFFFFF).toInt(), notif)
    }

    private fun showThiefNotification(message: String) {
        val ctx = getApplication<Application>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                ctx,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        val notif = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("تنبيه أمني - حظيرة الغنم!")
            .setContentText(message)
            .setContentIntent(openAppPendingIntent(ctx))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(ctx).notify((System.currentTimeMillis() and 0x7FFFFFFF).toInt(), notif)
    }

    override fun onCleared() {
        v380GuardJob?.cancel()
        stopLiveStream()
        onDeviceGateJob?.cancel()
        gateJobPoll?.cancel()
        onDeviceDetector.close()
        runCatching {
            ttsEngine?.stop()
            ttsEngine?.shutdown()
        }
        reconnectJob?.cancel()
        webSocket?.close(1000, "cleared")
        super.onCleared()
    }

    companion object {
        private const val CHANNEL_ID = "sheep_guard_alerts"
        private const val DONE_CHANNEL_ID = "sheep_guard_done"
        const val DEFAULT_RENDER_URL = "https://smart-barn-guard.onrender.com"
    }
}

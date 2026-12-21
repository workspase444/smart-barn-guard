package com.sheepguard.app.ui

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.sheepguard.app.ai.OnDeviceDetector
import com.sheepguard.app.ai.OnDeviceGateProcessor
import com.sheepguard.app.data.AppThemeMode
import com.sheepguard.app.data.CameraPreset
import com.sheepguard.app.data.CameraTestResult
import com.sheepguard.app.data.ConnectionMode
import com.sheepguard.app.data.FlockHistoryEntry
import com.sheepguard.app.data.GateJobStatus
import com.sheepguard.app.data.GuardEvent
import com.sheepguard.app.data.NormPoint
import com.sheepguard.app.data.OnDemandCountResult
import com.sheepguard.app.data.PendingGateVideo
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
import java.io.File

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences("sheep_guard_prefs", Context.MODE_PRIVATE)
    private val client = ServerClient()
    private val onDeviceDetector = OnDeviceDetector(application)

    private val _useOnDeviceGate = MutableStateFlow(prefs.getBoolean("use_on_device_gate", true))
    val useOnDeviceGate: StateFlow<Boolean> = _useOnDeviceGate.asStateFlow()

    private val _watchdogActive = MutableStateFlow(false)
    val watchdogActive: StateFlow<Boolean> = _watchdogActive.asStateFlow()

    private val _watchdogPersonCount = MutableStateFlow(0)
    val watchdogPersonCount: StateFlow<Int> = _watchdogPersonCount.asStateFlow()

    private val _watchdogLastUploadAt = MutableStateFlow("")
    val watchdogLastUploadAt: StateFlow<String> = _watchdogLastUploadAt.asStateFlow()

    private var watchdogConsecutive = 0
    private var watchdogLastSentMs = 0L
    private var watchdogInFlight = false

    private val defaultLocalUrl = if (
        Build.FINGERPRINT.contains("generic", ignoreCase = true) ||
        Build.MODEL.contains("Emulator", ignoreCase = true) ||
        Build.MODEL.contains("Android SDK", ignoreCase = true) ||
        Build.HARDWARE.contains("ranchu", ignoreCase = true) ||
        Build.HARDWARE.contains("goldfish", ignoreCase = true)
    ) {
        "http://10.0.2.2:8000"
    } else {
        "http://192.168.8.103:8000"
    }

    private val _localUrl = MutableStateFlow(
        prefs.getString("local_url", defaultLocalUrl).takeUnless { it.isNullOrBlank() } ?: defaultLocalUrl
    )
    val localUrl: StateFlow<String> = _localUrl.asStateFlow()

    private val _remoteUrl = MutableStateFlow(
        prefs.getString("remote_url", DEFAULT_RENDER_URL).takeUnless { it.isNullOrBlank() } ?: DEFAULT_RENDER_URL
    )
    val remoteUrl: StateFlow<String> = _remoteUrl.asStateFlow()

    private val _countingOnDemand = MutableStateFlow(false)
    val countingOnDemand: StateFlow<Boolean> = _countingOnDemand.asStateFlow()

    private val _selectedCamId = MutableStateFlow("cam_1")
    val selectedCamId: StateFlow<String> = _selectedCamId.asStateFlow()

    private val _lastPhotoCountResult = MutableStateFlow<OnDemandCountResult?>(null)
    val lastPhotoCountResult: StateFlow<OnDemandCountResult?> = _lastPhotoCountResult.asStateFlow()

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

    private val _cameraPresets = MutableStateFlow<List<CameraPreset>>(emptyList())
    val cameraPresets: StateFlow<List<CameraPreset>> = _cameraPresets.asStateFlow()

    private val _cameraTestResult = MutableStateFlow<CameraTestResult?>(null)
    val cameraTestResult: StateFlow<CameraTestResult?> = _cameraTestResult.asStateFlow()

    private val _testingCamera = MutableStateFlow(false)
    val testingCamera: StateFlow<Boolean> = _testingCamera.asStateFlow()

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

    private val _themeMode = MutableStateFlow(
        runCatching { AppThemeMode.valueOf(prefs.getString("theme_mode", "AUTO") ?: "AUTO") }
            .getOrDefault(AppThemeMode.AUTO)
    )
    val themeMode: StateFlow<AppThemeMode> = _themeMode.asStateFlow()

    private val _flockTarget = MutableStateFlow(prefs.getInt("flock_target", 0))
    val flockTarget: StateFlow<Int> = _flockTarget.asStateFlow()

    private val _flockHistory = MutableStateFlow(loadHistoryFromPrefs())
    val flockHistory: StateFlow<List<FlockHistoryEntry>> = _flockHistory.asStateFlow()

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

    private var webSocket: WebSocket? = null
    private var streamJob: Job? = null
    private var reconnectJob: Job? = null
    private var autoRefreshJob: Job? = null
    private var recTimerJob: Job? = null
    private var gateJobPoll: Job? = null
    private var replayStreamJob: Job? = null

    init {
        createNotificationChannel()
        reconnect()
        startAutoRefreshLoop()
    }

    fun activeBaseUrl(): String {
        val chosen = if (_mode.value == ConnectionMode.REMOTE) _remoteUrl.value else _localUrl.value
        return chosen.ifBlank { _localUrl.value }
    }

    fun saveConnection(local: String, remote: String, newMode: ConnectionMode) {
        _localUrl.value = local.trim().ifBlank { defaultLocalUrl }
        _remoteUrl.value = remote.trim().ifBlank { DEFAULT_RENDER_URL }
        _mode.value = newMode
        prefs.edit()
            .putString("local_url", _localUrl.value)
            .putString("remote_url", _remoteUrl.value)
            .putString("mode", newMode.name)
            .apply()
        reconnect()
    }

    fun switchMode(newMode: ConnectionMode) {
        if (newMode == ConnectionMode.REMOTE && _remoteUrl.value.isBlank()) {
            _toastMessage.value = "أدخل رابط الإنترنت (VPS / Tunnel) أولاً من تبويب الكاميرات والإعدادات"
            return
        }
        _mode.value = newMode
        prefs.edit().putString("mode", newMode.name).apply()
        reconnect()
    }

    fun reconnect() {
        reconnectJob?.cancel()
        webSocket?.close(1000, "reconnecting")
        webSocket = null
        _connected.value = false
        val base = activeBaseUrl()
        if (base.isBlank()) return

        viewModelScope.launch(Dispatchers.IO) {
            try {
                client.fetchStatus(base)?.let { st ->
                    val resolved = syncOrRestoreCameras(base, st)
                    _status.value = resolved
                    _connected.value = true
                    markSyncedNow()
                }
                _events.value = client.fetchEvents(base)
                _cameraPresets.value = client.fetchCameraPresets(base)
            } catch (_: Exception) {
            }

            webSocket = client.connectWebSocket(
                baseUrl = base,
                onStatus = { s ->
                    _status.value = s
                    markSyncedNow()
                },
                onThiefAlert = { msg, _ ->
                    showThiefNotification(msg)
                    refreshEvents()
                },
                onConnectionChanged = { ok ->
                    _connected.value = ok
                    if (ok) markSyncedNow() else scheduleReconnect()
                }
            )
        }
    }

    private fun markSyncedNow() {
        val fmt = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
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
                    _status.value = st
                    _connected.value = true
                    markSyncedNow()
                }
                _events.value = client.fetchEvents(base)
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
                                _status.value = st
                                _connected.value = true
                                markSyncedNow()
                            }
                            _events.value = client.fetchEvents(base)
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
            delay(3000)
            if (!_connected.value) {
                reconnect()
            }
        }
    }

    fun toggleArmed() {
        val target = !_status.value.armed
        val base = activeBaseUrl()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (client.setArmed(base, target)) {
                    _status.value = _status.value.copy(armed = target)
                    refreshEvents()
                }
            } catch (e: Exception) {
                _toastMessage.value = "فشل الاتصال بالسيرفر: ${e.message}"
            }
        }
    }

    fun setCountingMode(
        detectorBackend: String? = null,
        denseFlockMode: Boolean? = null,
        pointMode: Boolean? = null,
        roiYMin: Double? = null
    ) {
        val base = activeBaseUrl()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                client.updateMode(base, detectorBackend, denseFlockMode, pointMode, roiYMin)?.let {
                    _status.value = it
                }
            } catch (e: Exception) {
                _toastMessage.value = "تعذّر تحديث الوضع: ${e.message}"
            }
        }
    }

    fun resetCounts() {
        val base = activeBaseUrl()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (client.resetCounts(base)) {
                    _toastMessage.value = "تم تصفير عدّاد البوابة"
                }
            } catch (e: Exception) {
                _toastMessage.value = "خطأ: ${e.message}"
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
        cameraId: String = ""
    ) {
        val base = activeBaseUrl()
        _testingCamera.value = true
        _cameraTestResult.value = null
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val res = client.buildAndTestCamera(
                    base, brand, ip, port, username, password, channel, quality,
                    applyImmediately, role, cameraName, createNew, cameraId
                )
                _cameraTestResult.value = res
                if (res.ok && applyImmediately) {
                    client.fetchStatus(base)?.let { st ->
                        _status.value = st
                        cacheCamerasIfConfigured(base, st)
                    }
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
        val base = activeBaseUrl()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (client.setCameraArmed(base, camId, armed)) {
                    client.fetchStatus(base)?.let { st ->
                        _status.value = st
                        cacheCamerasIfConfigured(base, st)
                    }
                    refreshEvents()
                    _toastMessage.value = if (armed) "تم تفعيل حراسة الكاميرا" else "تم إيقاف حراسة الكاميرا"
                }
            } catch (e: Exception) {
                _toastMessage.value = "خطأ: ${e.message}"
            }
        }
    }

    fun setCameraCountingMode(camId: String, denseFlockMode: Boolean? = null, pointMode: Boolean? = null) {
        val base = activeBaseUrl()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (client.updateCameraMode(base, camId, denseFlockMode, pointMode)) {
                    client.fetchStatus(base)?.let { st ->
                        _status.value = st
                        cacheCamerasIfConfigured(base, st)
                    }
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
                    client.fetchStatus(base)?.let { _status.value = it }
                    _toastMessage.value = "تم تصفير عدّاد الكاميرا"
                }
            } catch (e: Exception) {
                _toastMessage.value = "خطأ: ${e.message}"
            }
        }
    }

    fun saveCameraZones(camId: String, gateStart: NormPoint?, gateEnd: NormPoint?, roiPolygon: List<NormPoint>) {
        val base = activeBaseUrl()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val ok = client.saveCameraZones(base, camId, gateStart, gateEnd, roiPolygon)
                if (ok) {
                    client.fetchStatus(base)?.let { st ->
                        _status.value = st
                        cacheCamerasIfConfigured(base, st)
                    }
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

    fun countImageFromPhoneUri(uri: Uri, useSahi: Boolean = true, camId: String? = "cam_1") {
        val base = activeBaseUrl()
        if (base.isBlank()) return
        _countingOnDemand.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val pair = readUriBytesAndName(uri)
                if (pair == null) {
                    _toastMessage.value = "تعذّر قراءة الصورة من الهاتف"
                    return@launch
                }
                val res = client.countUploadedImage(base, pair.first, pair.second, useSahi, camId)
                _lastPhotoCountResult.value = res
                if (res.ok) {
                    appendHistoryEntry(
                        count = res.count,
                        sourceKind = "photo",
                        label = "صورة من الهاتف"
                    )
                    client.fetchStatus(base)?.let { _status.value = it }
                    refreshEvents()
                    _toastMessage.value = "تم عدّ ${res.count} خروف من الصورة بنجاح"
                } else {
                    _toastMessage.value = "تعذّر العدّ: ${res.message}"
                }
            } catch (e: Exception) {
                _toastMessage.value = "خطأ في عدّ الصورة: ${e.message}"
            } finally {
                _countingOnDemand.value = false
            }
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
                    client.fetchStatus(base)?.let { _status.value = it }
                    _toastMessage.value = "تم رفع وتشغيل الملف على الكاميرا"
                } else {
                    _toastMessage.value = "فشل رفع الملف"
                }
            } catch (e: Exception) {
                _toastMessage.value = "خطأ: ${e.message}"
            }
        }
    }

    fun triggerOnDemandCount(camId: String? = null, useSahi: Boolean = true) {
        val base = activeBaseUrl()
        if (base.isBlank()) return
        _countingOnDemand.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val res = client.triggerOnDemandCount(base, camId, useSahi)
                _toastMessage.value = if (res.ok) {
                    appendHistoryEntry(
                        count = res.count,
                        sourceKind = "live",
                        label = "لقطة الكاميرا"
                    )
                    client.fetchStatus(base)?.let { _status.value = it }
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

    fun setCameraRole(camId: String, role: String) {
        val base = activeBaseUrl()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (client.updateCameraRole(base, camId, role)) {
                    client.fetchStatus(base)?.let { st ->
                        _status.value = st
                        cacheCamerasIfConfigured(base, st)
                    }
                    _toastMessage.value = "تم تحديث دور الكاميرا"
                }
            } catch (e: Exception) {
                _toastMessage.value = "خطأ: ${e.message}"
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
        _gateRecordingActive.value = false
        recTimerJob?.cancel()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val job = client.stopCameraRecording(base, targetCam)
                if (job == null || job.jobId.isBlank()) {
                    _toastMessage.value = "تعذّر إنهاء التسجيل أو الفيديو قصير جداً"
                    return@launch
                }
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
                    if (bmp.width > 0 && bmp.height > 0) {
                        ratio = (bmp.width.toFloat() / bmp.height.toFloat()).coerceIn(0.45f, 2.2f)
                    }
                }
            } catch (_: Exception) {
            } finally {
                try {
                    retriever.release()
                } catch (_: Exception) {
                }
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
                    if (_pendingGateVideo.value?.uri == current.uri) {
                        _pendingGateVideo.value = _pendingGateVideo.value?.copy(preview = scaled)
                    }
                }
            } catch (_: Exception) {
            } finally {
                try {
                    retriever.release()
                } catch (_: Exception) {
                }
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

    private fun runOnDeviceGateCount(
        uri: Uri,
        gateStart: NormPoint,
        gateEnd: NormPoint,
        inDirection: String,
        oneWay: Boolean,
        highAccuracy: Boolean
    ) {
        gateJobPoll?.cancel()
        viewModelScope.launch(Dispatchers.IO) {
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
                onProgress = { done, total, sIn, sOut, elapsed ->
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
                bindCamera = false,
                highAccuracy = highAccuracy,
                onDevice = true,
                localReplayDir = res.replayDir.absolutePath,
                replayReady = res.replayDir.listFiles()?.isNotEmpty() == true,
                message = "تم الحساب على الهاتف (${res.elapsedSec} ث): دخل ${res.netEntered} خروف"
            )
            _activeGateJob.value = doneJob
            _status.value = _status.value.copy(
                liveSheep = res.netEntered,
                sheepIn = res.sheepIn,
                sheepOut = res.sheepOut,
                barnBalance = res.netEntered
            )
            appendHistoryEntry(
                count = res.netEntered,
                sheepIn = res.sheepIn,
                sheepOut = res.sheepOut,
                sourceKind = "video",
                label = "عدّ مباشر على الهاتف (${res.elapsedSec}ث)"
            )
            showGateDoneNotification(doneJob.message)
            _toastMessage.value = doneJob.message
            if (doneJob.replayReady) {
                openGateReplay(doneJob)
            }
        }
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
        if (base.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                _activeGateJob.value = GateJobStatus(
                    jobId = "uploading",
                    status = "running",
                    progress = 5,
                    bindCamera = !camId.isNullOrBlank(),
                    message = "جاري رفع الفيديو لعدّ الداخلين..."
                )
                val pair = readUriBytesAndName(uri)
                if (pair == null) {
                    _activeGateJob.value = null
                    _toastMessage.value = "تعذّر قراءة ملف الفيديو"
                    return@launch
                }
                val job = client.uploadGateVideo(
                    baseUrl = base,
                    videoBytes = pair.first,
                    fileName = pair.second,
                    gateStart = gateStart,
                    gateEnd = gateEnd,
                    inDirection = inDirection,
                    oneWay = oneWay,
                    highAccuracy = highAccuracy,
                    camId = camId
                )
                if (job == null || job.jobId.isBlank()) {
                    _activeGateJob.value = null
                    _toastMessage.value = "فشل إرسال الفيديو للعدّ"
                    return@launch
                }
                _activeGateJob.value = job
                pollGateJob(job.jobId)
            } catch (e: Exception) {
                _activeGateJob.value = null
                _toastMessage.value = "خطأ أثناء رفع الفيديو: ${e.message}"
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
                            _status.value = it
                            markSyncedNow()
                        }
                        refreshEvents()
                        _toastMessage.value = cur.message
                        if (cur.status == "done") {
                            appendHistoryEntry(
                                count = cur.netEntered,
                                sheepIn = cur.sheepIn,
                                sheepOut = cur.sheepOut,
                                sourceKind = "video",
                                label = "فيديو الدخول (${cur.jobId.takeLast(4)})"
                            )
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
                    val bmp = android.graphics.BitmapFactory.decodeFile(f.absolutePath)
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
                    client.fetchStatus(base)?.let {
                        _status.value = it
                        cacheCamerasIfConfigured(base, it)
                    }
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
                    client.fetchStatus(base)?.let {
                        _status.value = it
                        cacheCamerasIfConfigured(base, it)
                    }
                    _toastMessage.value = if (enabled) "تم تفعيل الدخول باتجاه واحد فقط" else "تم تفعيل احتساب الداخل والخارج"
                }
            } catch (e: Exception) {
                _toastMessage.value = "خطأ: ${e.message}"
            }
        }
    }

    private fun cacheCamerasIfConfigured(base: String, st: com.sheepguard.app.data.ServerStatus) {
        val hasConfigured = st.cameras.any { it.videoSource.isNotBlank() } || st.videoSource.isNotBlank()
        if (!hasConfigured) return
        val raw = client.fetchConfigRaw(base) ?: return
        prefs.edit().putString("cached_config_${_mode.value.name}", raw).apply()
    }

    private fun syncOrRestoreCameras(
        base: String,
        st: com.sheepguard.app.data.ServerStatus
    ): com.sheepguard.app.data.ServerStatus {
        val serverHasSource = st.cameras.any { it.videoSource.isNotBlank() } || st.videoSource.isNotBlank()
        val key = "cached_config_${_mode.value.name}"
        if (serverHasSource) {
            client.fetchConfigRaw(base)?.let { raw ->
                prefs.edit().putString(key, raw).apply()
            }
            return st
        }
        val cached = prefs.getString(key, null)
        if (!cached.isNullOrBlank()) {
            if (client.restoreCamerasFromCachedConfig(base, cached)) {
                return client.fetchStatus(base) ?: st
            }
        }
        return st
    }

    fun deleteCamera(camId: String) {
        val base = activeBaseUrl()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (client.deleteCamera(base, camId)) {
                    client.fetchStatus(base)?.let { st ->
                        _status.value = st
                        cacheCamerasIfConfigured(base, st)
                    }
                    _toastMessage.value = "تم حذف الكاميرا"
                }
            } catch (e: Exception) {
                _toastMessage.value = "تعذّر الحذف: ${e.message}"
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
                    client.fetchStatus(base)?.let { st ->
                        _status.value = st
                        cacheCamerasIfConfigured(base, st)
                    }
                }
                _toastMessage.value = if (ok) "تم تحديث مصدر الكاميرا وحفظه" else "فشل تحديث الإعدادات"
            } catch (e: Exception) {
                _toastMessage.value = "خطأ: ${e.message}"
            }
        }
    }

    fun refreshEvents() {
        val base = activeBaseUrl()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                _events.value = client.fetchEvents(base)
            } catch (_: Exception) {
            }
        }
    }

    suspend fun loadSnapshot(filename: String): Bitmap? {
        return kotlinx.coroutines.withContext(Dispatchers.IO) {
            try {
                client.fetchSnapshot(activeBaseUrl(), filename)
            } catch (_: Exception) {
                null
            }
        }
    }

    fun startLiveStream() {
        if (streamJob?.isActive == true) return
        val base = activeBaseUrl()
        val camId = _selectedCamId.value
        _streamError.value = null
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

    fun setWatchdogActive(enabled: Boolean) {
        _watchdogActive.value = enabled
        watchdogConsecutive = 0
        if (!enabled) _watchdogPersonCount.value = 0
    }

    fun analyzeWatchdogBitmap(bmp: Bitmap) {
        if (!_watchdogActive.value || watchdogInFlight) return
        watchdogInFlight = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val dets = onDeviceDetector.detect(
                    bitmap = bmp,
                    sheepConf = 0.25f,
                    personConf = 0.42f,
                    iouThreshold = 0.55f,
                    targetClasses = intArrayOf(0)
                )
                val count = dets.size
                _watchdogPersonCount.value = count
                if (count > 0) {
                    watchdogConsecutive += 1
                    val nowMs = System.currentTimeMillis()
                    if (watchdogConsecutive >= 2 && (nowMs - watchdogLastSentMs) >= 15_000L) {
                        watchdogLastSentMs = nowMs
                        val mutable = bmp.copy(Bitmap.Config.ARGB_8888, true)
                        val canvas = android.graphics.Canvas(mutable)
                        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                            color = android.graphics.Color.RED
                            strokeWidth = 5f
                            style = android.graphics.Paint.Style.STROKE
                        }
                        dets.forEach { d ->
                            canvas.drawRect(d.left, d.top, d.right, d.bottom, paint)
                        }
                        val bos = java.io.ByteArrayOutputStream()
                        mutable.compress(Bitmap.CompressFormat.JPEG, 82, bos)
                        mutable.recycle()

                        val ok = runCatching {
                            client.pushEdgeIntruderAlert(
                                baseUrl = activeBaseUrl(),
                                jpegBytes = bos.toByteArray(),
                                cameraName = "هاتف الحراسة",
                                intruderCount = count
                            )
                        }.getOrDefault(false)
                        if (ok) {
                            val fmt = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
                            _watchdogLastUploadAt.value = fmt.format(java.util.Date())
                            refreshEvents()
                        }
                    }
                } else {
                    watchdogConsecutive = 0
                }
            } catch (_: Exception) {
            } finally {
                watchdogInFlight = false
            }
        }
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
                        label = o.optString("label", "")
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun appendHistoryEntry(
        count: Int,
        sheepIn: Int = 0,
        sheepOut: Int = 0,
        sourceKind: String,
        label: String
    ) {
        val entry = FlockHistoryEntry(
            id = "${System.currentTimeMillis()}",
            timestampMs = System.currentTimeMillis(),
            count = count,
            sheepIn = sheepIn,
            sheepOut = sheepOut,
            targetFlock = _flockTarget.value,
            sourceKind = sourceKind,
            label = label
        )
        val updated = (listOf(entry) + _flockHistory.value).take(20)
        _flockHistory.value = updated
        val arr = JSONArray()
        updated.forEach { item ->
            arr.put(
                JSONObject()
                    .put("id", item.id)
                    .put("ts", item.timestampMs)
                    .put("count", item.count)
                    .put("in", item.sheepIn)
                    .put("out", item.sheepOut)
                    .put("target", item.targetFlock)
                    .put("kind", item.sourceKind)
                    .put("label", item.label)
            )
        }
        prefs.edit().putString("flock_history", arr.toString()).apply()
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
                    val lastFrame = File(job.localReplayDir).listFiles { f -> f.name.endsWith(".jpg") }
                        ?.maxByOrNull { it.name }
                    val bmp = lastFrame?.let { android.graphics.BitmapFactory.decodeFile(it.absolutePath) }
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
                    _toastMessage.value = "تم حفظ الفيديو: ${out.name}"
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
                        _toastMessage.value = "تم حفظ اللقطة في الصور"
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

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getApplication<Application>().getSystemService(NotificationManager::class.java)
            val sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val channel = NotificationChannel(
                CHANNEL_ID,
                "إنذارات كشف السارق",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "تنبيهات فورية عند اكتشاف شخص داخل الحظيرة"
                enableVibration(true)
                setSound(sound, null)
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
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(ctx).notify(System.currentTimeMillis().toInt(), notif)
    }

    override fun onCleared() {
        stopLiveStream()
        onDeviceDetector.close()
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

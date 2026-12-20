package com.sheepguard.app.data

data class NormPoint(
    val x: Float,
    val y: Float
)

data class GateJobStatus(
    val jobId: String,
    val status: String = "idle",
    val progress: Int = 0,
    val sheepIn: Int = 0,
    val sheepOut: Int = 0,
    val netEntered: Int = 0,
    val elapsedSec: Double = 0.0,
    val bindCamera: Boolean = false,
    val snapshotFilename: String? = null,
    val replayReady: Boolean = false,
    val message: String = ""
)

data class CameraInfo(
    val id: String,
    val name: String,
    val role: String = "both",
    val status: String = "idle",
    val videoSource: String = "",
    val armed: Boolean = true,
    val pointMode: Boolean = true,
    val denseFlockMode: Boolean = false,
    val liveSheep: Int = 0,
    val sheepIn: Int = 0,
    val sheepOut: Int = 0,
    val intruderActive: Boolean = false,
    val recordingActive: Boolean = false,
    val recordingElapsedSec: Double = 0.0,
    val gateInDirection: String = "left_to_right",
    val gateOneWay: Boolean = false
)

data class OnDemandCountResult(
    val ok: Boolean,
    val count: Int = 0,
    val inferenceMs: Double = 0.0,
    val source: String = "",
    val model: String = "",
    val message: String = ""
)

data class ServerStatus(
    val status: String = "disconnected",
    val modelReady: Boolean = false,
    val modalConfigured: Boolean = false,
    val detectorBackend: String = "gpu_rtdetr",
    val denseFlockMode: Boolean = false,
    val pointMode: Boolean = true,
    val roiYMin: Double = 0.0,
    val videoSource: String = "",
    val armed: Boolean = true,
    val liveSheep: Int = 0,
    val sheepIn: Int = 0,
    val sheepOut: Int = 0,
    val barnBalance: Int = 0,
    val intruderActive: Boolean = false,
    val motionDetected: Boolean = false,
    val lastInferenceMs: Double = 0.0,
    val aiFramesProcessed: Int = 0,
    val aiFramesSkipped: Int = 0,
    val recordingActive: Boolean = false,
    val recordingElapsedSec: Double = 0.0,
    val gateInDirection: String = "left_to_right",
    val gateOneWay: Boolean = false,
    val activeGateJob: GateJobStatus? = null,
    val cameras: List<CameraInfo> = emptyList()
)

data class GuardEvent(
    val id: Long,
    val createdAt: Double,
    val eventType: String,
    val message: String,
    val snapshotFilename: String?
)

data class CameraPreset(
    val id: String,
    val name: String,
    val defaultPort: Int,
    val defaultUser: String,
    val needsChannel: Boolean,
    val guideAr: String
)

data class CameraTestResult(
    val ok: Boolean,
    val url: String,
    val message: String
)

enum class ConnectionMode {
    LOCAL,
    REMOTE
}

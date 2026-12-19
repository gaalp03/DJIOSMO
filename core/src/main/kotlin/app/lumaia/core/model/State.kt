package app.lumaia.core.model

import kotlinx.serialization.Serializable

/**
 * Complete observable state of the camera system. Broadcast to every authenticated client
 * a few times per second (fast-changing values travel separately in [Telemetry]).
 */
@Serializable
data class SystemState(
    val app: AppInfo = AppInfo(),
    val camera: CameraState = CameraState(),
    val recording: RecordingState = RecordingState(),
    val audio: AudioState = AudioState(),
    val stream: StreamState = StreamState(),
    val gimbal: GimbalState = GimbalState(),
    val tracking: TrackingState = TrackingState(),
    val device: DeviceState = DeviceState(),
    val network: NetworkState = NetworkState(),
    val features: List<FeatureStatus> = emptyList(),
)

@Serializable
data class AppInfo(
    val name: String = "Lumaia Remote",
    val version: String = "1.0.0",
    val deviceModel: String = "",
    val androidVersion: String = "",
)

/** Implementation status of a feature, so every UI can show the honest truth. */
@Serializable
data class FeatureStatus(
    val id: String,
    /** implemented | experimental | unsupported | unavailable | not_implemented */
    val status: String,
    val note: String? = null,
)

@Serializable
data class LensInfo(
    val id: String,
    /** back | front | external */
    val facing: String,
    /** wide | ultrawide | tele | front | unknown */
    val kind: String,
    val focalLengthMm: Float? = null,
    val horizontalFovDeg: Float? = null,
    val logicalMultiCamera: Boolean = false,
    val hardwareLevel: String = "",
)

@Serializable
data class SizeDto(val width: Int, val height: Int)

@Serializable
data class LensCapabilities(
    val lensId: String,
    val zoomMin: Float = 1f,
    val zoomMax: Float = 1f,
    /** Zoom ratios that switch to another real lens of this (logical) camera, e.g. 0.5, 1, 3. */
    val lensStops: List<Float> = listOf(1f),
    val fpsOptions: List<Int> = listOf(30),
    val recordSizes: List<SizeDto> = emptyList(),
    /** fps values that the device advertises for each record size (key = "WxH") */
    val recordFps: Map<String, List<Int>> = emptyMap(),
    val isoMin: Int? = null,
    val isoMax: Int? = null,
    val exposureMinNs: Long? = null,
    val exposureMaxNs: Long? = null,
    val evMin: Int = 0,
    val evMax: Int = 0,
    val evStep: Float = 0f,
    val manualSensor: Boolean = false,
    val manualFocus: Boolean = false,
    val minFocusDistance: Float = 0f,
    val tapToFocus: Boolean = false,
    val awbModes: List<String> = listOf("auto"),
    val manualWhiteBalance: Boolean = false,
    val stabilizationModes: List<String> = listOf("off"),
    val ois: Boolean = false,
    val hdrProfiles: List<String> = emptyList(),
    val hevc: Boolean = false,
    val freeformCrop: Boolean = false,
    val flash: Boolean = false,
    val aeLock: Boolean = false,
    val awbLock: Boolean = false,
    val horizontalFovDeg: Float = 66f,
)

@Serializable
data class CameraState(
    val active: Boolean = false,
    val error: String? = null,
    val lenses: List<LensInfo> = emptyList(),
    val lensId: String? = null,
    val caps: LensCapabilities? = null,
    val zoom: Float = 1f,
    val fps: Int = 30,
    val recordWidth: Int = 1920,
    val recordHeight: Int = 1080,
    val codec: String = "h264",
    val recordBitrateMbps: Int = 20,
    /** auto | locked | manual */
    val focusMode: String = "auto",
    val manualFocus: Float = 0f,
    val focusDistance: Float? = null,
    val afState: String? = null,
    /** auto | manual */
    val exposureMode: String = "auto",
    val evIndex: Int = 0,
    val aeLocked: Boolean = false,
    val iso: Int? = null,
    val exposureNs: Long? = null,
    val manualIso: Int? = null,
    val manualExposureNs: Long? = null,
    val wbMode: String = "auto",
    val wbKelvin: Int = 5500,
    val awbLocked: Boolean = false,
    val stabilization: String = "off",
    val ois: Boolean = true,
    val hdr: String = "off",
    val torch: Boolean = false,
    /** Digital pan/tilt/zoom applied to the live stream only (not the recording). */
    val eptz: EptzState = EptzState(),
    /** What the last camera scan found (shown when a lens is missing, e.g. no back camera). */
    val scan: CameraScanDto = CameraScanDto(),
)

@Serializable
data class CameraScanDto(
    /** Camera ids Android listed (CameraManager.cameraIdList). */
    val listedIds: List<String> = emptyList(),
    /** id -> why it could not be read (it is left out of [CameraState.lenses]). */
    val failed: Map<String, String> = emptyMap(),
    /** False when no back-facing camera is usable: 4K and the main lenses are then not available. */
    val backAvailable: Boolean = true,
    val scans: Int = 0,
    val lastScanEpochMs: Long = 0,
    /** The open lens is a stand-in because the usual (back) one was missing at start. */
    val fallback: Boolean = false,
)

@Serializable
data class EptzState(val enabled: Boolean = false, val x: Float = 0f, val y: Float = 0f, val zoom: Float = 1f)

@Serializable
data class RecordingState(
    val recording: Boolean = false,
    val startedAtEpochMs: Long? = null,
    val durationMs: Long = 0,
    val fileName: String? = null,
    val bytesWritten: Long = 0,
    val lastFile: String? = null,
    val lastError: String? = null,
    val photoCount: Int = 0,
)

@Serializable
data class AudioInputInfo(val id: Int, val label: String, val type: String)

@Serializable
data class AudioState(
    val inputs: List<AudioInputInfo> = emptyList(),
    val selectedInputId: Int? = null,
    /** camcorder | mic | unprocessed */
    val source: String = "camcorder",
    val channels: Int = 2,
    val sampleRate: Int = 48000,
    val streamAudio: Boolean = true,
    val running: Boolean = false,
    val error: String? = null,
)

@Serializable
data class StreamSessionStats(
    val clientId: String,
    val clientName: String = "",
    val role: String = "viewer",
    val profile: String = "balanced",
    val state: String = "new",
    val width: Int = 0,
    val height: Int = 0,
    val fps: Float = 0f,
    val bitrateKbps: Int = 0,
    val targetKbps: Int = 0,
    val rttMs: Int? = null,
    val lossPct: Float = 0f,
    val jitterMs: Float? = null,
    val qualityLimitation: String? = null,
    /** good | fair | poor */
    val quality: String = "good",
    val codec: String? = null,
)

@Serializable
data class StreamState(
    val available: Boolean = false,
    val defaultProfile: String = "balanced",
    val maxBitrateKbps: Int = 8000,
    val maxSessions: Int = 4,
    val sessions: List<StreamSessionStats> = emptyList(),
    val error: String? = null,
)

@Serializable
data class GimbalCaps(
    val speed: Boolean = false,
    val absolute: Boolean = false,
    val relative: Boolean = false,
    val attitudeFeedback: Boolean = false,
    val recenter: Boolean = false,
    val orientationSwitch: Boolean = false,
    val horizonAdjust: Boolean = false,
)

@Serializable
data class PoseDto(val yaw: Float, val pitch: Float, val roll: Float = 0f)

@Serializable
data class PresetDto(val slot: Int, val name: String, val pose: PoseDto, val transitionMs: Int = 3000)

@Serializable
data class SequenceStepDto(val slot: Int, val durationMs: Int = 3000, val holdMs: Int = 0)

@Serializable
data class SequenceDto(val id: String, val name: String, val steps: List<SequenceStepDto>, val loop: Boolean = false)

@Serializable
data class MotionConfigDto(
    val maxSpeedDps: Float = 30f,
    val sensitivity: Float = 1f,
    val expo: Float = 0.35f,
    val deadzone: Float = 0.08f,
    val invertX: Boolean = false,
    val invertY: Boolean = false,
    val accelDps2: Float = 60f,
    val decelDps2: Float = 140f,
    val yawMin: Float = -150f,
    val yawMax: Float = 150f,
    val pitchMin: Float = -60f,
    val pitchMax: Float = 60f,
    val trackingMaxSpeedDps: Float = 25f,
    val speedScale: Float = 1f,
)

@Serializable
data class GimbalState(
    val driverId: String = "none",
    val driverName: String = "",
    val experimental: Boolean = false,
    /** unavailable | disconnected | scanning | connecting | connected | fault */
    val link: String = "unavailable",
    val deviceName: String? = null,
    val armed: Boolean = false,
    /** idle | manual | tracking | move | sequence | panorama | estop | fault */
    val mode: String = "idle",
    val estop: Boolean = false,
    val yaw: Float = 0f,
    val pitch: Float = 0f,
    val roll: Float = 0f,
    /** phone_imu (phone rotation sensor) | feedback (gimbal attitude) | estimated | none */
    val positionSource: String = "none",
    /** The phone has a rotation sensor usable as position feedback. */
    val imuAvailable: Boolean = false,
    /** A middle direction was set (explicitly or at arming). */
    val homeSet: Boolean = false,
    val calibration: GimbalCalibrationDto = GimbalCalibrationDto(),
    /** How the last automatic move ended: reached | settle_timeout | feedback_lost | stopped */
    val lastMove: String? = null,
    val lastMoveErrorDeg: Float? = null,
    val battery: Int? = null,
    val charging: Boolean? = null,
    /** Estimated minutes left from the measured drain rate of the reported level (null = not enough data). */
    val batteryMinutesLeft: Int? = null,
    val fault: String? = null,
    val message: String? = null,
    val caps: GimbalCaps = GimbalCaps(),
    val presets: List<PresetDto> = emptyList(),
    val sequences: List<SequenceDto> = emptyList(),
    val config: MotionConfigDto = MotionConfigDto(),
)

/** Automatic axis calibration: progress and the measured result. */
@Serializable
data class GimbalCalibrationDto(
    /** none | running | done | failed */
    val state: String = "none",
    val stage: String? = null,
    val progress: Float = 0f,
    val error: String? = null,
    val errorAxis: String? = null,
    /** A stored calibration is in use. */
    val calibrated: Boolean = false,
    val atEpochMs: Long? = null,
    /** Real speed per commanded speed (1 = as commanded) and direction (+1 / -1) of each axis. */
    val yawScale: Float? = null,
    val yawDir: Int? = null,
    val pitchScale: Float? = null,
    val pitchDir: Int? = null,
    /** null = roll did not respond to speed commands (horizon levelling unavailable). */
    val rollScale: Float? = null,
    val rollDir: Int? = null,
    val latencyMs: Int? = null,
    /** Remaining error after the closed-loop check move at the end of the calibration. */
    val verifyErrorDeg: Float? = null,
)

@Serializable
data class BoxDto(val x: Float, val y: Float, val w: Float, val h: Float)

@Serializable
data class TrackingState(
    val available: Boolean = false,
    val enabled: Boolean = false,
    /** face | person */
    val target: String = "person",
    /** physical (gimbal motors) | digital (stream crop) */
    val actuation: String = "digital",
    /** center | thirds_left | thirds_right */
    val composition: String = "center",
    val sensitivity: Float = 0.5f,
    val locked: Boolean = false,
    /** idle | searching (no subject yet) | locked | lost (looking for the locked subject again) */
    val status: String = "idle",
    val subject: BoxDto? = null,
    val detectorFps: Float = 0f,
    /** Mean detector time per pass, ms (on-device, CPU). */
    val detectMs: Float = 0f,
    val error: String? = null,
    /** Frame-difference motion detection (independent of person tracking). */
    val motionDetect: Boolean = false,
    val motionAutoRecord: Boolean = false,
    val motionLevel: Float = 0f,
    /** Interval photo series; 0 = off. */
    val timelapseIntervalSec: Int = 0,
    val timelapseShots: Int = 0,
)

@Serializable
data class DeviceState(
    val batteryPct: Int? = null,
    val charging: Boolean = false,
    val batteryTempC: Float? = null,
    /** PowerManager thermal status 0 (none) … 6 (shutdown) */
    val thermalStatus: Int = 0,
    val thermalHeadroom: Float? = null,
    val storageFreeBytes: Long? = null,
    val storageTotalBytes: Long? = null,
    val recordMinutesLeft: Int? = null,
    /** Estimated minutes of battery left while discharging (null = not enough data yet). */
    val batteryMinutesLeft: Int? = null,
    /** Estimated minutes until full while charging (Android's own estimate), if available. */
    val batteryMinutesToFull: Int? = null,
    /** "level" (measured drain rate) or "current" (first estimate from current/charge counter). */
    val batteryEstimate: String? = null,
    val screenDimmed: Boolean = false,
)

@Serializable
data class NetworkState(
    val ip: String? = null,
    val port: Int = 8080,
    val interfaces: List<String> = emptyList(),
    val ssid: String? = null,
    val rssiDbm: Int? = null,
    val linkMbps: Int? = null,
    val frequencyMhz: Int? = null,
    val hotspotHint: String? = null,
    val warnings: List<String> = emptyList(),
)

/** Fast telemetry (10–15 Hz). */
@Serializable
data class Telemetry(
    val ts: Long,
    val audioPeakDb: List<Float> = emptyList(),
    val audioRmsDb: List<Float> = emptyList(),
    val captureFps: Float = 0f,
    val zoom: Float = 1f,
    val yaw: Float = 0f,
    val pitch: Float = 0f,
    val gimbalMode: String = "idle",
    val recordingMs: Long = 0,
    val boxes: List<BoxDto> = emptyList(),
    val subject: BoxDto? = null,
)

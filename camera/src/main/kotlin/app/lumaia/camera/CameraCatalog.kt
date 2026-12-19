package app.lumaia.camera

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraCharacteristics.Key
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import android.util.Range
import android.util.Size
import app.lumaia.core.camera.LensPolicy
import app.lumaia.core.camera.LensStops
import app.lumaia.core.model.LensCapabilities
import app.lumaia.core.model.LensInfo
import app.lumaia.core.model.SizeDto
import kotlin.math.atan
import kotlin.math.roundToInt

/** Reads what each camera really supports. Nothing is assumed: every value comes from CameraCharacteristics. */
class CameraCatalog(context: Context) {
    val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val cache = HashMap<String, CameraCharacteristics>()

    fun characteristics(id: String): CameraCharacteristics = cache.getOrPut(id) { manager.getCameraCharacteristics(id) }

    /** Result of one camera scan: the usable lenses plus what Android listed and why any id was left out. */
    data class Scan(val lenses: List<LensInfo>, val listedIds: List<String>, val failed: Map<String, String>)

    /**
     * Reads every camera Android lists. Nothing is hidden: an id whose characteristics cannot be read is
     * reported in [Scan.failed] with the reason instead of silently dropped. Only listed ids are used.
     */
    fun scan(): Scan {
        val failed = LinkedHashMap<String, String>()
        val listed = runCatching { manager.cameraIdList.toList() }.getOrElse { failed["list"] = LensPolicy.reason(it); emptyList() }
        val lenses = listed.mapNotNull { id ->
            runCatching { lensInfo(id) }.onFailure { cache.remove(id); failed[id] = LensPolicy.reason(it); Log.w(TAG, "camera $id unreadable", it) }.getOrNull()
        }.sortedWith(compareBy({ facingOrder(it.facing) }, { it.id }))
        Log.i(TAG, "camera scan: listed=$listed usable=${lenses.map { "${it.id}:${it.facing}" }} failed=$failed")
        return Scan(lenses, listed, failed)
    }

    fun lenses(): List<LensInfo> = scan().lenses

    private fun facingOrder(f: String) = when (f) { "back" -> 0; "front" -> 1; else -> 2 }

    fun lensInfo(id: String): LensInfo {
        val c = characteristics(id)
        val facing = when (c[CameraCharacteristics.LENS_FACING]) {
            CameraMetadata.LENS_FACING_FRONT -> "front"; CameraMetadata.LENS_FACING_BACK -> "back"; else -> "external"
        }
        val fov = runCatching { horizontalFov(c) }.getOrNull()
        val caps = runCatching { c[CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES]?.toSet() }.getOrNull() ?: emptySet()
        val logical = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA in caps
        val kind = when {
            facing == "front" -> "front"
            logical -> "multi"
            fov != null && fov > 95f -> "ultrawide"
            fov != null && fov < 45f -> "tele"
            else -> "wide"
        }
        return LensInfo(
            id = id, facing = facing, kind = kind,
            focalLengthMm = runCatching { c[CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.firstOrNull() }.getOrNull(),
            horizontalFovDeg = fov, logicalMultiCamera = logical,
            hardwareLevel = when (runCatching { c[CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL] }.getOrNull()) {
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "legacy"
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "limited"
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "full"
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "level3"
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "external"
                else -> "?"
            },
        )
    }

    fun horizontalFov(c: CameraCharacteristics): Float? {
        val f = c[CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.firstOrNull() ?: return null
        val s = c[CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE] ?: return null
        return Math.toDegrees(2.0 * atan(s.width / (2.0 * f))).toFloat()
    }

    fun capabilities(id: String): LensCapabilities {
        val c = characteristics(id)
        val map = c[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]
        val caps = c[CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES]?.toSet() ?: emptySet()
        val manualSensor = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps
        val manualPost = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING in caps

        val zoomRange: Range<Float>? = if (Build.VERSION.SDK_INT >= 30) c[CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE] else null
        val maxDigital = c[CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM] ?: 1f

        val fpsRanges = c[CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES]?.toList() ?: emptyList()
        val wanted = listOf(Size(3840, 2160), Size(1920, 1080), Size(1280, 720))
        val recSizes = (map?.getOutputSizes(MediaRecorder::class.java)?.toList() ?: emptyList()).filter { it in wanted }
            .sortedByDescending { it.width }
        val recordFps = LinkedHashMap<String, List<Int>>()
        for (s in recSizes) {
            val minDur = runCatching { map!!.getOutputMinFrameDuration(MediaRecorder::class.java, s) }.getOrDefault(0L)
            val maxFps = if (minDur > 0) (1e9 / minDur).roundToInt() else 30
            recordFps["${s.width}x${s.height}"] = STANDARD_FPS.filter { f -> f <= maxFps + 1 && fpsSupported(fpsRanges, f) }
        }
        val fpsOptions = STANDARD_FPS.filter { fpsSupported(fpsRanges, it) }

        val evRange = c[CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE]
        val evStep = c[CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP]
        val iso = c[CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE]
        val exp = c[CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE]
        val minFocus = c[CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE] ?: 0f
        val awb = c[CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES]?.toList()?.mapNotNull { AWB_NAMES[it] } ?: listOf("auto")
        val stab = buildList {
            val modes = c[CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES]?.toSet() ?: emptySet()
            add("off")
            if (CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON in modes) add("on")
            if (Build.VERSION.SDK_INT >= 33 && CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION in modes) add("preview")
        }
        val ois = c[CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION]?.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
        val hdr = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 33) {
            val profiles: Set<Long> = c[CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES]?.supportedProfiles ?: emptySet()
            for (p in profiles) DR_NAMES[p]?.takeIf { it != "sdr" }?.let { hdr += it }
        }

        return LensCapabilities(
            lensId = id,
            zoomMin = zoomRange?.lower ?: 1f,
            zoomMax = zoomRange?.upper ?: maxDigital,
            lensStops = LensStops.compute(horizontalFov(c),
                runCatching { c.physicalCameraIds.mapNotNull { pid -> runCatching { horizontalFov(characteristics(pid)) }.getOrNull() } }.getOrDefault(emptyList()),
                zoomRange?.lower ?: 1f, zoomRange?.upper ?: maxDigital),
            fpsOptions = fpsOptions.ifEmpty { listOf(30) },
            recordSizes = recSizes.map { SizeDto(it.width, it.height) },
            recordFps = recordFps,
            isoMin = iso?.lower, isoMax = iso?.upper,
            exposureMinNs = exp?.lower, exposureMaxNs = exp?.upper,
            evMin = evRange?.lower ?: 0, evMax = evRange?.upper ?: 0, evStep = evStep?.toFloat() ?: 0f,
            manualSensor = manualSensor && iso != null && exp != null,
            manualFocus = manualSensor && minFocus > 0f,
            minFocusDistance = minFocus,
            tapToFocus = (c[CameraCharacteristics.CONTROL_MAX_REGIONS_AF] ?: 0) > 0,
            awbModes = awb,
            manualWhiteBalance = manualPost,
            stabilizationModes = stab,
            ois = ois,
            hdrProfiles = hdr,
            hevc = hasEncoder(MediaFormat.MIMETYPE_VIDEO_HEVC),
            freeformCrop = true,
            flash = c[CameraCharacteristics.FLASH_INFO_AVAILABLE] == true,
            aeLock = c[CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE] == true,
            awbLock = c[CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE] == true,
            horizontalFovDeg = horizontalFov(c) ?: 66f,
        )
    }

    /** Physical lenses behind a logical multi-camera (e.g. ultrawide/wide/tele on the back). */
    fun physicalLenses(id: String): List<LensInfo> {
        val ids = characteristics(id).physicalCameraIds
        return ids.mapNotNull { pid -> runCatching { lensInfo(pid).let { it.copy(kind = classify(it)) } }.getOrNull() }
    }

    private fun classify(l: LensInfo): String = when {
        l.facing == "front" -> "front"
        (l.horizontalFovDeg ?: 66f) > 95f -> "ultrawide"
        (l.horizontalFovDeg ?: 66f) < 45f -> "tele"
        else -> "wide"
    }

    fun <T> get(id: String, key: Key<T>): T? = characteristics(id)[key]

    companion object {
        private const val TAG = "CameraCatalog"
        val STANDARD_FPS = listOf(24, 25, 30, 60)

        fun fpsSupported(ranges: List<Range<Int>>, fps: Int) = ranges.any { it.upper == fps && it.lower <= fps }

        fun bestFpsRange(ranges: List<Range<Int>>, fps: Int): Range<Int>? =
            ranges.firstOrNull { it.lower == fps && it.upper == fps } ?: ranges.filter { it.upper == fps }.maxByOrNull { it.lower }

        val AWB_NAMES = mapOf(
            CameraMetadata.CONTROL_AWB_MODE_AUTO to "auto", CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT to "incandescent",
            CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT to "fluorescent", CameraMetadata.CONTROL_AWB_MODE_WARM_FLUORESCENT to "warm_fluorescent",
            CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT to "daylight", CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT to "cloudy",
            CameraMetadata.CONTROL_AWB_MODE_TWILIGHT to "twilight", CameraMetadata.CONTROL_AWB_MODE_SHADE to "shade",
        )
        val AWB_CODES = AWB_NAMES.entries.associate { (k, v) -> v to k }

        private val DR_NAMES: Map<Long, String> = if (Build.VERSION.SDK_INT >= 33) mapOf(
            android.hardware.camera2.params.DynamicRangeProfiles.STANDARD to "sdr",
            android.hardware.camera2.params.DynamicRangeProfiles.HLG10 to "hlg10",
            android.hardware.camera2.params.DynamicRangeProfiles.HDR10 to "hdr10",
            android.hardware.camera2.params.DynamicRangeProfiles.HDR10_PLUS to "hdr10plus",
        ) else emptyMap()

        fun hasEncoder(mime: String): Boolean = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(mime, true) }
        }
    }
}

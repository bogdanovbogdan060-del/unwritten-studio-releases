package studio.unwritten.app.device

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaCodecList
import android.media.MediaFormat
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import kotlinx.serialization.Serializable
import studio.unwritten.core.pipeline.ResourceGovernor
import studio.unwritten.core.pipeline.ResourceSnapshot
import studio.unwritten.core.pipeline.ThermalLevel
import java.io.File

@Serializable
data class DeviceProfile(
    val manufacturer: String, val model: String, val device: String, val socManufacturer: String, val socModel: String,
    val androidVersion: String, val sdkInt: Int, val totalRamMb: Long, val cpuCores: Int, val cpuMaxFreqKHz: List<Long>,
    val abis: List<String>, val gpuRenderer: String, val gpuVendor: String, val freeStorageMb: Long, val totalStorageMb: Long,
    val avcEncoders: List<String>, val max1080pEncode: Boolean, val hevcEncoder: Boolean, val vulkanSupported: Boolean,
    val isGalaxyS24Fe: Boolean,
)

/** Detects the actual hardware instead of assuming the Galaxy S24 FE specification. */
object DeviceProfiler {
    fun profile(context: Context): DeviceProfile {
        val am = context.getSystemService(ActivityManager::class.java)!!
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val stat = StatFs(context.filesDir.absolutePath)
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder }
        val avc = codecs.filter { c -> c.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } }
        val (renderer, vendor) = gpuStrings()
        val freqs = (0 until Runtime.getRuntime().availableProcessors()).map { i ->
            runCatching { File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toLong() }.getOrDefault(0L)
        }
        return DeviceProfile(
            Build.MANUFACTURER, Build.MODEL, Build.DEVICE,
            if (Build.VERSION.SDK_INT >= 31) Build.SOC_MANUFACTURER else "unknown",
            if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else Build.HARDWARE,
            Build.VERSION.RELEASE, Build.VERSION.SDK_INT, mi.totalMem / 1_048_576, Runtime.getRuntime().availableProcessors(), freqs,
            Build.SUPPORTED_ABIS.toList(), renderer, vendor, stat.availableBytes / 1_048_576, stat.totalBytes / 1_048_576,
            avc.map { "${it.name}${if (it.isHardwareAccelerated) " (hw)" else ""}" },
            avc.any { runCatching { it.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities.isSizeSupported(1920, 1080) }.getOrDefault(false) },
            codecs.any { c -> c.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, true) } },
            context.packageManager.hasSystemFeature("android.hardware.vulkan.level"),
            // Galaxy S24 FE model numbers SM-S721x
            Build.MODEL.uppercase().startsWith("SM-S721"),
        )
    }

    /** GPU strings via a throwaway EGL context. */
    private fun gpuStrings(): Pair<String, String> = runCatching {
        val dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        EGL14.eglInitialize(dpy, IntArray(2), 0, IntArray(2), 1)
        val cfg = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
        EGL14.eglChooseConfig(dpy, intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE), 0, cfg, 0, 1, n, 0)
        val ctx = EGL14.eglCreateContext(dpy, cfg[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        val surf = EGL14.eglCreatePbufferSurface(dpy, cfg[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(dpy, surf, surf, ctx)
        val r = (GLES20.glGetString(GLES20.GL_RENDERER) ?: "unknown") to (GLES20.glGetString(GLES20.GL_VENDOR) ?: "unknown")
        EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(dpy, surf); EGL14.eglDestroyContext(dpy, ctx); EGL14.eglTerminate(dpy)
        r
    }.getOrDefault("unknown" to "unknown")

    /** Picks LLM context size and threads from measured RAM and cores. */
    fun llmBudget(p: DeviceProfile): Pair<Int, Int> {
        val ctx = when { p.totalRamMb >= 11_000 -> 8192; p.totalRamMb >= 7_000 -> 6144; else -> 4096 }
        // big + mid cores; leave the little cores to the UI and the OS
        val bigCores = p.cpuMaxFreqKHz.sortedDescending().let { f -> if (f.isEmpty() || f.all { it == 0L }) (p.cpuCores / 2).coerceAtLeast(2) else f.count { it >= f.first() * 0.7 } }
        return ctx to bigCores.coerceIn(2, 6)
    }
}

/** Live resource readings for the pipeline's pause/continue decisions. */
class AndroidGovernor(private val context: Context) : ResourceGovernor {
    override fun snapshot(): ResourceSnapshot {
        val am = context.getSystemService(ActivityManager::class.java)!!
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val bat = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = bat?.let { it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / it.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1) } ?: -1
        val plugged = (bat?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val pm = context.getSystemService(PowerManager::class.java)!!
        val thermal = when (pm.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> ThermalLevel.NONE; PowerManager.THERMAL_STATUS_LIGHT -> ThermalLevel.LIGHT
            PowerManager.THERMAL_STATUS_MODERATE -> ThermalLevel.MODERATE; PowerManager.THERMAL_STATUS_SEVERE -> ThermalLevel.SEVERE
            PowerManager.THERMAL_STATUS_CRITICAL -> ThermalLevel.CRITICAL; PowerManager.THERMAL_STATUS_EMERGENCY -> ThermalLevel.EMERGENCY
            else -> ThermalLevel.SHUTDOWN
        }
        return ResourceSnapshot(mi.availMem / 1_048_576, mi.totalMem / 1_048_576, level, plugged, thermal, StatFs(context.filesDir.absolutePath).availableBytes / 1_048_576, mi.lowMemory)
    }

    /** Thermal headroom forecast (0 = cool, 1 = throttling) over the next 10 s, when the platform provides it. */
    fun headroom(): Float? = runCatching { context.getSystemService(PowerManager::class.java)!!.getThermalHeadroom(10).takeIf { !it.isNaN() } }.getOrNull()
}

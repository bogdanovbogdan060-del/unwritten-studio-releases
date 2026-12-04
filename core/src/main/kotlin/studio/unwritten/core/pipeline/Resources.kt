package studio.unwritten.core.pipeline

import kotlinx.serialization.Serializable
import studio.unwritten.core.model.ErrorCodes
import studio.unwritten.core.model.Stage

@Serializable
enum class ThermalLevel { NONE, LIGHT, MODERATE, SEVERE, CRITICAL, EMERGENCY, SHUTDOWN }

@Serializable
data class ResourceSnapshot(
    val availableRamMb: Long, val totalRamMb: Long, val batteryPercent: Int, val charging: Boolean,
    val thermal: ThermalLevel, val freeStorageMb: Long, val lowMemory: Boolean = false,
)

interface ResourceGovernor { fun snapshot(): ResourceSnapshot }

/** Unlimited resources (harness / tests). */
object UnlimitedGovernor : ResourceGovernor {
    override fun snapshot() = ResourceSnapshot(16_000, 16_000, 100, true, ThermalLevel.NONE, 100_000)
}

data class ResourceVerdict(val ok: Boolean, val code: String? = null, val reason: String = "", val fatal: Boolean = false)

/** Decides whether a stage may run now. Heavy stages wait for cooling/charge instead of risking a crash. */
class ResourcePolicy(
    private val minBatteryHeavy: Int = 15,
    private val minStorageRenderMb: Long = 3_000,
    private val ramNeededMb: (Stage) -> Long = { 0 },
) {
    fun evaluate(stage: Stage, s: ResourceSnapshot): ResourceVerdict {
        if (stage.heavy && s.thermal >= ThermalLevel.SEVERE) return ResourceVerdict(false, ErrorCodes.RESOURCE_THERMAL, "Device temperature is high (${s.thermal.name.lowercase()}). Production pauses until it cools down.")
        if (stage.heavy && !s.charging && s.batteryPercent in 0 until minBatteryHeavy) return ResourceVerdict(false, ErrorCodes.RESOURCE_BATTERY, "Battery at ${s.batteryPercent}%. Connect a charger to continue.")
        if (stage in setOf(Stage.RENDER, Stage.SOUND_DESIGN, Stage.NARRATION) && s.freeStorageMb < minStorageRenderMb) return ResourceVerdict(false, ErrorCodes.RESOURCE_STORAGE, "Only ${s.freeStorageMb} MB free; at least $minStorageRenderMb MB are needed.", fatal = true)
        val need = ramNeededMb(stage)
        if (need > 0 && s.availableRamMb < need) return ResourceVerdict(false, ErrorCodes.RESOURCE_MEMORY, "Not enough free memory (${s.availableRamMb} MB free, $need MB needed). Close other apps; production will retry.")
        return ResourceVerdict(true)
    }
}

/** A heavy model that is loaded only while needed and unloaded afterwards. */
interface ModelSlot<T> {
    val name: String
    val loaded: Boolean
    suspend fun acquire(): T
    suspend fun release()
}

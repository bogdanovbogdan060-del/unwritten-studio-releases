package studio.unwritten.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.ForegroundInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import studio.unwritten.app.channels.AndroidImageProcessor
import studio.unwritten.app.channels.ChannelRepository
import studio.unwritten.app.channels.CharacterRepository
import studio.unwritten.app.channels.AndroidPixelIO
import studio.unwritten.core.character.CharacterLibrary
import studio.unwritten.app.data.AppDatabase
import studio.unwritten.app.data.RoomUserRepository
import studio.unwritten.app.data.Settings
import studio.unwritten.app.device.AndroidGovernor
import studio.unwritten.app.device.DeviceProfile
import studio.unwritten.app.device.DeviceProfiler
import studio.unwritten.app.export.MediaStoreExporter
import studio.unwritten.app.llm.LlamaSlot
import studio.unwritten.app.models.ModelCatalog
import studio.unwritten.app.models.ModelManager
import studio.unwritten.app.render.AndroidMuxer
import studio.unwritten.app.render.AndroidProbe
import studio.unwritten.app.render.AndroidRasterizer
import studio.unwritten.app.render.MediaCodecEncoderFactory
import studio.unwritten.app.render.Typefaces
import studio.unwritten.app.research.AndroidHttpClient
import studio.unwritten.app.tts.TtsSlot
import studio.unwritten.app.work.ProductionQueue
import studio.unwritten.core.channels.ChannelStore
import studio.unwritten.core.model.Stage
import studio.unwritten.core.pipeline.*
import studio.unwritten.core.research.ResearchConfig
import studio.unwritten.core.users.UserManager
import studio.unwritten.core.util.StudioLog
import java.io.File

data class LiveProgress(val projectId: String?, val stage: Stage?, val message: String, val paused: String? = null)

/** Manual dependency graph (no DI framework needed for this size). */
class AppGraph(val context: Context) {
    val db = AppDatabase.create(context)
    val settings = Settings(context)
    /** Channels live in private app storage only (never uploaded anywhere). */
    val characters = CharacterRepository(context, CharacterLibrary(File(context.filesDir, "characters"), AndroidImageProcessor(), AndroidPixelIO(), draftMaxFor(Runtime.getRuntime().maxMemory())))
    val store = ProjectStore(File(context.filesDir, "projects"))
    val channels = ChannelRepository(context, ChannelStore(File(context.filesDir, "channels"), AndroidImageProcessor()), settings, characters, store)
    val users = UserManager(RoomUserRepository(db))
    val models = ModelManager(context, db)
    val governor = AndroidGovernor(context)
    val fonts by lazy { Typefaces(context) }
    /** Application-lifetime scope for work that must finish even if the screen that started it closes. */
    val appScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    val notifications = Notifications(context)
    val queue = ProductionQueue(context, db)
    val device: DeviceProfile by lazy { DeviceProfiler.profile(context) }
    val log: StudioLog = object : StudioLog {
        override fun i(tag: String, msg: String) { android.util.Log.i(tag, msg) }
        override fun w(tag: String, msg: String, t: Throwable?) { android.util.Log.w(tag, msg, t) }
        override fun e(tag: String, msg: String, t: Throwable?) { android.util.Log.e(tag, msg, t) }
    }
    private val _progress = MutableStateFlow(LiveProgress(null, null, ""))
    val progress: StateFlow<LiveProgress> = _progress
    fun publish(p: LiveProgress) { _progress.value = p }

    suspend fun activeModelFile(): File? = settings.activeModelId?.let { models.installedFile(it) }
        ?: ModelCatalog.all.filter { it.role.name.startsWith("WRITER") }.firstNotNullOfOrNull { models.installedFile(it.id) }

    /** Builds the production services for one run, sized from the measured device profile. */
    suspend fun services(voiceId: String): ProductionServices {
        val (ctx, threads) = DeviceProfiler.llmBudget(device)
        val modelFile = activeModelFile()
        val modelMb = (modelFile?.length() ?: 0) / 1_048_576
        return ProductionServices(
            store = store,
            llm = LlamaSlot({ modelFile }, ctx, threads),
            tts = TtsSlot(context, { voiceId }, models.dir, File(context.cacheDir, "tts")),
            http = AndroidHttpClient(context),
            researchConfig = ResearchConfig(secUserAgent = settings.secUserAgent, courtListenerToken = settings.courtListenerToken),
            encoders = MediaCodecEncoderFactory(fonts),
            muxer = AndroidMuxer(),
            probe = AndroidProbe(),
            rasterizer = AndroidRasterizer(fonts),
            governor = governor,
            // LLM stages need roughly the model size plus KV cache and working memory free.
            policy = ResourcePolicy(ramNeededMb = { s -> if (s in setOf(Stage.TOPIC_ANALYSIS, Stage.RESEARCH, Stage.STORY_DEVELOPMENT, Stage.HOOK_GENERATION, Stage.SCRIPT_GENERATION, Stage.SCRIPT_QC)) modelMb + 900 else 0 }),
            characterSpec = { settings.approvedCharacter() },
            pronunciation = { settings.pronunciation(it) },
            users = users,
            imageGenerator = null,
            exporter = MediaStoreExporter(context),
            log = log,
        )
    }
}

class Notifications(private val context: Context) {
    private val channel = "production"
    /** Notification texts follow the chosen interface language. */
    private fun localized() = studio.unwritten.app.ui.AppLocale.wrap(context)
    fun text(res: Int, vararg args: Any): String = localized().getString(res, *args)
    init {
        context.getSystemService(NotificationManager::class.java)!!
            .createNotificationChannel(NotificationChannel(channel, localized().getString(R.string.notif_channel_production), NotificationManager.IMPORTANCE_LOW))
    }
    fun build(text: String): Notification = NotificationCompat.Builder(context, channel)
        .setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("UNWRITTEN STUDIO").setContentText(text)
        .setOngoing(true).setOnlyAlertOnce(true).build()
    fun foregroundInfo(text: String): ForegroundInfo = if (Build.VERSION.SDK_INT >= 35)
        ForegroundInfo(1001, build(text), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
    else ForegroundInfo(1001, build(text), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
}

/**
 * Long-side limit of new character drafts for this device's memory. Processing one image of N×N pixels needs about
 * 16·N² bytes at peak (decode, cut-out, edge band), so 3072 px needs roughly 150 MB.
 */
fun draftMaxFor(maxHeapBytes: Long): Int = when {
    maxHeapBytes >= 480L shl 20 -> 3072
    maxHeapBytes >= 250L shl 20 -> 2048
    else -> studio.unwritten.core.character.CharacterLibrary.WORKING_MAX
}

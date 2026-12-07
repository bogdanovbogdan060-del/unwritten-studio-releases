package studio.unwritten.app.ui.screens

import android.graphics.Bitmap
import android.view.Choreographer
import android.view.TextureView
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.filament.Engine
import com.google.android.filament.Renderer
import com.google.android.filament.View
import com.google.android.filament.android.UiHelper
import com.google.android.filament.utils.ModelViewer
import com.google.android.filament.utils.Utils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import studio.unwritten.app.AppGraph
import studio.unwritten.app.R
import studio.unwritten.app.ui.*
import studio.unwritten.app.ui.theme.*
import studio.unwritten.core.channels.ReferenceView
import studio.unwritten.core.character.ModelFormat
import studio.unwritten.core.character.CharacterModel
import studio.unwritten.core.character.ModelOrigin
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

private object FilamentRuntime {
    @Volatile private var ready = false
    fun init() { if (!ready) synchronized(this) { if (!ready) { Utils.init(); ready = true } } }
}

/** Live Filament view of a glTF/GLB/VRM model: one finger rotates, two fingers zoom and move. */
private class ModelView(val texture: TextureView, file: File, format: ModelFormat) {
    private val engine = Engine.create()
    private val ui = UiHelper(UiHelper.ContextErrorPolicy.DONT_CHECK).apply { isOpaque = false }
    val viewer = ModelViewer(texture, engine, ui)
    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(t: Long) { if (running) { Choreographer.getInstance().postFrameCallback(this); viewer.render(t) } }
    }
    @Volatile private var running = false

    init {
        // Stop drawing the moment the view detaches: ModelViewer releases the GPU surface on detach, and a frame
        // rendered after that would touch freed native resources. Detach and frame callbacks share the main thread.
        texture.addOnAttachStateChangeListener(object : android.view.View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: android.view.View) {}
            override fun onViewDetachedFromWindow(v: android.view.View) { stop() }
        })
        texture.isOpaque = false
        viewer.view.blendMode = View.BlendMode.TRANSLUCENT
        // FXAA uses a post-process shader that some GPU drivers (e.g. the emulator's SwiftShader) fail to compile,
        // which aborts Filament. Hardware multisampling gives smooth edges without any extra shader.
        viewer.view.antiAliasing = View.AntiAliasing.NONE
        if (engine.activeFeatureLevel.ordinal <= Engine.FeatureLevel.FEATURE_LEVEL_1.ordinal) {
            // OpenGL ES 3.0-class GPUs (and the emulator's software GPU): render the preview without the post-processing
            // passes, whose shaders such drivers may fail to compile. Real phone GPUs with ES 3.1+ keep full quality.
            viewer.view.isPostProcessingEnabled = false
        } else {
            viewer.view.multiSampleAntiAliasingOptions = View.MultiSampleAntiAliasingOptions().apply { enabled = true; sampleCount = 4 }
        }
        viewer.renderer.clearOptions = Renderer.ClearOptions().apply { clear = true; clearColor = floatArrayOf(0f, 0f, 0f, 0f) }
        @Suppress("ClickableViewAccessibility") texture.setOnTouchListener(viewer)
        val bytes = file.readBytes()
        val buf = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).also { it.rewind() }
        if (format == ModelFormat.GLTF) viewer.loadModelGltf(buf) { null } else viewer.loadModelGlb(buf)
        viewer.transformToUnitCube()
    }

    fun start() { if (!running) { running = true; Choreographer.getInstance().postFrameCallback(frame) } }
    fun stop() { running = false; Choreographer.getInstance().removeFrameCallback(frame) }
    /** The current view, with a transparent background, as shown on screen. */
    fun snapshot(): Bitmap? = texture.bitmap
}

/**
 * Interactive 3D viewer for an imported model. "Use this view" turns the current angle into a reference image
 * of the character, which then works with drafts, approval and videos like any other reference.
 */
@Composable
fun ModelViewerScreen(graph: AppGraph, id: String, draftId: String? = null, back: () -> Unit) {
    val items by graph.characters.items.collectAsStateWithLifecycle()
    val c = items.firstOrNull { it.id == id }
    // Either the character's model or one generated draft (previewed before the user decides to use it).
    val draft = draftId?.let { d -> c?.modelDrafts?.firstOrNull { it.id == d } }
    val model = if (draftId != null) draft?.let { CharacterModel(it.file, "draft", "", it.bytes, it.info, it.createdAt, ModelOrigin.GENERATED, it.report) } else c?.model
    var confirmUse by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var holder by remember { mutableStateOf<ModelView?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf<String?>(null) }
    var view by remember { mutableStateOf(ReferenceView.PRIMARY) }
    val addedMsg = stringResource(R.string.snapshot_added)
    DisposableEffect(Unit) { onDispose { holder?.stop() } }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = Space.s, vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
            IconButton(back) { Icon(Icons.Filled.ArrowBack, stringResource(R.string.back), tint = Gold) }
            Text(c?.name ?: "", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (c == null || model == null) { Text(stringResource(R.string.no_model), Modifier.padding(Space.l), color = Muted); return@Column }
        BoxWithConstraints(Modifier.weight(1f)) {
        val controlsMax = maxHeight * 0.45f
        Column(Modifier.fillMaxSize()) {
        Checker(Modifier.fillMaxWidth().weight(1f).padding(horizontal = Space.l).clip(RoundedCornerShape(androidx.compose.ui.unit.Dp(16f))).testTag("model_viewer")) {
            AndroidView(factory = { ctx ->
                TextureView(ctx).also { tv ->
                    try {
                        FilamentRuntime.init()
                        holder = ModelView(tv, graph.characters.file(c, model.file), model.info.format).also { it.start() }
                    } catch (t: Throwable) { error = t.message ?: t.toString() }
                }
            }, modifier = Modifier.fillMaxSize())
        }
        // Controls get a fixed share of the height: the 3D surface keeps one size for the whole session (messages
        // appearing below it never resize the GPU surface while it renders) and keeps most of the screen.
        Column(Modifier.height(controlsMax).verticalScroll(rememberScrollState()).padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.s)) {
            Text(stringResource(R.string.viewer_hint), color = Muted, style = MaterialTheme.typography.bodyMedium)
            ErrorText(error); SuccessText(info)
            Text(stringResource(R.string.save_view_as), color = Muted)
            ChoiceChips(listOf(ReferenceView.PRIMARY, ReferenceView.FULL_BODY, ReferenceView.PORTRAIT, ReferenceView.SIDE, ReferenceView.BACK), view, { viewLabel(it) }) { view = it }
            GoldButton(stringResource(R.string.use_this_view), Modifier.fillMaxWidth().testTag("use_this_view"), enabled = holder != null) {
                val bmp = holder?.snapshot()
                if (bmp == null) { error = "—"; return@GoldButton }
                scope.launchUi {
                    try {
                        val f = withContext(Dispatchers.IO) { File.createTempFile("snap", ".png", graph.context.cacheDir).also { out -> out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } } }
                        graph.characters.addSnapshot(c.id, f, view); f.delete()
                        info = addedMsg
                    } catch (e: Exception) { error = e.message ?: e.toString() }
                }
            }
            if (draft != null) GoldButton(stringResource(R.string.use_this_model), Modifier.fillMaxWidth().testTag("use_model_draft")) { confirmUse = true }
            model.report?.let { r ->
                KeyValue(stringResource(R.string.format), stringResource(if (r.method == "silhouette_hull") R.string.method_silhouette_hull else R.string.method_front_inflation))
                Text(stringResource(R.string.triangles_n, r.triangles), color = Muted, style = MaterialTheme.typography.bodyMedium)
            }
            Text(stringResource(R.string.model_video_limit), color = Muted, style = MaterialTheme.typography.bodyMedium)
        }
        }
        }
    }
    if (confirmUse && c != null && draft != null) ConfirmDialog(stringResource(R.string.use_model_q), stringResource(R.string.use_model_explain), stringResource(R.string.use_this_model), destructive = false,
        onDismiss = { confirmUse = false }) {
        confirmUse = false
        scope.launchUi { graph.characters.useModelDraft(c.id, draft.id); back() }
    }
}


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
import com.google.android.filament.ColorGrading
import com.google.android.filament.Engine
import com.google.android.filament.IndirectLight
import com.google.android.filament.Texture
import com.google.android.filament.ToneMapper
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
import studio.unwritten.core.character.ModelFiles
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

/**
 * Colour management, lighting and anti-aliasing of the 3D viewer.
 *
 * - Post-processing stays on: it is where Filament encodes linear colour for the sRGB screen. Without it every
 *   colour is shown far too dark (a reference value of 128 appears as 55; the black suit and gold turn almost black).
 * - Tone mapping depends on the model:
 *   - Unlit models (the reconstructions, whose texture colours are final): identity (linear) mapping, so every
 *     colour is shown exactly as in the source picture. PBR Neutral would subtract its 4 % Fresnel offset and turn
 *     the black suit (26) into about 2.
 *   - Lit (PBR) models: Khronos PBR Neutral. Base colours under neutral light are shown as authored; only the
 *     brightest highlights are compressed.
 * - Studio lighting for physically based models: a soft environment (brighter above, darker below) for ambient
 *   light and reflections, which metals such as gold need, plus a key light from the upper front.
 * - Anti-aliasing: 4× multisampling where the GPU supports ES 3.1-class features; FXAA is never used (its shader
 *   fails on some drivers).
 */
internal object StudioLook {
    /** Camera exposure of [ModelViewer] (f/16, 1/125 s, ISO 100): EV100 ≈ 14.97, i.e. 1 / 38 400. */
    private const val EXPOSURE_INVERSE = 38_400f
    /** Environment radiance (relative, linear): top of the sky, horizon, floor. */
    private const val TOP = 0.90f; private const val HORIZON = 0.55f; private const val FLOOR = 0.20f

    fun apply(engine: Engine, viewer: ModelViewer, unlitOnly: Boolean) {
        val view = viewer.view
        view.isPostProcessingEnabled = true
        view.antiAliasing = View.AntiAliasing.NONE
        view.colorGrading = ColorGrading.Builder()
            .toneMapper(if (unlitOnly) ToneMapper.Linear() else ToneMapper.PBRNeutralToneMapper()).build(engine)
        view.dithering = View.Dithering.TEMPORAL
        if (engine.activeFeatureLevel.ordinal >= Engine.FeatureLevel.FEATURE_LEVEL_2.ordinal)
            view.multiSampleAntiAliasingOptions = View.MultiSampleAntiAliasingOptions().apply { enabled = true; sampleCount = 4 }

        // Ambient (spherical harmonics, 2 bands): radiance a + b·y gives irradiance a + (2/3)·b·n.y (pre-scaled
        // the way Filament expects; sh[0] is the average). Reflections: the same gradient as a cubemap.
        val a = (TOP + FLOOR) / 2f; val b = (TOP - FLOOR) / 2f
        val sh = floatArrayOf(a, a, a, (2f / 3f) * b, (2f / 3f) * b, (2f / 3f) * b, 0f, 0f, 0f, 0f, 0f, 0f)
        viewer.scene.indirectLight = IndirectLight.Builder()
            .reflections(gradientCubemap(engine))
            .irradiance(2, sh)
            .intensity(EXPOSURE_INVERSE)
            .build(engine)
        // Key light: from the upper front instead of straight down, so faces and the front of the body are lit.
        val lm = engine.lightManager
        val li = lm.getInstance(viewer.light)
        if (li != 0) {
            lm.setDirection(li, -0.35f, -0.70f, -0.62f)
            lm.setIntensity(li, 60_000f)
        }
    }

    /** Studio environment: brighter above, a neutral horizon, darker below. Smooth, so every mip level can share it. */
    private fun radiance(y: Float): Float = if (y >= 0f) HORIZON + (TOP - HORIZON) * y else HORIZON + (HORIZON - FLOOR) * y

    /**
     * The environment as an 8-bit cubemap: its values stay below 1, so no HDR format is needed, and bytes are
     * uploaded as they are. (Float data for a half-float texture is converted by Filament on some drivers, which
     * then fails its own buffer-size check and aborts, as seen on the ANGLE/SwiftShader emulator.)
     */
    private fun gradientCubemap(engine: Engine): Texture {
        val size = 32
        val levels = 6 // 32, 16, 8, 4, 2, 1
        val tex = Texture.Builder().width(size).height(size).levels(levels)
            .sampler(Texture.Sampler.SAMPLER_CUBEMAP).format(Texture.InternalFormat.RGBA8).build(engine)
        for (level in 0 until levels) {
            val s = size shr level
            val buf = ByteBuffer.allocateDirect(s * s * 6 * 4)
            for (face in 0 until 6) for (y in 0 until s) for (x in 0 until s) {
                // texel centre in [-1, 1]; face order +x, -x, +y, -y, +z, -z (OpenGL cubemap convention)
                val u = 2f * (x + 0.5f) / s - 1f; val v = 2f * (y + 0.5f) / s - 1f
                val dirY = when (face) { 0, 1 -> -v; 2 -> 1f; 3 -> -1f; else -> -v }
                val len = kotlin.math.sqrt(u * u + v * v + 1f)
                val b = (radiance(dirY / len) * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
                buf.put(b); buf.put(b); buf.put(b); buf.put(255.toByte())
            }
            buf.flip()
            tex.setImage(engine, level, 0, 0, 0, s, s, 6, Texture.PixelBufferDescriptor(buf, Texture.Format.RGBA, Texture.Type.UBYTE))
        }
        return tex
    }
}

/** Live Filament view of a glTF/GLB/VRM model: one finger rotates, two fingers zoom and move. */
private class ModelView(val texture: TextureView, file: File, format: ModelFormat) {
    // Filament starts every device at FEATURE_LEVEL_1 unless asked for more; use what the GPU really supports.
    // (Reading activeFeatureLevel alone made every phone look like a weak GPU.)
    private val engine = Engine.create().also { e -> runCatching { e.setActiveFeatureLevel(e.supportedFeatureLevel) } }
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
        StudioLook.apply(engine, viewer, unlitOnly = ModelFiles.unlitOnly(file))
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


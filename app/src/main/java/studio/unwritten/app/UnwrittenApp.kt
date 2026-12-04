package studio.unwritten.app

import android.app.Application

class UnwrittenApp : Application() {
    lateinit var graph: AppGraph; private set
    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        if (BuildConfig.SHERPA_ENABLED) runCatching {
            // Registered reflectively so the default build compiles without the optional sherpa-onnx sources.
            val p = Class.forName("studio.unwritten.app.tts.SherpaTtsProvider").getDeclaredConstructor().newInstance() as studio.unwritten.app.tts.TtsProvider
            studio.unwritten.app.tts.TtsProviders.providers += p
        }.onFailure { android.util.Log.e("UnwrittenApp", "Kokoro engine could not be registered", it) }
        graph.queue.resumeAfterRestart()
    }
}

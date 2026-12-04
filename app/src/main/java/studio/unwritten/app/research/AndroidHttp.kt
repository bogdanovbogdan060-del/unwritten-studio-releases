package studio.unwritten.app.research

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import studio.unwritten.core.research.HttpClient
import studio.unwritten.core.research.HttpResponse
import java.net.HttpURLConnection
import java.net.URL

/** HTTPS-only client for research. Responses are size-capped; nothing is executed or rendered as HTML. */
class AndroidHttpClient(private val context: Context) : HttpClient {
    override fun isOnline(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    override suspend fun get(url: String, headers: Map<String, String>, maxBytes: Int): HttpResponse = withContext(Dispatchers.IO) {
        if (!url.startsWith("https://")) return@withContext HttpResponse(0, "")
        runCatching {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 20_000; c.readTimeout = 30_000; c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", headers["User-Agent"] ?: "UnwrittenStudio/0.1 (documentary research)")
            headers.forEach { (k, v) -> if (k != "User-Agent") c.setRequestProperty(k, v) }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val bytes = stream?.use { ins ->
                val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(65536); var total = 0
                while (total < maxBytes) { val n = ins.read(buf); if (n < 0) break; out.write(buf, 0, minOf(n, maxBytes - total)); total += n }
                out.toByteArray()
            } ?: ByteArray(0)
            HttpResponse(code, String(bytes, Charsets.UTF_8), c.contentType ?: "")
        }.getOrElse { HttpResponse(0, "") }
    }
}

package studio.unwritten.core.research

data class HttpResponse(val status: Int, val body: String, val contentType: String = "")

/** Platform HTTP client (OkHttp/HttpURLConnection on Android, java.net.http in the harness). */
interface HttpClient {
    suspend fun get(url: String, headers: Map<String, String> = emptyMap(), maxBytes: Int = 4_000_000): HttpResponse
    /** False when the device reports no validated internet connection. */
    fun isOnline(): Boolean
}

/** Used when research must run without any network (offline mode, tests). */
object OfflineHttpClient : HttpClient {
    override suspend fun get(url: String, headers: Map<String, String>, maxBytes: Int) = HttpResponse(0, "")
    override fun isOnline() = false
}

data class ResearchConfig(
    /** SEC requires a descriptive User-Agent with a contact. Entered by the administrator in Settings. */
    val secUserAgent: String = "",
    val courtListenerToken: String = "",
    val maxSourcesToRead: Int = 14,
    val maxClaimsPerSource: Int = 6,
)

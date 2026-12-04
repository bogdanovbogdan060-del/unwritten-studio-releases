package studio.unwritten.core.util

import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.util.UUID

val StudioJson = Json {
    prettyPrint = true
    ignoreUnknownKeys = true
    encodeDefaults = true
    classDiscriminator = "type"
}

fun newId(prefix: String = ""): String = prefix + UUID.randomUUID().toString().replace("-", "").take(12)

fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

fun sha256Hex(text: String) = sha256Hex(text.toByteArray(Charsets.UTF_8))

fun Double.clamp(lo: Double, hi: Double) = if (this < lo) lo else if (this > hi) hi else this
fun Float.clamp(lo: Float, hi: Float) = if (this < lo) lo else if (this > hi) hi else this

/** Logger abstraction so core never depends on android.util.Log. */
interface StudioLog {
    fun i(tag: String, msg: String)
    fun w(tag: String, msg: String, t: Throwable? = null)
    fun e(tag: String, msg: String, t: Throwable? = null)

    object Stdout : StudioLog {
        override fun i(tag: String, msg: String) = println("I/$tag: $msg")
        override fun w(tag: String, msg: String, t: Throwable?) = println("W/$tag: $msg ${t?.message ?: ""}")
        override fun e(tag: String, msg: String, t: Throwable?) { println("E/$tag: $msg"); t?.printStackTrace() }
    }
}

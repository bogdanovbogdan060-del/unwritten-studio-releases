@file:Suppress("unused", "UNUSED_PARAMETER")
package androidx.security.crypto
class MasterKey { enum class KeyScheme { AES256_GCM }; class Builder(c: android.content.Context) { fun setKeyScheme(s: KeyScheme) = this; fun build() = MasterKey() } }
object EncryptedSharedPreferences {
    enum class PrefKeyEncryptionScheme { AES256_SIV }; enum class PrefValueEncryptionScheme { AES256_GCM }
    @JvmStatic fun create(c: android.content.Context, name: String, key: MasterKey, k: PrefKeyEncryptionScheme, v: PrefValueEncryptionScheme): android.content.SharedPreferences = TODO()
}

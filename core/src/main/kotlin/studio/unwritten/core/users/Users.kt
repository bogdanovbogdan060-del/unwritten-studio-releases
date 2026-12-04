package studio.unwritten.core.users

import studio.unwritten.core.model.*
import studio.unwritten.core.util.newId
import java.security.SecureRandom
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Storage for profiles and the usage ledger (Room on Android, JSON in the harness). */
interface UserRepository {
    suspend fun profiles(): List<UserProfile>
    suspend fun save(p: UserProfile)
    suspend fun delete(id: String)
    suspend fun addUsage(r: UsageRecord)
    suspend fun usage(userId: String?, fromMillis: Long, toMillis: Long): List<UsageRecord>
}

sealed class QuotaDecision {
    data class Allowed(val remaining: Int?) : QuotaDecision()
    data class Denied(val used: Int, val quota: Int) : QuotaDecision()
}

/**
 * Local five-profile model. Quotas are enforced on this device only: there is no central server,
 * so profiles on different phones do not share counts, and a device owner with root access could alter local data.
 */
class UserManager(private val repo: UserRepository, private val zone: ZoneId = ZoneId.systemDefault()) {
    companion object {
        const val MAX_PROFILES = 5
        const val DEFAULT_MONTHLY_QUOTA = 30
    }

    suspend fun ensureAdmin(name: String = "Administrator"): UserProfile =
        repo.profiles().firstOrNull { it.role == Role.ADMIN } ?: UserProfile(newId("u"), name, Role.ADMIN, null, createdAt = System.currentTimeMillis()).also { repo.save(it) }

    suspend fun create(name: String, role: Role = Role.USER, quota: Int? = DEFAULT_MONTHLY_QUOTA, pin: String? = null): UserProfile {
        val all = repo.profiles()
        require(all.size < MAX_PROFILES) { "This installation supports at most $MAX_PROFILES profiles." }
        require(name.isNotBlank() && all.none { it.name.equals(name.trim(), true) }) { "Profile name must be unique." }
        require(role == Role.ADMIN || quota != null) { "Only administrators may have an unlimited quota." }
        val (hash, salt) = pin?.let { hashPin(it) } ?: (null to null)
        return UserProfile(newId("u"), name.trim(), role, if (role == Role.ADMIN) quota else quota, hash, salt, System.currentTimeMillis()).also { repo.save(it) }
    }

    suspend fun setQuota(actor: UserProfile, target: String, quota: Int?) {
        require(actor.role == Role.ADMIN) { "Only an administrator can change quotas." }
        val p = repo.profiles().first { it.id == target }
        require(p.role == Role.ADMIN || quota != null) { "Ordinary users must keep a finite quota." }
        require(quota == null || quota in 0..10_000) { "Quota out of range." }
        repo.save(p.copy(monthlyVideoQuota = quota))
    }

    fun monthRange(now: Long): Pair<Long, Long> {
        val ym = YearMonth.from(Instant.ofEpochMilli(now).atZone(zone))
        return ym.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli() to ym.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
    }

    suspend fun videosThisMonth(userId: String, now: Long = System.currentTimeMillis()): Int {
        val (a, b) = monthRange(now)
        return repo.usage(userId, a, b).count { it.kind == UsageKind.VIDEO_STARTED }
    }

    suspend fun check(userId: String, now: Long = System.currentTimeMillis()): QuotaDecision {
        val p = repo.profiles().first { it.id == userId }
        val q = p.monthlyVideoQuota ?: return QuotaDecision.Allowed(null)
        val used = videosThisMonth(userId, now)
        return if (used < q) QuotaDecision.Allowed(q - used) else QuotaDecision.Denied(used, q)
    }

    suspend fun record(userId: String, projectId: String?, kind: UsageKind, amount: Double = 1.0, detail: String = "") =
        repo.addUsage(UsageRecord(userId, projectId, kind, System.currentTimeMillis(), amount, detail))

    fun hashPin(pin: String, salt: String? = null): Pair<String, String> {
        require(pin.length in 4..12 && pin.all(Char::isDigit)) { "PIN must be 4–12 digits." }
        val s = salt ?: ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val spec = PBEKeySpec(pin.toCharArray(), s.toByteArray(), 120_000, 256)
        val h = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded.joinToString("") { "%02x".format(it) }
        return h to s
    }

    fun verifyPin(p: UserProfile, pin: String): Boolean {
        if (p.pinHash == null || p.pinSalt == null) return true
        return runCatching { java.security.MessageDigest.isEqual(hashPin(pin, p.pinSalt).first.toByteArray(), p.pinHash.toByteArray()) }.getOrDefault(false)
    }
}

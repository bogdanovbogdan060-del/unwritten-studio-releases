package studio.unwritten.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class Role { ADMIN, USER }

@Serializable
data class UserProfile(
    val id: String,
    val name: String,
    val role: Role,
    /** null = unlimited (allowed for administrators). */
    val monthlyVideoQuota: Int?,
    val pinHash: String? = null,
    val pinSalt: String? = null,
    val createdAt: Long,
    val active: Boolean = true,
    val preferredLanguage: Language = Language.EN,
)

@Serializable
enum class UsageKind { VIDEO_STARTED, VIDEO_COMPLETED, VIDEO_FAILED, COMPUTE_SECONDS, ERROR }

@Serializable
data class UsageRecord(
    val userId: String,
    val projectId: String?,
    val kind: UsageKind,
    val at: Long,
    val amount: Double = 1.0,
    val detail: String = "",
)

package studio.unwritten.app.data

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.flow.Flow
import studio.unwritten.core.model.*
import studio.unwritten.core.users.UserRepository

@Entity(tableName = "users")
data class UserEntity(
    @PrimaryKey val id: String, val name: String, val role: String, val quota: Int?, val pinHash: String?, val pinSalt: String?,
    val createdAt: Long, val active: Boolean, val language: String,
) {
    fun toModel() = UserProfile(id, name, Role.valueOf(role), quota, pinHash, pinSalt, createdAt, active, Language.fromCode(language))
    companion object { fun of(p: UserProfile) = UserEntity(p.id, p.name, p.role.name, p.monthlyVideoQuota, p.pinHash, p.pinSalt, p.createdAt, p.active, p.preferredLanguage.code) }
}

@Entity(tableName = "usage", indices = [Index("userId"), Index("at")])
data class UsageEntity(@PrimaryKey(autoGenerate = true) val rowId: Long = 0, val userId: String, val projectId: String?, val kind: String, val at: Long, val amount: Double, val detail: String)

@Entity(tableName = "jobs")
data class JobEntity(
    @PrimaryKey val projectId: String, val userId: String, val topic: String, val status: String, val position: Long,
    val currentStage: String?, val message: String?, val errorCode: String?, val errorMessage: String?, val updatedAt: Long,
    val workId: String? = null,
)

@Entity(tableName = "models")
data class ModelEntity(
    @PrimaryKey val id: String, val status: String, val path: String?, val sha256: String?, val bytes: Long,
    val installedAt: Long?, val verifiedAt: Long?, val message: String?,
)

@Entity(tableName = "errors", indices = [Index("at")])
data class ErrorEntity(@PrimaryKey(autoGenerate = true) val rowId: Long = 0, val at: Long, val userId: String?, val projectId: String?, val code: String, val stage: String?, val message: String, val technical: String)

@Entity(tableName = "benchmarks")
data class BenchmarkEntity(@PrimaryKey(autoGenerate = true) val rowId: Long = 0, val at: Long, val name: String, val value: Double, val unit: String, val json: String)

@Dao interface UserDao {
    @Query("SELECT * FROM users ORDER BY createdAt") suspend fun all(): List<UserEntity>
    @Query("SELECT * FROM users ORDER BY createdAt") fun observe(): Flow<List<UserEntity>>
    @Upsert suspend fun upsert(u: UserEntity)
    @Query("DELETE FROM users WHERE id = :id") suspend fun delete(id: String)
}

@Dao interface UsageDao {
    @Insert suspend fun insert(u: UsageEntity)
    @Query("SELECT * FROM usage WHERE (:userId IS NULL OR userId = :userId) AND at >= :from AND at < :to ORDER BY at DESC")
    suspend fun range(userId: String?, from: Long, to: Long): List<UsageEntity>
    @Query("SELECT * FROM usage ORDER BY at DESC LIMIT 500") fun observeRecent(): Flow<List<UsageEntity>>
}

@Dao interface JobDao {
    @Query("SELECT * FROM jobs ORDER BY position") fun observe(): Flow<List<JobEntity>>
    @Query("SELECT * FROM jobs ORDER BY position") suspend fun all(): List<JobEntity>
    @Query("SELECT * FROM jobs WHERE projectId = :id") suspend fun get(id: String): JobEntity?
    @Upsert suspend fun upsert(j: JobEntity)
    @Query("DELETE FROM jobs WHERE projectId = :id") suspend fun delete(id: String)
    @Query("SELECT COALESCE(MAX(position), 0) FROM jobs") suspend fun maxPosition(): Long
}

@Dao interface ModelDao {
    @Query("SELECT * FROM models") fun observe(): Flow<List<ModelEntity>>
    @Query("SELECT * FROM models WHERE id = :id") suspend fun get(id: String): ModelEntity?
    @Upsert suspend fun upsert(m: ModelEntity)
}

@Dao interface ErrorDao {
    @Insert suspend fun insert(e: ErrorEntity)
    @Query("SELECT * FROM errors ORDER BY at DESC LIMIT 300") fun observe(): Flow<List<ErrorEntity>>
}

@Dao interface BenchmarkDao {
    @Insert suspend fun insert(b: BenchmarkEntity)
    @Query("SELECT * FROM benchmarks ORDER BY at DESC LIMIT 100") fun observe(): Flow<List<BenchmarkEntity>>
}

@Database(entities = [UserEntity::class, UsageEntity::class, JobEntity::class, ModelEntity::class, ErrorEntity::class, BenchmarkEntity::class], version = 1, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun users(): UserDao
    abstract fun usage(): UsageDao
    abstract fun jobs(): JobDao
    abstract fun models(): ModelDao
    abstract fun errors(): ErrorDao
    abstract fun benchmarks(): BenchmarkDao

    companion object {
        fun create(context: Context) = Room.databaseBuilder(context, AppDatabase::class.java, "unwritten.db").build()
    }
}

class RoomUserRepository(private val db: AppDatabase) : UserRepository {
    override suspend fun profiles() = db.users().all().map { it.toModel() }
    override suspend fun save(p: UserProfile) = db.users().upsert(UserEntity.of(p))
    override suspend fun delete(id: String) = db.users().delete(id)
    override suspend fun addUsage(r: UsageRecord) = db.usage().insert(UsageEntity(userId = r.userId, projectId = r.projectId, kind = r.kind.name, at = r.at, amount = r.amount, detail = r.detail))
    override suspend fun usage(userId: String?, fromMillis: Long, toMillis: Long) =
        db.usage().range(userId, fromMillis, toMillis).map { UsageRecord(it.userId, it.projectId, UsageKind.valueOf(it.kind), it.at, it.amount, it.detail) }
}

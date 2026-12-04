@file:Suppress("unused", "UNUSED_PARAMETER")
package androidx.work
import java.util.UUID
class Data { fun getString(key: String): String? = null; fun getLong(key: String, default: Long): Long = default }
fun workDataOf(vararg pairs: Pair<String, Any?>): Data = Data()
enum class ExistingWorkPolicy { REPLACE, KEEP, APPEND, APPEND_OR_REPLACE }
enum class BackoffPolicy { EXPONENTIAL, LINEAR }
enum class NetworkType { NOT_REQUIRED, CONNECTED, UNMETERED }
class Constraints { class Builder { fun setRequiredNetworkType(t: NetworkType) = this; fun setRequiresStorageNotLow(b: Boolean) = this; fun build() = Constraints() } }
open class WorkRequest(val id: UUID)
class OneTimeWorkRequest(id: UUID) : WorkRequest(id) {
    class Builder(c: Class<out ListenableWorker>) {
        fun setInputData(d: Data) = this; fun addTag(t: String) = this; fun setConstraints(c: Constraints) = this
        fun setBackoffCriteria(p: BackoffPolicy, d: java.time.Duration) = this; fun build() = OneTimeWorkRequest(UUID.randomUUID())
    }
}
inline fun <reified W : ListenableWorker> OneTimeWorkRequestBuilder(): OneTimeWorkRequest.Builder = OneTimeWorkRequest.Builder(W::class.java)
class WorkInfo(val state: State, val tags: Set<String>, val progress: Data) { enum class State { ENQUEUED, RUNNING, SUCCEEDED, FAILED, BLOCKED, CANCELLED; val isFinished get() = this == SUCCEEDED || this == FAILED || this == CANCELLED } }
interface Operation { val result: com.google.common.util.concurrent.ListenableFuture<*> }
abstract class WorkManager {
    abstract fun enqueueUniqueWork(name: String, policy: ExistingWorkPolicy, request: OneTimeWorkRequest): Any
    abstract fun cancelWorkById(id: UUID): Operation
    abstract fun getWorkInfoById(id: UUID): com.google.common.util.concurrent.ListenableFuture<WorkInfo?>
    abstract fun getWorkInfosByTagFlow(tag: String): kotlinx.coroutines.flow.Flow<List<WorkInfo>>
    companion object { @JvmStatic fun getInstance(context: android.content.Context): WorkManager = TODO() }
}
class WorkerParameters
class ForegroundInfo(id: Int, n: android.app.Notification, type: Int)
abstract class ListenableWorker(val applicationContext: android.content.Context, params: WorkerParameters) {
    val inputData: Data = Data(); val isStopped: Boolean = false; val runAttemptCount: Int = 0
    abstract class Result { companion object { @JvmStatic fun success(): Result = TODO(); @JvmStatic fun failure(): Result = TODO(); @JvmStatic fun retry(): Result = TODO() } }
}
abstract class CoroutineWorker(ctx: android.content.Context, params: WorkerParameters) : ListenableWorker(ctx, params) {
    abstract suspend fun doWork(): Result
    open suspend fun getForegroundInfo(): ForegroundInfo = TODO()
    suspend fun setForeground(f: ForegroundInfo) {}
    suspend fun setProgress(d: Data) {}
}

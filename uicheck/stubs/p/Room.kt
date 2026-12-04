@file:Suppress("unused", "UNUSED_PARAMETER")
package androidx.room
import kotlin.reflect.KClass
annotation class Entity(val tableName: String = "", val indices: Array<Index> = [])
annotation class Index(vararg val value: String)
annotation class PrimaryKey(val autoGenerate: Boolean = false)
annotation class Dao
annotation class Query(val value: String)
annotation class Upsert
annotation class Insert
annotation class Database(val entities: Array<KClass<*>>, val version: Int, val exportSchema: Boolean = true)
abstract class RoomDatabase { class Builder<T : RoomDatabase> { fun build(): T = TODO() } }
object Room { fun <T : RoomDatabase> databaseBuilder(context: android.content.Context, klass: Class<T>, name: String?): RoomDatabase.Builder<T> = TODO() }

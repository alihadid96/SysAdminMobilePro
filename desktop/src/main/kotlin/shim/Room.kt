@file:Suppress("unused")
package androidx.room

/* Compile-time stand-ins so the shared Room entity/DAO declarations compile on the desktop JVM. */
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.SOURCE)
annotation class Entity(val tableName: String = "", val indices: Array<Index> = [], val primaryKeys: Array<String> = [])
@Retention(AnnotationRetention.SOURCE)
annotation class Index(vararg val value: String, val name: String = "", val unique: Boolean = false)
@Target(AnnotationTarget.FIELD, AnnotationTarget.PROPERTY, AnnotationTarget.VALUE_PARAMETER) @Retention(AnnotationRetention.SOURCE)
annotation class PrimaryKey(val autoGenerate: Boolean = false)
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.SOURCE) annotation class Dao
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.SOURCE) annotation class Query(val value: String)
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.SOURCE) annotation class Insert(val onConflict: Int = 3)
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.SOURCE) annotation class Update
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.SOURCE) annotation class Delete
object OnConflictStrategy { const val REPLACE = 1; const val ABORT = 3; const val IGNORE = 5 }

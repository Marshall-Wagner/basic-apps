package dev.montb.basicsms.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

// v2 added subId (which SIM); v3 added attachmentPath/attachmentMime (MMS images); v4 added
// status. Nothing reads this database any more (messages, sends and imports all live in the
// system SMS store), so a destructive upgrade loses nothing.
@Database(entities = [MessageEntity::class], version = 4, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {

    abstract fun messageDao(): MessageDao

    companion object {
        @Volatile private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                // dropAllTables = false: drop only Room's own tables, which is what the old
                // no-argument call did; this database holds nothing else anyway.
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "basicsms.db"
                ).fallbackToDestructiveMigration(dropAllTables = false).build().also { instance = it }
            }
    }
}

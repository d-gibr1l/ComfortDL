package com.comfort.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        DownloadEntity::class, DownloadedFileRecord::class, DuplicateAttempt::class, SavedFile::class,
        Subscription::class, SubscriptionSeenEntry::class,
    ],
    version = 38,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun downloadDao(): DownloadDao
    abstract fun subscriptionDao(): SubscriptionDao

    companion object {
        @Volatile
        private var Instance: AppDatabase? = null

        fun getDatabase(context: Context): AppDatabase {
            return Instance ?: synchronized(this) {
                Instance ?: Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "gallerydl_database")
                    .addMigrations(*DatabaseMigrations.ALL)
                    // Only a safety net for a schema bump nobody wrote an explicit migration
                    // for — every version change from here on should get a real Migration in
                    // DatabaseMigrations instead, so this never actually triggers and wipes the
                    // user's download history/queue again the way the 6->7 destructive fallback did.
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { Instance = it }
            }
        }
    }
}

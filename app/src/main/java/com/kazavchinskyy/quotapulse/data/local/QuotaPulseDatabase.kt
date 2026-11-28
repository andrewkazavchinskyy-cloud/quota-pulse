package com.kazavchinskyy.quotapulse.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [SubscriptionEntity::class],
    version = 2,
    exportSchema = false,
)
abstract class QuotaPulseDatabase : RoomDatabase() {
    abstract fun subscriptionDao(): SubscriptionDao

    companion object {
        @Volatile
        private var instance: QuotaPulseDatabase? = null

        /** v1 seeded cards with Russian tags (Л = personal, Р = work); English UI uses P / W. Only those exact seed values change. */
        val ENGLISH_TAGS = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "UPDATE subscriptions SET shortTag = CASE shortTag " +
                        "WHEN 'Л' THEN 'P' WHEN 'Р' THEN 'W' WHEN 'Л1' THEN 'P1' WHEN 'Л2' THEN 'P2' END " +
                        "WHERE shortTag IN ('Л', 'Р', 'Л1', 'Л2')"
                )
            }
        }

        fun getInstance(context: Context): QuotaPulseDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    QuotaPulseDatabase::class.java,
                    "quota_pulse.db",
                ).addMigrations(ENGLISH_TAGS).build().also { instance = it }
            }
    }
}

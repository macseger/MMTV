package com.example.mmtv.database

import android.content.Context
import java.lang.ref.WeakReference
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.sync.Mutex
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.mmtv.model.MediaType

@Database(entities = [MediaEntity::class, EpgEntity::class, ChannelEntity::class, PiconEntity::class, SavedFavorite::class, CategorySync::class], version = 18, exportSchema = false)
@TypeConverters(MediaConverters::class)
abstract class MediaDatabase : RoomDatabase() {
    val syncMutex = Mutex()
    val catalogProgress = com.example.mmtv.repository.CatalogProgress()
    abstract fun mediaDao(): MediaDao

    companion object {
        private val instances = mutableMapOf<String, WeakReference<MediaDatabase>>()

        @OptIn(androidx.room.ExperimentalRoomApi::class)
        @Synchronized
        fun getDatabase(context: Context, suffix: String): MediaDatabase {
            instances.entries.removeAll { it.value.get() == null }
            instances[suffix]?.get()?.let { return it }
            return Room.databaseBuilder(
                    context.applicationContext,
                    MediaDatabase::class.java,
                    "mmtv_database$suffix"
                )
                .addMigrations(MIGRATION_12_13)
                .addMigrations(MIGRATION_13_14)
                .addMigrations(MIGRATION_14_15)
                .addMigrations(MIGRATION_15_16)
                .addMigrations(MIGRATION_16_17, MIGRATION_17_18)
                .setAutoCloseTimeout(1, TimeUnit.MINUTES)
                .build().also { instances[suffix] = WeakReference(it) }
        }

        private val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(CategorySync.CREATE)
            }
        }

        // Room wraps the upgrade in a transaction. Keep the v16 rows intact until import succeeds.
        private val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(FavoriteStorage.CREATE)
                database.execSQL(FavoriteStorage.IMPORT)
            }
        }

        private val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE media_items ADD COLUMN resolvedIcon TEXT")
            }
        }

        private val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("CREATE INDEX IF NOT EXISTS index_media_items_type_categoryId_itemOrder ON media_items(type, categoryId, itemOrder)")
                database.execSQL("CREATE INDEX IF NOT EXISTS index_media_items_isFavorite_favoriteDate ON media_items(isFavorite, favoriteDate)")
                database.execSQL("CREATE INDEX IF NOT EXISTS index_media_items_addedDate ON media_items(addedDate)")
            }
        }

        private val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE media_items ADD COLUMN serverChannelNumber INTEGER")
            }
        }

        private val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE media_items ADD COLUMN tvArchive INTEGER")
                database.execSQL("ALTER TABLE media_items ADD COLUMN tvArchiveDuration INTEGER")
            }
        }
    }
}

class MediaConverters {
    @TypeConverter
    fun fromMediaType(value: MediaType): String = value.name

    @TypeConverter
    fun toMediaType(value: String): MediaType = try {
        MediaType.valueOf(value)
    } catch (e: Exception) {
        MediaType.MOVIE
    }
}

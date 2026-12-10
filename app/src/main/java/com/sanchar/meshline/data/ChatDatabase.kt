package com.sanchar.meshline.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "messages",
    indices = [Index(value = ["createdAt"]), Index(value = ["authorId"])]
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val authorId: String,
    val username: String,
    val displayName: String,
    val body: String,
    val createdAt: Long,
    val hopsLeft: Int
)

@Entity(
    tableName = "seen_messages",
    indices = [Index(value = ["seenAt"])]
)
data class SeenMessageEntity(
    @PrimaryKey val id: String,
    val seenAt: Long
)

@Entity(tableName = "profiles")
data class ProfileEntity(
    @PrimaryKey val userId: String,
    val username: String,
    val displayName: String,
    val bio: String,
    val lastSeenAt: Long
)

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages ORDER BY createdAt ASC, id ASC")
    fun observeMessages(): Flow<List<MessageEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMessage(message: MessageEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSeenMessage(seen: SeenMessageEntity): Long

    @Transaction
    suspend fun insertMessageIfUnseen(message: MessageEntity): Boolean {
        val seenInserted = insertSeenMessage(SeenMessageEntity(message.id, System.currentTimeMillis()))
        if (seenInserted == -1L) return false
        val messageInserted = insertMessage(message)
        return messageInserted != -1L
    }

    @Query("SELECT * FROM messages ORDER BY createdAt DESC, id DESC LIMIT :limit")
    suspend fun latestMessages(limit: Int): List<MessageEntity>

    @Query("SELECT * FROM messages ORDER BY createdAt DESC, id DESC LIMIT 1200")
    suspend fun allMessagesNewestFirst(): List<MessageEntity>

    @Query("DELETE FROM messages WHERE id NOT IN (SELECT id FROM messages ORDER BY createdAt DESC, id DESC LIMIT 1200)")
    suspend fun trimMessages()

    @Query("DELETE FROM seen_messages WHERE id NOT IN (SELECT id FROM seen_messages ORDER BY seenAt DESC, id DESC LIMIT 50000)")
    suspend fun trimSeenMessages()
}

@Dao
interface ProfileDao {
    @Upsert
    suspend fun upsert(profile: ProfileEntity)

    @Query("SELECT * FROM profiles WHERE userId = :userId LIMIT 1")
    suspend fun getProfile(userId: String): ProfileEntity?

    @Query("SELECT * FROM profiles ORDER BY lastSeenAt DESC LIMIT 500")
    suspend fun allProfiles(): List<ProfileEntity>

    @Query("DELETE FROM profiles WHERE userId NOT IN (SELECT userId FROM profiles ORDER BY lastSeenAt DESC LIMIT 500)")
    suspend fun trimProfiles()
}

@Database(
    entities = [MessageEntity::class, SeenMessageEntity::class, ProfileEntity::class],
    version = 2,
    exportSchema = false
)
abstract class ChatDatabase : RoomDatabase() {
    abstract fun messageDao(): MessageDao
    abstract fun profileDao(): ProfileDao

    companion object {
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS `seen_messages` (" +
                        "`id` TEXT NOT NULL, `seenAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`id`))"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_seen_messages_seenAt` " +
                        "ON `seen_messages` (`seenAt`)"
                )
                database.execSQL(
                    "INSERT OR IGNORE INTO `seen_messages` (`id`, `seenAt`) " +
                        "SELECT `id`, `createdAt` FROM `messages`"
                )
            }
        }

        @Volatile
        private var instance: ChatDatabase? = null

        fun get(context: Context): ChatDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                ChatDatabase::class.java,
                "meshline.db"
            ).addMigrations(MIGRATION_1_2).build().also { instance = it }
        }
    }
}

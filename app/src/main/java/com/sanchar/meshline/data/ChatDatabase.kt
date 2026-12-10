package com.sanchar.meshline.data

import android.content.Context
import androidx.room.Dao
import androidx.room.ColumnInfo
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
    val hopsLeft: Int,
    val attachmentId: String? = null,
    val attachmentType: String? = null,
    @ColumnInfo(defaultValue = "0") val attachmentReady: Boolean = false
)

@Entity(tableName = "deleted_messages", indices = [Index(value = ["deletedAt"])])
data class DeletedMessageEntity(
    @PrimaryKey val messageId: String,
    val authorId: String,
    val deletedAt: Long,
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

    @Query("SELECT * FROM deleted_messages WHERE messageId = :messageId LIMIT 1")
    suspend fun getDeletedMessage(messageId: String): DeletedMessageEntity?

    @Query("SELECT * FROM messages WHERE id = :messageId LIMIT 1")
    suspend fun getMessage(messageId: String): MessageEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertDeletedMessage(deleted: DeletedMessageEntity): Long

    @Query("DELETE FROM messages WHERE id = :messageId")
    suspend fun deleteMessage(messageId: String)

    @Query("UPDATE messages SET attachmentReady = 1 WHERE attachmentId = :attachmentId")
    suspend fun markAttachmentReady(attachmentId: String)

    @Query("SELECT * FROM deleted_messages ORDER BY deletedAt DESC LIMIT :limit")
    suspend fun deletedMessagesNewestFirst(limit: Int): List<DeletedMessageEntity>

    @Query("DELETE FROM deleted_messages WHERE messageId NOT IN (SELECT messageId FROM deleted_messages ORDER BY deletedAt DESC LIMIT 50000)")
    suspend fun trimDeletedMessages()

    @Transaction
    suspend fun insertMessageIfUnseen(message: MessageEntity): Boolean {
        if (getDeletedMessage(message.id) != null) return false
        val seenInserted = insertSeenMessage(SeenMessageEntity(message.id, System.currentTimeMillis()))
        if (seenInserted == -1L) return false
        val messageInserted = insertMessage(message)
        return messageInserted != -1L
    }

    @Transaction
    suspend fun deleteOwnMessage(messageId: String, authorId: String, deletedAt: Long, hopsLeft: Int): DeletedMessageEntity? {
        val message = getMessage(messageId) ?: return null
        if (message.authorId != authorId) return null
        val tombstone = DeletedMessageEntity(messageId, authorId, deletedAt, hopsLeft)
        insertDeletedMessage(tombstone)
        deleteMessage(messageId)
        return tombstone
    }

    @Transaction
    suspend fun applyRemoteDeletion(tombstone: DeletedMessageEntity): Boolean {
        val existingDelete = getDeletedMessage(tombstone.messageId)
        if (existingDelete != null && existingDelete.authorId != tombstone.authorId) return false
        val existingMessage = getMessage(tombstone.messageId)
        if (existingMessage != null && existingMessage.authorId != tombstone.authorId) return false
        val inserted = insertDeletedMessage(tombstone)
        deleteMessage(tombstone.messageId)
        return inserted != -1L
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
    entities = [MessageEntity::class, SeenMessageEntity::class, DeletedMessageEntity::class, ProfileEntity::class],
    version = 4,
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

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS `deleted_messages` (" +
                        "`messageId` TEXT NOT NULL, `authorId` TEXT NOT NULL, " +
                        "`deletedAt` INTEGER NOT NULL, `hopsLeft` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`messageId`))"
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_deleted_messages_deletedAt` " +
                        "ON `deleted_messages` (`deletedAt`)"
                )
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE `messages` ADD COLUMN `attachmentId` TEXT")
                database.execSQL("ALTER TABLE `messages` ADD COLUMN `attachmentType` TEXT")
                database.execSQL("ALTER TABLE `messages` ADD COLUMN `attachmentReady` INTEGER NOT NULL DEFAULT 0")
            }
        }

        @Volatile
        private var instance: ChatDatabase? = null

        fun get(context: Context): ChatDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                ChatDatabase::class.java,
                "meshline.db"
            ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4).build().also { instance = it }
        }
    }
}

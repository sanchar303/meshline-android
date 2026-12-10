package com.sanchar.meshline.data

import java.util.concurrent.atomic.AtomicInteger

class ChatRepository(
    private val messageDao: MessageDao,
    private val profileDao: ProfileDao
) {
    val messages = messageDao.observeMessages()
    private val messageTrimCounter = AtomicInteger(0)
    private val seenTrimCounter = AtomicInteger(0)
    private val profileTrimCounter = AtomicInteger(0)

    suspend fun addMessage(message: MessageEntity): Boolean {
        if (message.body.isBlank() || message.body.length > MAX_MESSAGE_LENGTH) return false
        val inserted = messageDao.insertMessageIfUnseen(message)
        if (!inserted) return false

        // Keep routine message inserts light; compact the tables periodically instead of sorting
        // the retained history and de-duplication ledger on every incoming packet.
        if (messageTrimCounter.incrementAndGet() >= 32) {
            messageTrimCounter.set(0)
            messageDao.trimMessages()
        }
        if (seenTrimCounter.incrementAndGet() >= 128) {
            seenTrimCounter.set(0)
            messageDao.trimSeenMessages()
        }
        return true
    }

    suspend fun latestMessages(limit: Int = SYNC_BATCH_SIZE): List<MessageEntity> =
        messageDao.latestMessages(limit).asReversed()

    suspend fun allMessagesNewestFirst(): List<MessageEntity> =
        messageDao.allMessagesNewestFirst()

    /** Saves only actual public-profile changes, allowing profiles to be safely relayed without loops. */
    suspend fun saveProfile(profile: ProfileEntity): Boolean {
        if (profile.userId.isBlank() || !profile.username.matches(Regex(USERNAME_PATTERN))) return false
        if (profile.displayName.trim().length !in 2..32 || profile.bio.length > 100) return false

        val previous = profileDao.getProfile(profile.userId)
        if (previous != null && profile.lastSeenAt < previous.lastSeenAt) return false

        val changed = previous == null ||
            previous.username != profile.username ||
            previous.displayName != profile.displayName ||
            previous.bio != profile.bio
        if (!changed) {
            if (previous != null && profile.lastSeenAt > previous.lastSeenAt) {
                profileDao.upsert(profile)
            }
            return false
        }

        profileDao.upsert(profile)
        if (profileTrimCounter.incrementAndGet() >= 64) {
            profileTrimCounter.set(0)
            profileDao.trimProfiles()
        }
        return true
    }

    suspend fun getProfile(userId: String): ProfileEntity? = profileDao.getProfile(userId)

    suspend fun allProfiles(): List<ProfileEntity> = profileDao.allProfiles()

    companion object {
        const val MAX_MESSAGE_LENGTH = 320
        const val SYNC_BATCH_SIZE = 2
        const val MESSAGE_RETENTION = 1200
    }
}

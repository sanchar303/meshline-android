package com.sanchar.meshline.mesh

import android.util.Base64
import com.sanchar.meshline.data.DeletedMessageEntity
import com.sanchar.meshline.data.MessageEntity
import com.sanchar.meshline.data.ProfileEntity
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets

private const val PROTOCOL_VERSION = 1

/** One small image piece; pieces are independently relayed and reassembled on each phone. */
data class AttachmentChunk(
    val attachmentId: String,
    val index: Int,
    val total: Int,
    val mimeType: String,
    val bytes: ByteArray,
    val hopsLeft: Int
)

data class DecodedPacket(
    val type: String,
    val messages: List<MessageEntity> = emptyList(),
    val profile: ProfileEntity? = null,
    val profiles: List<ProfileEntity> = emptyList(),
    val deletions: List<DeletedMessageEntity> = emptyList(),
    val attachmentChunk: AttachmentChunk? = null
)

object MeshProtocol {
    fun encodeMessage(message: MessageEntity): ByteArray = JSONObject()
        .put("v", PROTOCOL_VERSION)
        .put("type", "message")
        .put("message", messageToJson(message))
        .toString()
        .toByteArray(StandardCharsets.UTF_8)

    fun encodeSync(messages: List<MessageEntity>): ByteArray {
        val array = JSONArray()
        messages.forEach { array.put(messageToJson(it)) }
        return JSONObject()
            .put("v", PROTOCOL_VERSION)
            .put("type", "sync")
            .put("messages", array)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)
    }

    fun encodeDelete(deletion: DeletedMessageEntity): ByteArray = JSONObject()
        .put("v", PROTOCOL_VERSION)
        .put("type", "delete")
        .put("deletion", deletionToJson(deletion))
        .toString()
        .toByteArray(StandardCharsets.UTF_8)

    fun encodeDeletes(deletions: List<DeletedMessageEntity>): ByteArray {
        val array = JSONArray()
        deletions.forEach { array.put(deletionToJson(it)) }
        return JSONObject()
            .put("v", PROTOCOL_VERSION)
            .put("type", "deletes")
            .put("deletions", array)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)
    }

    fun encodeProfile(profile: ProfileEntity): ByteArray = JSONObject()
        .put("v", PROTOCOL_VERSION)
        .put("type", "profile")
        .put("profile", profileToJson(profile))
        .toString()
        .toByteArray(StandardCharsets.UTF_8)

    fun encodeProfiles(profiles: List<ProfileEntity>): ByteArray {
        val array = JSONArray()
        profiles.forEach { array.put(profileToJson(it)) }
        return JSONObject()
            .put("v", PROTOCOL_VERSION)
            .put("type", "profiles")
            .put("profiles", array)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)
    }

    fun encodeAttachmentChunk(chunk: AttachmentChunk): ByteArray = JSONObject()
        .put("v", PROTOCOL_VERSION)
        .put("type", "attachment")
        .put("attachmentId", chunk.attachmentId)
        .put("index", chunk.index)
        .put("total", chunk.total)
        .put("mimeType", chunk.mimeType)
        .put("data", Base64.encodeToString(chunk.bytes, Base64.NO_WRAP))
        .put("hopsLeft", chunk.hopsLeft)
        .toString()
        .toByteArray(StandardCharsets.UTF_8)

    fun decode(bytes: ByteArray): DecodedPacket? = runCatching {
        val root = JSONObject(String(bytes, StandardCharsets.UTF_8))
        if (root.optInt("v", -1) != PROTOCOL_VERSION) return null
        when (root.optString("type")) {
            "message" -> {
                val message = parseMessage(root.getJSONObject("message"))
                DecodedPacket("message", listOf(message))
            }
            "sync" -> {
                val array = root.optJSONArray("messages") ?: JSONArray()
                val messages = buildList {
                    for (index in 0 until array.length()) {
                        val item = array.optJSONObject(index) ?: continue
                        runCatching { add(parseMessage(item)) }
                    }
                }
                DecodedPacket("sync", messages)
            }
            "delete" -> DecodedPacket(
                "delete",
                deletions = listOf(parseDeletion(root.getJSONObject("deletion")))
            )
            "deletes" -> {
                val array = root.optJSONArray("deletions") ?: JSONArray()
                val deletions = buildList {
                    for (index in 0 until array.length()) {
                        val item = array.optJSONObject(index) ?: continue
                        runCatching { add(parseDeletion(item)) }
                    }
                }
                DecodedPacket("deletes", deletions = deletions)
            }
            "profile" -> {
                val profile = parseProfile(root.getJSONObject("profile"))
                DecodedPacket("profile", profile = profile)
            }
            "profiles" -> {
                val array = root.optJSONArray("profiles") ?: JSONArray()
                val profiles = buildList {
                    for (index in 0 until array.length()) {
                        val item = array.optJSONObject(index) ?: continue
                        runCatching { add(parseProfile(item)) }
                    }
                }
                DecodedPacket("profiles", profiles = profiles)
            }
            "attachment" -> DecodedPacket(
                type = "attachment",
                attachmentChunk = parseAttachmentChunk(root)
            )
            else -> null
        }
    }.getOrNull()

    private fun profileToJson(profile: ProfileEntity): JSONObject = JSONObject()
        .put("userId", profile.userId)
        .put("username", profile.username)
        .put("displayName", profile.displayName)
        .put("bio", profile.bio)
        .put("lastSeenAt", profile.lastSeenAt)

    private fun parseProfile(item: JSONObject): ProfileEntity = ProfileEntity(
        userId = item.getString("userId").take(64),
        username = item.getString("username").take(20),
        displayName = item.optString("displayName", "Unknown").take(32),
        bio = item.optString("bio", "").take(100),
        lastSeenAt = item.optLong("lastSeenAt", System.currentTimeMillis()).coerceIn(
            946684800000L,
            System.currentTimeMillis() + 86_400_000L
        )
    )

    private fun messageToJson(message: MessageEntity): JSONObject {
        val json = JSONObject()
            .put("id", message.id)
            .put("authorId", message.authorId)
            .put("username", message.username)
            .put("displayName", message.displayName)
            .put("body", message.body)
            .put("createdAt", message.createdAt)
            .put("hopsLeft", message.hopsLeft)
        message.attachmentId?.let { json.put("attachmentId", it) }
        message.attachmentType?.let { json.put("attachmentType", it) }
        return json
    }

    private fun parseMessage(item: JSONObject): MessageEntity {
        val body = item.optString("body", "").take(320)
        val attachmentId = item.optString("attachmentId").takeIf { it.isNotBlank() }
        require(body.isNotBlank() || attachmentId != null)
        return MessageEntity(
            id = item.getString("id").take(64),
            authorId = item.getString("authorId").take(64),
            username = item.getString("username").take(20),
            displayName = item.optString("displayName", "Unknown").take(32),
            body = body,
            createdAt = item.optLong("createdAt", System.currentTimeMillis()).coerceIn(
                946684800000L,
                System.currentTimeMillis() + 86_400_000L
            ),
            hopsLeft = item.optInt("hopsLeft", 64).coerceIn(0, 64),
            attachmentId = attachmentId,
            attachmentType = item.optString("attachmentType").takeIf { it.isNotBlank() },
            attachmentReady = false
        )
    }

    private fun deletionToJson(deletion: DeletedMessageEntity): JSONObject = JSONObject()
        .put("messageId", deletion.messageId)
        .put("authorId", deletion.authorId)
        .put("deletedAt", deletion.deletedAt)
        .put("hopsLeft", deletion.hopsLeft)

    private fun parseDeletion(item: JSONObject): DeletedMessageEntity = DeletedMessageEntity(
        messageId = item.getString("messageId").take(64),
        authorId = item.getString("authorId").take(64),
        deletedAt = item.optLong("deletedAt", System.currentTimeMillis()).coerceIn(
            946684800000L,
            System.currentTimeMillis() + 86_400_000L
        ),
        hopsLeft = item.optInt("hopsLeft", 64).coerceIn(0, 64)
    )

    private fun parseAttachmentChunk(item: JSONObject): AttachmentChunk {
        val id = item.getString("attachmentId").take(64)
        require(id.matches(Regex("^[a-fA-F0-9-]{36}$")))
        val index = item.getInt("index")
        val total = item.getInt("total")
        require(total in 1..32 && index in 0 until total)
        val mimeType = item.optString("mimeType", "image/jpeg")
        require(mimeType == "image/jpeg")
        val data = Base64.decode(item.getString("data"), Base64.DEFAULT)
        require(data.isNotEmpty() && data.size <= 1800)
        return AttachmentChunk(
            attachmentId = id,
            index = index,
            total = total,
            mimeType = mimeType,
            bytes = data,
            hopsLeft = item.optInt("hopsLeft", 64).coerceIn(0, 64)
        )
    }
}

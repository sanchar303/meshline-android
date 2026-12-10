package com.sanchar.meshline.mesh

import com.sanchar.meshline.data.MessageEntity
import com.sanchar.meshline.data.ProfileEntity
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets

private const val PROTOCOL_VERSION = 1

data class DecodedPacket(
    val type: String,
    val messages: List<MessageEntity> = emptyList(),
    val profile: ProfileEntity? = null,
    val profiles: List<ProfileEntity> = emptyList()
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

    private fun messageToJson(message: MessageEntity): JSONObject = JSONObject()
        .put("id", message.id)
        .put("authorId", message.authorId)
        .put("username", message.username)
        .put("displayName", message.displayName)
        .put("body", message.body)
        .put("createdAt", message.createdAt)
        .put("hopsLeft", message.hopsLeft)

    private fun parseMessage(item: JSONObject): MessageEntity {
        val body = item.getString("body").take(320)
        require(body.isNotBlank())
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
            hopsLeft = item.optInt("hopsLeft", 64).coerceIn(0, 64)
        )
    }
}

package com.sanchar.meshline.data

import android.content.Context
import java.util.UUID

const val USERNAME_PATTERN = "^[a-zA-Z0-9_]{3,20}$"

data class UserProfile(
    val userId: String,
    val username: String,
    val displayName: String,
    val bio: String
) {
    fun toEntity(): ProfileEntity = ProfileEntity(
        userId = userId,
        username = username,
        displayName = displayName,
        bio = bio,
        lastSeenAt = System.currentTimeMillis()
    )
}

class ProfileStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        "meshline_profile",
        Context.MODE_PRIVATE
    )

    @Synchronized
    fun getProfile(): UserProfile? {
        val username = preferences.getString(KEY_USERNAME, null) ?: return null
        val userId = preferences.getString(KEY_USER_ID, null) ?: return null
        return UserProfile(
            userId = userId,
            username = username,
            displayName = preferences.getString(KEY_DISPLAY_NAME, username) ?: username,
            bio = preferences.getString(KEY_BIO, "") ?: ""
        )
    }

    /** Username is written only when no profile exists. It is intentionally immutable in-app. */
    @Synchronized
    fun createProfile(usernameInput: String, displayNameInput: String): UserProfile? {
        if (getProfile() != null) return null
        val username = usernameInput.trim().removePrefix("@").lowercase()
        val displayName = displayNameInput.trim()
        if (!username.matches(Regex(USERNAME_PATTERN))) return null
        if (displayName.length !in 2..32) return null

        val profile = UserProfile(
            userId = UUID.randomUUID().toString(),
            username = username,
            displayName = displayName,
            bio = ""
        )
        preferences.edit()
            .putString(KEY_USER_ID, profile.userId)
            .putString(KEY_USERNAME, profile.username)
            .putString(KEY_DISPLAY_NAME, profile.displayName)
            .putString(KEY_BIO, profile.bio)
            .apply()
        return profile
    }

    @Synchronized
    fun updateProfile(displayNameInput: String, bioInput: String): UserProfile? {
        val old = getProfile() ?: return null
        val displayName = displayNameInput.trim()
        val bio = bioInput.trim().take(100)
        if (displayName.length !in 2..32) return null
        preferences.edit()
            .putString(KEY_DISPLAY_NAME, displayName)
            .putString(KEY_BIO, bio)
            .apply()
        return old.copy(displayName = displayName, bio = bio)
    }

    companion object {
        private const val KEY_USER_ID = "user_id"
        private const val KEY_USERNAME = "username"
        private const val KEY_DISPLAY_NAME = "display_name"
        private const val KEY_BIO = "bio"
    }
}

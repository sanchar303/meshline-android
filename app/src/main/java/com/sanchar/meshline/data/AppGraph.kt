package com.sanchar.meshline.data

import android.content.Context

object AppGraph {
    @Volatile
    private var initialized = false

    lateinit var database: ChatDatabase
        private set
    lateinit var repository: ChatRepository
        private set
    lateinit var profileStore: ProfileStore
        private set

    fun initialize(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val appContext = context.applicationContext
            database = ChatDatabase.get(appContext)
            repository = ChatRepository(database.messageDao(), database.profileDao())
            profileStore = ProfileStore(appContext)
            initialized = true
        }
    }
}

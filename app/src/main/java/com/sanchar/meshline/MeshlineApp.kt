package com.sanchar.meshline

import android.app.Application
import com.sanchar.meshline.data.AppGraph

class MeshlineApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppGraph.initialize(this)
    }
}

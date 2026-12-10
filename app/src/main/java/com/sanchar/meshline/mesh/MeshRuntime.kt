package com.sanchar.meshline.mesh

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class MeshState(
    val active: Boolean = false,
    val status: String = "Mesh paused",
    val nearbyPeers: Int = 0
)

object MeshRuntime {
    private val mutableState = MutableStateFlow(MeshState())
    val state: StateFlow<MeshState> = mutableState.asStateFlow()

    fun update(active: Boolean, status: String, nearbyPeers: Int = mutableState.value.nearbyPeers) {
        mutableState.value = MeshState(
            active = active,
            status = status,
            nearbyPeers = nearbyPeers.coerceAtLeast(0)
        )
    }

    fun updatePeers(count: Int) {
        mutableState.value = mutableState.value.copy(nearbyPeers = count.coerceAtLeast(0))
    }
}

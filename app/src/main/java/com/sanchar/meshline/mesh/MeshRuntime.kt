package com.sanchar.meshline.mesh

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class MeshState(
    val active: Boolean = false,
    val status: String = "Mesh paused",
    /** Distinct Meshline advertisers seen in the last discovery window. */
    val nearbyPeers: Int = 0,
    /** Nearby Connections peer links currently ready for exchanging packets. */
    val connectedPeers: Int = 0
)

object MeshRuntime {
    private val mutableState = MutableStateFlow(MeshState())
    val state: StateFlow<MeshState> = mutableState.asStateFlow()

    fun update(
        active: Boolean,
        status: String,
        nearbyPeers: Int = if (active) mutableState.value.nearbyPeers else 0,
        connectedPeers: Int = if (active) mutableState.value.connectedPeers else 0
    ) {
        mutableState.value = MeshState(
            active = active,
            status = status,
            nearbyPeers = nearbyPeers.coerceAtLeast(0),
            connectedPeers = connectedPeers.coerceAtLeast(0)
        )
    }

    fun updatePeers(count: Int) {
        mutableState.value = mutableState.value.copy(
            nearbyPeers = count.coerceAtLeast(0),
            connectedPeers = count.coerceAtLeast(0)
        )
    }
}

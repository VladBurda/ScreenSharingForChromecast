package io.github.vladburda.chromecastshare

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface ShareState {
    /** `message` says why sharing ended, unless the user ended it on the phone. */
    data class Idle(val message: String? = null) : ShareState

    data object Starting : ShareState

    data class Live(val device: String, val withSound: Boolean) : ShareState

    companion object {
        private val state = MutableStateFlow<ShareState>(Idle())
        val current: StateFlow<ShareState> = state.asStateFlow()

        fun set(value: ShareState) {
            state.value = value
        }
    }
}

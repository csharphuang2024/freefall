package io.github.colonelpanic8.freefall.data

sealed interface ModelImportState {
    data object Idle : ModelImportState

    data class Busy(
        val progress: Float? = null,
    ) : ModelImportState

    data class Done(
        val name: String,
    ) : ModelImportState

    data class Failed(
        val message: String,
    ) : ModelImportState
}

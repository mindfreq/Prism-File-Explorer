package com.raival.compose.file.explorer.screen.main.startup

import com.google.gson.annotations.SerializedName
import com.raival.compose.file.explorer.common.emptyString
import java.util.UUID

data class StartupTabs(
    @SerializedName("tabs") val tabs: List<StartupTab>
) {
    companion object {
        fun default() = StartupTabs(arrayListOf(StartupTab(StartupTabType.HOME)))
    }
}

data class StartupTab(
    @SerializedName("type") val type: StartupTabType,
    @SerializedName("extra") val extra: String = emptyString,
    @SerializedName("id") var id: UUID = UUID.randomUUID()
)

enum class StartupTabType {
    @SerializedName("HOME") HOME,
    @SerializedName("APPS") APPS,
    @SerializedName("FILES") FILES
}

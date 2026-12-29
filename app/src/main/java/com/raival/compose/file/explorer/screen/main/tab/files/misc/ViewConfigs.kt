package com.raival.compose.file.explorer.screen.main.tab.files.misc

import com.google.gson.annotations.SerializedName
import com.raival.compose.file.explorer.App.Companion.globalClass

data class ViewConfigs(
    @SerializedName("viewType") val viewType: ViewType = ViewType.LIST,
    @SerializedName("columnCount") val columnCount: Int = 1,
    @SerializedName("cropThumbnails") val cropThumbnails: Boolean = false,
    @SerializedName("galleryMode") val galleryMode: Boolean = false,
    @SerializedName("hideMediaNames") val hideMediaNames: Boolean = false,
    @SerializedName("itemSize") val itemSize: Int = globalClass.preferencesManager.itemSize
)

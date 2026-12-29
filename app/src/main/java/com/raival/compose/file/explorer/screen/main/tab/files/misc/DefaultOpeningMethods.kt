package com.raival.compose.file.explorer.screen.main.tab.files.misc

import com.google.gson.annotations.SerializedName

data class DefaultOpeningMethods(
    @SerializedName("openingMethods") val openingMethods: List<OpeningMethod> = listOf()
)

data class OpeningMethod(
    @SerializedName("extension") val extension: String,
    @SerializedName("packageName") val packageName: String,
    @SerializedName("className") val className: String
)

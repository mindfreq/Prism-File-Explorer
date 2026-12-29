package com.raival.compose.file.explorer.screen.main.tab.files.misc

import com.google.gson.annotations.SerializedName
import com.raival.compose.file.explorer.screen.main.tab.files.misc.SortingMethod.SORT_BY_NAME

data class FileSortingPrefs(
    @SerializedName("sortMethod") val sortMethod: Int = SORT_BY_NAME,
    @SerializedName("showFoldersFirst") val showFoldersFirst: Boolean = true,
    @SerializedName("reverseSorting") val reverseSorting: Boolean = false,
    @SerializedName("applyForThisFileOnly") val applyForThisFileOnly: Boolean = true
)

package com.raival.compose.file.explorer.screen.textEditor.holder

import com.google.gson.annotations.SerializedName
import com.raival.compose.file.explorer.common.emptyString

data class SymbolHolder(
    @SerializedName("label") var label: String,
    @SerializedName("onClick") var onClick: String = label,
    @SerializedName("onClickLength") var onClickLength: Int = -1,
    @SerializedName("onLongClick") var onLongClick: String = emptyString,
    @SerializedName("onLongClickLength") var onLongClickLength: Int = -1,
    @SerializedName("onSelectionStart") var onSelectionStart: String = emptyString,
    @SerializedName("onSelectionEnd") var onSelectionEnd: String = emptyString,
)

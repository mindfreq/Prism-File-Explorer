package com.raival.compose.file.explorer.screen.main.tab.home.data

import com.raival.compose.file.explorer.App.Companion.globalClass
import com.raival.compose.file.explorer.R
import com.google.gson.annotations.SerializedName
import kotlinx.serialization.Serializable

object HomeSectionIds {
    const val RECENT_FILES = "recent_files"
    const val CATEGORIES = "categories"
    const val STORAGE = "storage"
    const val BOOKMARKS = "bookmarks"
    const val PINNED_FILES = "pinned_files"
    const val RECYCLE_BIN = "recycle_bin"
    const val JUMP_TO_PATH = "jump_to_path"
}

fun getDefaultHomeLayout(minimalLayout: Boolean = false) = HomeLayout(
    listOf(
        HomeSectionConfig(
            id = HomeSectionIds.RECENT_FILES,
            type = HomeSectionType.RECENT_FILES,
            title = globalClass.getString(R.string.recent_files),
            isEnabled = !minimalLayout,
            order = 0
        ),
        HomeSectionConfig(
            id = HomeSectionIds.CATEGORIES,
            type = HomeSectionType.CATEGORIES,
            title = globalClass.getString(R.string.categories),
            isEnabled = !minimalLayout,
            order = 1
        ),
        HomeSectionConfig(
            id = HomeSectionIds.STORAGE,
            type = HomeSectionType.STORAGE,
            title = globalClass.getString(R.string.storage),
            isEnabled = true,
            order = 2
        ),
        HomeSectionConfig(
            id = HomeSectionIds.BOOKMARKS,
            type = HomeSectionType.BOOKMARKS,
            title = globalClass.getString(R.string.bookmarks),
            isEnabled = !minimalLayout,
            order = 3
        ),
        HomeSectionConfig(
            id = HomeSectionIds.PINNED_FILES,
            type = HomeSectionType.PINNED_FILES,
            title = globalClass.getString(R.string.pinned_files),
            isEnabled = !minimalLayout,
            order = 4
        ),
        HomeSectionConfig(
            id = HomeSectionIds.RECYCLE_BIN,
            type = HomeSectionType.RECYCLE_BIN,
            title = globalClass.getString(R.string.recycle_bin),
            isEnabled = !minimalLayout,
            order = 5
        ),
        HomeSectionConfig(
            id = HomeSectionIds.JUMP_TO_PATH,
            type = HomeSectionType.JUMP_TO_PATH,
            title = globalClass.getString(R.string.jump_to_path),
            isEnabled = !minimalLayout,
            order = 6
        )
    )
)

@Serializable
data class HomeLayout(
    @SerializedName("sections") private val sections: List<HomeSectionConfig>
) {
    // Adds missing sections for backward compatibility with older saved layouts
    fun getSections(): List<HomeSectionConfig> {
        // Gson can leave sections null for JSON written by another build.
        @Suppress("UNCHECKED_CAST")
        if ((sections as List<*>?) == null) return getDefaultHomeLayout().getSections()
        // Add Pinned Files if missing (for layouts saved before v1.3.2)
        if (sections.find { it.id == HomeSectionIds.PINNED_FILES } == null) {
            return sections.plus(
                HomeSectionConfig(
                    id = HomeSectionIds.PINNED_FILES,
                    type = HomeSectionType.PINNED_FILES,
                    title = globalClass.getString(R.string.pinned_files),
                    isEnabled = true,
                    order = sections.maxOfOrNull { it.order }?.plus(1) ?: 0
                )
            )
        }
        return sections
    }
}

@Serializable
data class HomeSectionConfig(
    @SerializedName("id") val id: String,
    @SerializedName("type") val type: HomeSectionType,
    @SerializedName("title") val title: String,
    @SerializedName("isEnabled") val isEnabled: Boolean,
    @SerializedName("order") var order: Int
)

@Serializable
enum class HomeSectionType {
    @SerializedName("RECENT_FILES") RECENT_FILES,
    @SerializedName("CATEGORIES") CATEGORIES,
    @SerializedName("STORAGE") STORAGE,
    @SerializedName("BOOKMARKS") BOOKMARKS,
    @SerializedName("RECYCLE_BIN") RECYCLE_BIN,
    @SerializedName("JUMP_TO_PATH") JUMP_TO_PATH,
    @SerializedName("PINNED_FILES") PINNED_FILES
}
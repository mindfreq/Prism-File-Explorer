package com.raival.compose.file.explorer.screen.main.tab.files.task

import com.raival.compose.file.explorer.screen.main.tab.files.holder.ContentHolder

data class TaskContentItem(
    val content: ContentHolder,
    val relativePath: String,
    var status: TaskContentStatus,
    /** Resolved destination (local path or archive entry path), once known. */
    var destinationPath: String? = null,
    /** Human-readable reason when [status] is FAILED. */
    var failureMessage: String? = null
)

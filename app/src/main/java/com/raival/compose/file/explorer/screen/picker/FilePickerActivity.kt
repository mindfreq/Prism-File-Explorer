package com.raival.compose.file.explorer.screen.picker

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.raival.compose.file.explorer.base.BaseActivity
import com.raival.compose.file.explorer.common.ui.SafeSurface
import com.raival.compose.file.explorer.provider.StorageRoots
import com.raival.compose.file.explorer.provider.effectiveMimeFilters
import com.raival.compose.file.explorer.provider.isCanonicalPathContained
import com.raival.compose.file.explorer.provider.mimeMatchesAnyFilter
import com.raival.compose.file.explorer.theme.FileExplorerTheme
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * GET_CONTENT file picker, so Prism appears in other apps' upload choosers
 * alongside the system Files app (the DocumentsProvider covers
 * OPEN_DOCUMENT/CREATE_DOCUMENT; some apps still ask for GET_CONTENT).
 *
 * Starts at the internal storage root and navigates folders; back goes up
 * one folder, and back at the root cancels. Files not matching the
 * intent's type / `EXTRA_MIME_TYPES` are hidden (folders always show).
 * With `EXTRA_ALLOW_MULTIPLE`, files get checkboxes and a Done button;
 * otherwise tapping a file returns it immediately. Results are
 * `content://` URIs from the existing FileProvider authority
 * (`<package>.provider`, whose `root-path` entry covers shared storage),
 * returned in both `data` and `ClipData` with
 * [Intent.FLAG_GRANT_READ_URI_PERMISSION].
 *
 * Permission handling reuses [BaseActivity.checkPermissions]: without
 * storage access the existing grant screen shows, and skipping it (or
 * denying) ends with RESULT_CANCELED. No new permissions.
 *
 * Manifest entry required (coordinator-owned, not added here):
 * ```
 * <activity
 *     android:name=".screen.picker.FilePickerActivity"
 *     android:exported="true"
 *     android:label="Prism"
 *     android:theme="@style/Theme.FileExplorer"
 *     android:windowSoftInputMode="adjustResize">
 *     <intent-filter>
 *         <action android:name="android.intent.action.GET_CONTENT" />
 *         <category android:name="android.intent.category.DEFAULT" />
 *         <category android:name="android.intent.category.OPENABLE" />
 *         <data android:mimeType="MATCH_ALL_WILDCARD" />
 *     </intent-filter>
 * </activity>
 * ```
 * (MATCH_ALL_WILDCARD stands for the star-slash-star MIME wildcard, which
 * cannot be written literally inside this comment.)
 */
class FilePickerActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Default outcome; only a successful pick replaces this.
        setResult(RESULT_CANCELED)
        checkPermissions()
    }

    override fun onPermissionGranted() {
        showPicker()
    }

    private fun showPicker() {
        val sourceIntent = intent
        val mimeFilters = effectiveMimeFilters(
            intentType = sourceIntent?.type,
            extraMimeTypes = sourceIntent?.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)
        )
        val allowMultiple =
            sourceIntent?.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false) ?: false
        val rootDir = StorageRoots.primaryRoot(this).dir
        val hasAccess = StorageRoots.hasStorageAccess(this)

        setContent {
            FileExplorerTheme {
                SafeSurface {
                    if (!hasAccess) {
                        // Reached when the legacy permission request was
                        // denied (BaseActivity still calls back); explain
                        // and offer a clean cancel instead of an empty list.
                        NoStorageAccessContent(onCancel = { cancelAndFinish() })
                    } else {
                        FilePickerContent(
                            rootDir = rootDir,
                            mimeFilters = mimeFilters,
                            allowMultiple = allowMultiple,
                            onPick = { files -> returnFiles(files) },
                            onCancel = { cancelAndFinish() }
                        )
                    }
                }
            }
        }
    }

    private fun returnFiles(files: List<File>) {
        val picked = files.filter { it.isFile }
        if (picked.isEmpty()) {
            cancelAndFinish()
            return
        }
        val uris: List<Uri> = picked.map { file ->
            FileProvider.getUriForFile(this, "$packageName.provider", file)
        }
        val result = Intent().apply {
            setDataAndType(uris.first(), StorageRoots.mimeTypeForFile(picked.first()))
            clipData = ClipData.newUri(contentResolver, "Selected files", uris.first())
                .apply {
                    for (uri in uris.drop(1)) {
                        addItem(ClipData.Item(uri))
                    }
                }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        setResult(RESULT_OK, result)
        finish()
    }

    private fun cancelAndFinish() {
        setResult(RESULT_CANCELED)
        finish()
    }
}

@Composable
private fun NoStorageAccessContent(onCancel: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "Storage permission not granted. Open Prism and grant " +
                    "storage access, then try again.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            TextButton(onClick = onCancel, modifier = Modifier.padding(top = 16.dp)) {
                Text("Cancel")
            }
        }
    }
}

@Composable
private fun FilePickerContent(
    rootDir: File,
    mimeFilters: List<String>,
    allowMultiple: Boolean,
    onPick: (List<File>) -> Unit,
    onCancel: () -> Unit
) {
    var currentDir by remember { mutableStateOf(rootDir) }
    var entries by remember { mutableStateOf<List<File>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    val selectedPaths = remember { mutableStateListOf<String>() }

    LaunchedEffect(currentDir) {
        loading = true
        entries = withContext(Dispatchers.IO) {
            listPickerEntries(rootDir, currentDir, mimeFilters)
        }
        loading = false
    }

    fun goBack() {
        val parent = currentDir.parentFile
        if (parent != null && isWithinRoot(rootDir, parent) &&
            !isSameDirectory(currentDir, rootDir)
        ) {
            currentDir = parent
        } else {
            onCancel()
        }
    }

    BackHandler { goBack() }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { goBack() }) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back"
                )
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = if (isSameDirectory(currentDir, rootDir)) {
                        "Internal storage"
                    } else {
                        currentDir.name
                    },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = currentDir.absolutePath,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (allowMultiple) {
                TextButton(
                    onClick = { onPick(selectedPaths.map { File(it) }) },
                    enabled = selectedPaths.isNotEmpty()
                ) {
                    Text(
                        if (selectedPaths.isEmpty()) {
                            "Done"
                        } else {
                            "Done (${selectedPaths.size})"
                        }
                    )
                }
            }
        }
        HorizontalDivider()

        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            entries.isEmpty() -> Box(
                Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "No matching files here",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            else -> LazyColumn(Modifier.fillMaxSize()) {
                items(entries, key = { it.absolutePath }) { entry ->
                    PickerEntryRow(
                        entry = entry,
                        allowMultiple = allowMultiple,
                        selected = entry.absolutePath in selectedPaths,
                        onClick = {
                            when {
                                entry.isDirectory -> currentDir = entry
                                allowMultiple -> toggleSelection(selectedPaths, entry)
                                else -> onPick(listOf(entry))
                            }
                        },
                        onToggle = { toggleSelection(selectedPaths, entry) }
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun PickerEntryRow(
    entry: File,
    allowMultiple: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (entry.isDirectory) {
                Icons.Filled.Folder
            } else {
                Icons.AutoMirrored.Rounded.InsertDriveFile
            },
            contentDescription = null,
            modifier = Modifier.size(28.dp),
            tint = MaterialTheme.colorScheme.primary
        )
        Column(
            Modifier
                .weight(1f)
                .padding(start = 16.dp)
        ) {
            Text(
                text = entry.name,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (entry.isFile) {
                Text(
                    text = formatFileSize(entry.length()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (allowMultiple && entry.isFile) {
            Checkbox(checked = selected, onCheckedChange = { onToggle() })
        }
    }
}

private fun toggleSelection(selectedPaths: MutableList<String>, entry: File) {
    if (entry.absolutePath in selectedPaths) {
        selectedPaths.remove(entry.absolutePath)
    } else {
        selectedPaths.add(entry.absolutePath)
    }
}

/**
 * Folder contents for the picker: folders always shown, files only when
 * their MIME type matches [mimeFilters]. Entries whose canonical path
 * escapes the root (symlink to outside internal storage) are hidden, so
 * navigation can never leave the root.
 */
private fun listPickerEntries(
    rootDir: File,
    dir: File,
    mimeFilters: List<String>
): List<File> {
    val children = dir.listFiles()?.toList().orEmpty()
    return children
        .filter { child -> isWithinRoot(rootDir, child) }
        .filter { child ->
            child.isDirectory ||
                mimeMatchesAnyFilter(StorageRoots.mimeTypeForFile(child), mimeFilters)
        }
        .sortedWith(
            compareByDescending<File> { it.isDirectory }
                .thenBy { it.name.lowercase() }
        )
}

private fun isWithinRoot(rootDir: File, file: File): Boolean = try {
    isCanonicalPathContained(rootDir.canonicalPath, file.canonicalPath)
} catch (_: IOException) {
    false
}

private fun isSameDirectory(first: File, second: File): Boolean = try {
    first.canonicalPath == second.canonicalPath
} catch (_: IOException) {
    first.absolutePath == second.absolutePath
}

private fun formatFileSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unitIndex = -1
    while (value >= 1024 && unitIndex < units.lastIndex) {
        value /= 1024
        unitIndex++
    }
    return String.format(Locale.US, "%.1f %s", value, units[unitIndex])
}

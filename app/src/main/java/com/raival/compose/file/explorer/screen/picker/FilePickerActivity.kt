package com.raival.compose.file.explorer.screen.picker

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.raival.compose.file.explorer.App.Companion.globalClass
import com.raival.compose.file.explorer.R
import com.raival.compose.file.explorer.base.BaseActivity
import com.raival.compose.file.explorer.common.emptyString
import com.raival.compose.file.explorer.common.ui.SafeSurface
import com.raival.compose.file.explorer.common.ui.Space
import com.raival.compose.file.explorer.provider.StorageRoot
import com.raival.compose.file.explorer.provider.StorageRoots
import com.raival.compose.file.explorer.provider.effectiveMimeFilters
import com.raival.compose.file.explorer.provider.isCanonicalPathContained
import com.raival.compose.file.explorer.provider.mimeMatchesAnyFilter
import com.raival.compose.file.explorer.provider.validateDocumentDisplayName
import com.raival.compose.file.explorer.screen.main.tab.files.holder.LocalFileHolder
import com.raival.compose.file.explorer.screen.main.tab.files.misc.ViewConfigs
import com.raival.compose.file.explorer.screen.main.tab.files.misc.ViewType
import com.raival.compose.file.explorer.screen.main.tab.files.ui.FileIcon
import com.raival.compose.file.explorer.screen.preferences.constant.FileItemSizeMap.getFileListFontSizeForItemSize
import com.raival.compose.file.explorer.screen.preferences.constant.FileItemSizeMap.getFileListIconSizeForItemSize
import com.raival.compose.file.explorer.screen.preferences.constant.FileItemSizeMap.getFileListSpaceForItemSize
import com.raival.compose.file.explorer.theme.FileExplorerTheme
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * File picker for GET_CONTENT, OPEN_DOCUMENT and CREATE_DOCUMENT, the
 * Prism has no DocumentsProvider, so in
 * DocumentsUI it is a plain app row and tapping its name (or the arrow)
 * opens this activity, which looks like Prism's own browsing — it reuses
 * the main browser's holders, sorting/view preferences, file icons and
 * bounded thumbnails, breadcrumb bar and item layout. It deliberately
 * does not embed FilesTab itself, whose selection, dialogs, tasks and
 * open-file actions would all need picker-mode guards.
 *
 * Starts at the internal storage root (other mounted volumes get a chip
 * row) and navigates folders; back goes up one folder, and back at the
 * root cancels. Files not matching the intent's type / `EXTRA_MIME_TYPES`
 * are hidden (folders always show). With `EXTRA_ALLOW_MULTIPLE`, tapping
 * or long-pressing a file toggles its checkbox and Done returns the
 * selection; otherwise tapping a file returns it immediately.
 *
 * CREATE_DOCUMENT shows a name field (seeded from `EXTRA_TITLE`) and a
 * Save button; tapping an existing file asks to replace it. The file is
 * not created here: the result is a FileProvider
 * `content://` URI for the chosen path with read+write+persistable
 * grants, and the requesting app creates/truncates it when it opens the
 * output stream. OPEN_DOCUMENT results get read+write+persistable
 * grants; GET_CONTENT is read-only. Results are returned in both `data`
 * and `ClipData`. OPEN_DOCUMENT_TREE is not supported (it needs a
 * DocumentsProvider).
 *
 * Permission handling reuses [BaseActivity.checkPermissions]: without
 * storage access the existing grant screen shows, and skipping it (or
 * denying) ends with RESULT_CANCELED. No new permissions.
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
        val createMode = sourceIntent?.action == Intent.ACTION_CREATE_DOCUMENT
        // GET_CONTENT is read-only; OPEN_DOCUMENT/CREATE_DOCUMENT may write.
        val readOnly = sourceIntent?.action == Intent.ACTION_GET_CONTENT
        val allowMultiple = !createMode &&
            (sourceIntent?.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false) ?: false)
        val initialFileName = if (createMode) {
            validateDocumentDisplayName(
                sourceIntent?.getStringExtra(Intent.EXTRA_TITLE)
            ) ?: StorageRoots.extensionForMimeType(sourceIntent?.type)
                ?.let { "file.$it" } ?: "file"
        } else {
            emptyString
        }
        val roots = StorageRoots.roots(this)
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
                            roots = roots,
                            mimeFilters = mimeFilters,
                            allowMultiple = allowMultiple,
                            createMode = createMode,
                            initialFileName = initialFileName,
                            onPick = { files -> returnFiles(files, readOnly) },
                            onCreate = { file -> returnFiles(listOf(file), readOnly) },
                            onCancel = { cancelAndFinish() }
                        )
                    }
                }
            }
        }
    }

    private fun returnFiles(files: List<File>, readOnly: Boolean) {
        // CREATE_DOCUMENT targets may not exist yet; the requesting app
        // creates the file through the granted URI.
        val picked = files.filter { it.isFile || !it.exists() }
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
            var flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            if (!readOnly) flags = flags or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            addFlags(flags)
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
                Text(stringResource(R.string.cancel))
            }
        }
    }
}

@Composable
private fun FilePickerContent(
    roots: List<StorageRoot>,
    mimeFilters: List<String>,
    allowMultiple: Boolean,
    createMode: Boolean,
    initialFileName: String,
    onPick: (List<File>) -> Unit,
    onCreate: (File) -> Unit,
    onCancel: () -> Unit
) {
    var root by remember { mutableStateOf(roots.first()) }
    var currentDir by remember { mutableStateOf(roots.first().dir) }
    var entries by remember { mutableStateOf<List<LocalFileHolder>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var searchQuery by remember { mutableStateOf(emptyString) }
    var searchVisible by remember { mutableStateOf(false) }
    val selectedPaths = remember { mutableStateListOf<String>() }
    var createFileName by remember { mutableStateOf(initialFileName) }
    var replaceTarget by remember { mutableStateOf<File?>(null) }

    // The folder's own view config (list/grid, columns, item size), read
    // from the in-memory preferences snapshot — no per-item DataStore.
    val viewConfigs = remember(currentDir.absolutePath) {
        globalClass.preferencesManager.getViewConfigPrefsFor(LocalFileHolder(currentDir))
    }

    LaunchedEffect(root, currentDir) {
        loading = true
        entries = withContext(Dispatchers.IO) {
            listPickerEntries(root.dir, currentDir, mimeFilters)
        }
        loading = false
    }

    fun navigateTo(dir: File) {
        searchQuery = emptyString
        searchVisible = false
        currentDir = dir
    }

    fun goBack() {
        val parent = currentDir.parentFile
        if (parent != null && isWithinRoot(root.dir, parent) &&
            !isSameDirectory(currentDir, root.dir)
        ) {
            navigateTo(parent)
        } else {
            onCancel()
        }
    }

    BackHandler { goBack() }

    val visibleEntries = remember(entries, searchQuery) {
        if (searchQuery.isBlank()) {
            entries
        } else {
            entries.filter { it.displayName.contains(searchQuery, ignoreCase = true) }
        }
    }

    Column(Modifier.fillMaxSize()) {
        PickerHeader(
            root = root,
            currentDir = currentDir,
            allowMultiple = allowMultiple,
            selectedCount = selectedPaths.size,
            searchVisible = searchVisible,
            onBack = { goBack() },
            onToggleSearch = {
                searchVisible = !searchVisible
                if (!searchVisible) searchQuery = emptyString
            },
            onDone = { onPick(selectedPaths.map { File(it) }) },
            onNavigate = { navigateTo(it) }
        )

        if (roots.size > 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                roots.forEach { candidate ->
                    FilterChip(
                        selected = candidate.id == root.id,
                        onClick = {
                            if (candidate.id != root.id) {
                                root = candidate
                                navigateTo(candidate.dir)
                            }
                        },
                        label = {
                            Text(
                                if (candidate.isPrimary) {
                                    candidate.summary
                                } else {
                                    candidate.title
                                }
                            )
                        }
                    )
                }
            }
        }

        AnimatedVisibility(visible = searchVisible) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                placeholder = { Text(stringResource(R.string.search)) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = emptyString }) {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.close)
                            )
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(12.dp)
            )
        }

        HorizontalDivider(thickness = 1.dp)

        Box(Modifier.weight(1f)) {
            when {
                loading && entries.isEmpty() -> Box(
                    Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
                visibleEntries.isEmpty() && !loading -> EmptyPickerContent(
                    searching = searchQuery.isNotBlank(),
                    canRead = currentDir.canRead()
                )
                else -> PickerEntries(
                    entries = visibleEntries,
                    viewConfigs = viewConfigs,
                    allowMultiple = allowMultiple,
                    selectedPaths = selectedPaths,
                    onOpenFolder = { navigateTo(it.file) },
                    onPickFile = {
                        if (createMode) {
                            createFileName = it.file.name
                            replaceTarget = it.file
                        } else {
                            onPick(listOf(it.file))
                        }
                    },
                    onToggleFile = { toggleSelection(selectedPaths, it.file) }
                )
            }

            // Same dimmed loading overlay as the main file list.
            if (loading && entries.isNotEmpty()) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.4f))
                        .clickable(interactionSource = null, indication = null) { },
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            }
        }

        if (createMode) {
            HorizontalDivider(thickness = 1.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = createFileName,
                    onValueChange = { createFileName = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )
                Button(
                    onClick = {
                        val name = validateDocumentDisplayName(createFileName)
                        if (name != null) {
                            val target = File(currentDir, name)
                            if (target.exists()) {
                                replaceTarget = target
                            } else {
                                onCreate(target)
                            }
                        }
                    },
                    enabled = validateDocumentDisplayName(createFileName) != null
                ) {
                    Text(stringResource(R.string.save))
                }
            }
        } else if (allowMultiple) {
            HorizontalDivider(thickness = 1.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (selectedPaths.isEmpty()) {
                        stringResource(R.string.select_all)
                    } else {
                        "${selectedPaths.size} ${stringResource(R.string.selected)}"
                    },
                    modifier = Modifier
                        .weight(1f)
                        .alpha(0.8f),
                    fontSize = 14.sp
                )
                TextButton(
                    onClick = { onPick(selectedPaths.map { File(it) }) },
                    enabled = selectedPaths.isNotEmpty()
                ) {
                    Text(
                        if (selectedPaths.isEmpty()) {
                            stringResource(R.string.done)
                        } else {
                            "${stringResource(R.string.done)} (${selectedPaths.size})"
                        }
                    )
                }
            }
        }
    }

    replaceTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { replaceTarget = null },
            title = { Text(stringResource(R.string.replace)) },
            text = { Text(target.name) },
            confirmButton = {
                TextButton(onClick = {
                    replaceTarget = null
                    onCreate(target)
                }) {
                    Text(stringResource(R.string.replace))
                }
            },
            dismissButton = {
                TextButton(onClick = { replaceTarget = null }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

@Composable
private fun PickerHeader(
    root: StorageRoot,
    currentDir: File,
    allowMultiple: Boolean,
    selectedCount: Int,
    searchVisible: Boolean,
    onBack: () -> Unit,
    onToggleSearch: () -> Unit,
    onDone: () -> Unit,
    onNavigate: (File) -> Unit
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.cancel)
                )
            }
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onToggleSearch) {
                Icon(
                    imageVector = if (searchVisible) {
                        Icons.Rounded.Close
                    } else {
                        Icons.Rounded.Search
                    },
                    contentDescription = stringResource(R.string.search)
                )
            }
            if (allowMultiple) {
                TextButton(onClick = onDone, enabled = selectedCount > 0) {
                    Text(
                        if (selectedCount == 0) {
                            stringResource(R.string.done)
                        } else {
                            "${stringResource(R.string.done)} ($selectedCount)"
                        }
                    )
                }
            }
        }

        // Breadcrumb, mirroring BreadcrumbBar in the main browser: home
        // button, PlayArrow separators, current segment highlighted.
        val segments = remember(root, currentDir) { pathSegments(root.dir, currentDir) }
        val listState = rememberLazyListState()
        LaunchedEffect(segments.size) {
            if (segments.isNotEmpty()) listState.scrollToItem(segments.lastIndex)
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { onNavigate(root.dir) }) {
                Icon(imageVector = Icons.Rounded.Home, contentDescription = null)
            }
            LazyRow(
                modifier = Modifier.weight(1f),
                state = listState
            ) {
                itemsIndexed(segments, key = { _, it -> it.absolutePath }) { index, segment ->
                    val isCurrent = index == segments.lastIndex
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            modifier = Modifier.size(18.dp),
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null
                        )
                        Text(
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable { onNavigate(segment) }
                                .padding(8.dp)
                                .alpha(0.8f),
                            text = if (index == 0) {
                                if (root.isPrimary) root.summary else root.title
                            } else {
                                segment.name
                            },
                            fontSize = 14.sp,
                            fontWeight = if (isCurrent) {
                                FontWeight.Medium
                            } else {
                                FontWeight.Normal
                            },
                            color = if (isCurrent) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                Color.Unspecified
                            },
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyPickerContent(searching: Boolean, canRead: Boolean) {
    val showHiddenHint = !searching && canRead &&
        !globalClass.preferencesManager.showHiddenFiles
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(0.4f),
            text = stringResource(
                when {
                    !canRead -> R.string.cant_access_content
                    else -> R.string.empty
                }
            ),
            fontSize = 24.sp,
            textAlign = TextAlign.Center
        )
        if (showHiddenHint) {
            Space(12.dp)
            Text(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(0.4f),
                text = stringResource(R.string.empty_without_hidden_files),
                fontSize = 16.sp,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun PickerEntries(
    entries: List<LocalFileHolder>,
    viewConfigs: ViewConfigs,
    allowMultiple: Boolean,
    selectedPaths: List<String>,
    onOpenFolder: (LocalFileHolder) -> Unit,
    onPickFile: (LocalFileHolder) -> Unit,
    onToggleFile: (LocalFileHolder) -> Unit
) {
    val isGrid = viewConfigs.viewType == ViewType.GRID
    LazyVerticalGrid(
        modifier = Modifier.fillMaxSize(),
        columns = GridCells.Fixed(
            if (isGrid) viewConfigs.columnCount.coerceAtLeast(1) else 1
        )
    ) {
        items(
            entries,
            key = { "${it.uniquePath}|${it.isFolder}" }
        ) { item ->
            val selected = item.uniquePath in selectedPaths
            if (isGrid) {
                PickerGridItem(
                    item = item,
                    viewConfigs = viewConfigs,
                    selected = selected,
                    onClick = {
                        when {
                            item.isFolder -> onOpenFolder(item)
                            allowMultiple -> onToggleFile(item)
                            else -> onPickFile(item)
                        }
                    },
                    onLongClick = {
                        if (allowMultiple && item.isFile()) onToggleFile(item)
                    }
                )
            } else {
                PickerListItem(
                    item = item,
                    viewConfigs = viewConfigs,
                    allowMultiple = allowMultiple,
                    selected = selected,
                    onClick = {
                        when {
                            item.isFolder -> onOpenFolder(item)
                            allowMultiple -> onToggleFile(item)
                            else -> onPickFile(item)
                        }
                    },
                    onLongClick = {
                        if (allowMultiple && item.isFile()) onToggleFile(item)
                    },
                    onToggle = { onToggleFile(item) }
                )
            }
        }
    }
}

/** Same layout as ColumnFileItem in the main file list. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PickerListItem(
    item: LocalFileHolder,
    viewConfigs: ViewConfigs,
    allowMultiple: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onToggle: () -> Unit
) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(
                color = if (selected) {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                } else {
                    Color.Unspecified
                }
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        Space(size = getFileListSpaceForItemSize(viewConfigs.itemSize).dp)

        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FileIcon(
                contentHolder = item,
                sizeOverride = getFileListIconSizeForItemSize(viewConfigs.itemSize),
                onClickListener = if (allowMultiple && item.isFile()) onToggle else null
            )

            Space(size = 8.dp)

            Column(Modifier.weight(1f)) {
                val fontSize = getFileListFontSizeForItemSize(viewConfigs.itemSize)

                Text(
                    text = item.displayName,
                    fontSize = fontSize.sp,
                    maxLines = 1,
                    lineHeight = (fontSize + 2).sp,
                    overflow = TextOverflow.Ellipsis
                )

                PickerFileDetails(item = item, fontSize = fontSize)
            }

            if (allowMultiple && item.isFile()) {
                Checkbox(checked = selected, onCheckedChange = { onToggle() })
            }
        }

        Space(size = getFileListSpaceForItemSize(viewConfigs.itemSize).dp)

        HorizontalDivider(
            modifier = Modifier.padding(start = 56.dp),
            thickness = 0.5.dp
        )
    }
}

/** Same layout as GridFileItem in the main file list (non-gallery). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PickerGridItem(
    item: LocalFileHolder,
    viewConfigs: ViewConfigs,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (viewConfigs.galleryMode) Modifier.aspectRatio(1f) else Modifier
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .background(
                color = if (selected) {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                } else {
                    Color.Unspecified
                }
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box {
                FileIcon(
                    contentHolder = item,
                    sizeOverride = (getFileListIconSizeForItemSize(viewConfigs.itemSize) * 1.5)
                        .toInt()
                )
                if (selected) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .background(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.5f))
                    ) {
                        Icon(
                            modifier = Modifier.align(Alignment.Center),
                            imageVector = Icons.Rounded.CheckCircle,
                            tint = MaterialTheme.colorScheme.primary,
                            contentDescription = null
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            val fontSize = getFileListFontSizeForItemSize(viewConfigs.itemSize) * 0.8
            Text(
                text = item.displayName,
                fontSize = fontSize.sp,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                maxLines = 2,
                lineHeight = (fontSize + 2).sp,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/** Lazily loaded details line, exactly like FileDetails in the main list. */
@Composable
private fun PickerFileDetails(item: LocalFileHolder, fontSize: Int) {
    var details by remember(item.uniquePath) { mutableStateOf(emptyString) }

    LaunchedEffect(item.uniquePath) {
        if (details.isEmpty()) {
            details = withContext(Dispatchers.IO) { item.getDetails() }
        }
    }

    Text(
        modifier = Modifier.alpha(0.7f),
        text = details,
        fontSize = (fontSize - 4).sp,
        maxLines = 1,
        lineHeight = (fontSize + 2).sp,
        overflow = TextOverflow.Ellipsis
    )
}

private fun toggleSelection(selectedPaths: MutableList<String>, entry: File) {
    if (entry.absolutePath in selectedPaths) {
        selectedPaths.remove(entry.absolutePath)
    } else {
        selectedPaths.add(entry.absolutePath)
    }
}

/** Root-to-current breadcrumb segments, root first. */
private fun pathSegments(rootDir: File, currentDir: File): List<File> {
    val segments = mutableListOf<File>()
    var cursor: File? = currentDir
    while (cursor != null) {
        segments.add(cursor)
        if (isSameDirectory(cursor, rootDir)) break
        cursor = cursor.parentFile
    }
    return segments.asReversed()
}

/**
 * Folder contents for the picker, through the same holder pipeline as the
 * main browser: [LocalFileHolder.listSortedContent] applies the folder's
 * sorting preferences and hidden-file setting. Folders always show; files
 * only when their MIME type matches [mimeFilters]. Entries whose canonical
 * path escapes the root (symlink to outside the volume) are hidden, so
 * navigation can never leave the root.
 */
private suspend fun listPickerEntries(
    rootDir: File,
    dir: File,
    mimeFilters: List<String>
): List<LocalFileHolder> {
    return LocalFileHolder(dir).listSortedContent()
        .filterIsInstance<LocalFileHolder>()
        .filter { child -> isWithinRoot(rootDir, child.file) }
        .filter { child ->
            child.isFolder ||
                mimeMatchesAnyFilter(StorageRoots.mimeTypeForFile(child.file), mimeFilters)
        }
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

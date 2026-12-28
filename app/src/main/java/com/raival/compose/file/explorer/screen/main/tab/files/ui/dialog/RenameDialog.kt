package com.raival.compose.file.explorer.screen.main.tab.files.ui.dialog

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.raival.compose.file.explorer.App.Companion.globalClass
import com.raival.compose.file.explorer.R
import com.raival.compose.file.explorer.common.emptyString
import com.raival.compose.file.explorer.common.isNot
import com.raival.compose.file.explorer.common.ui.Space
import com.raival.compose.file.explorer.screen.main.tab.files.FilesTab
import com.raival.compose.file.explorer.screen.main.tab.files.coil.canUseCoil
import com.raival.compose.file.explorer.screen.main.tab.files.holder.ContentHolder
import com.raival.compose.file.explorer.screen.textEditor.model.SearchRegex
import com.raival.compose.file.explorer.screen.main.tab.files.task.RenameTask
import com.raival.compose.file.explorer.screen.main.tab.files.task.RenameTask.Companion.transformFileName
import com.raival.compose.file.explorer.screen.main.tab.files.task.RenameTaskParameters
import com.raival.compose.file.explorer.screen.main.tab.files.ui.FileContentIcon
import kotlinx.coroutines.launch
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

@Composable
fun RenameDialog(
    show: Boolean,
    tab: FilesTab,
    onDismissRequest: () -> Unit
) {
    if (show) {
        if (tab.selectedFiles.size == 1) {
            val target by remember { mutableStateOf(tab.selectedFiles.values.first()) }
            val listContent by remember {
                mutableStateOf(tab.activeFolderContent.map { it.displayName }.toTypedArray())
            }

            // Edit only the base name; the extension is shown as a suffix and
            // preserved, so a rename can no longer silently drop or change
            // it. Folders have no extension (a dot in a folder name is part
            // of the name), so they edit the full name.
            val nameParts = remember(target.uid) {
                RenameRules.splitName(target.displayName, target.isFolder)
            }
            var newNameInput by remember { mutableStateOf(nameParts.baseName) }
            var error by remember { mutableStateOf("") }
            val resolvedName = RenameRules.resolveSingleRename(
                originalName = target.displayName,
                typedName = newNameInput,
                isFolder = target.isFolder
            )

            LaunchedEffect(newNameInput) {
                error = when {
                    newNameInput.isBlank() || resolvedName == target.displayName ->
                        emptyString
                    resolvedName == null ->
                        globalClass.getString(R.string.invalid_file_name)
                    RenameRules.collidesWithSibling(
                        candidate = resolvedName ?: emptyString,
                        originalName = target.displayName,
                        siblingNames = listContent.asList()
                    ) -> globalClass.getString(R.string.similar_file_exists)
                    else -> emptyString
                }
            }

            Dialog(
                onDismissRequest = onDismissRequest,
            ) {
                Card(
                    shape = RoundedCornerShape(6.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    ),
                    elevation = CardDefaults.cardElevation(defaultElevation = 8.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Column {
                            Text(
                                modifier = Modifier.fillMaxWidth(),
                                text = stringResource(R.string.rename),
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Space(8.dp)
                            HorizontalDivider(
                                thickness = 1.dp,
                                color = MaterialTheme.colorScheme.outlineVariant
                            )
                        }

                        TextField(
                            modifier = Modifier.fillMaxWidth(),
                            value = newNameInput,
                            onValueChange = {
                                newNameInput = it
                            },
                            label = { Text(text = stringResource(R.string.new_name)) },
                            suffix = if (nameParts.extension.isNotEmpty()) {
                                { Text(text = nameParts.extensionWithDot) }
                            } else {
                                null
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(6.dp),
                            colors = TextFieldDefaults.colors(
                                errorIndicatorColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                                disabledIndicatorColor = Color.Transparent
                            ),
                            isError = error.isNotEmpty(),
                            supportingText = if (error.isNotEmpty()) {
                                { Text(error) }
                            } else null
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            OutlinedButton(
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    onDismissRequest()
                                },
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.cancel),
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }

                            Button(
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    tab.scope.launch {
                                        val finalName = resolvedName
                                        if (finalName == null) {
                                            globalClass.showMsg(R.string.invalid_file_name)
                                        } else {
                                            val similarFile =
                                                tab.activeFolder.findFile(finalName)
                                            // On case-insensitive storage findFile()
                                            // returns the item itself for a
                                            // case-only rename; that is not a
                                            // conflict and must not block it.
                                            if (similarFile == null ||
                                                similarFile.displayName.equals(
                                                    target.displayName,
                                                    ignoreCase = true
                                                )
                                            ) {
                                                onDismissRequest()
                                                globalClass.taskManager.addTaskAndRun(
                                                    task = RenameTask(sourceContent = tab.selectedFiles.values.toList()),
                                                    parameters = RenameTaskParameters(
                                                        newName = finalName,
                                                        toFind = emptyString,
                                                        toReplace = emptyString,
                                                        useRegex = false
                                                    )
                                                )
                                            } else {
                                                globalClass.showMsg(R.string.similar_file_exists)
                                            }
                                        }
                                    }
                                },
                                enabled = error.isEmpty() && resolvedName != null &&
                                    resolvedName isNot target.displayName,
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.rename),
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        }
                    }
                }
            }
        } else {
            AdvanceRenameDialog(
                tab = tab,
                onDismissRequest = onDismissRequest
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdvanceRenameDialog(
    tab: FilesTab,
    onDismissRequest: () -> Unit
) {
    val useDarkIcons = !isSystemInDarkTheme()
    val originalList =
        remember {
            tab.selectedFiles.values.map { it.displayName to it }.toCollection(arrayListOf())
        }
    val remainingFiles = tab.activeFolderContent.map { it.displayName }
        .filter { !originalList.map { it.first }.contains(it) }.toList()
    val currentList = remember { mutableStateListOf<Pair<String, ContentHolder>>() }
    val conflicts = remember { mutableStateListOf<String>() }
    val suggestions = remember {
        arrayListOf<Pair<String, String>>().apply {
            add("{p}" to globalClass.getString(R.string.name))
            add("{s}" to globalClass.getString(R.string.extension))
            add("{e}" to globalClass.getString(R.string.extension_with_dot))
            add("{t}" to globalClass.getString(R.string.last_modified))
            add("{n}" to globalClass.getString(R.string.number_increment))
            add("{zn}" to globalClass.getString(R.string.zero_number_increment))
        }
    }

    var isReady by remember { mutableStateOf(false) }
    var useRegex by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    var newNameInput by remember { mutableStateOf(TextFieldValue("{p}{e}")) }
    var findInput by remember { mutableStateOf(emptyString) }
    var replaceInput by remember { mutableStateOf(emptyString) }

    var showSortingOptions by remember { mutableStateOf(false) }
    var currentSortingOption by remember { mutableStateOf(globalClass.getString(R.string.custom)) }

    val lazyListState = rememberLazyListState()
    val reorderableState = rememberReorderableLazyListState(
        lazyListState = lazyListState,
        onMove = { from, to ->
            originalList.add(
                to.index,
                originalList.removeAt(from.index)
            )

            currentList.add(
                to.index,
                currentList.removeAt(from.index)
            )

            isReady = false
            currentSortingOption = globalClass.getString(R.string.custom)
        }
    )

    LaunchedEffect(Unit) {
        currentList.clear()
        conflicts.clear()
        currentList.addAll(originalList)
    }

    var regexInvalid by remember { mutableStateOf(false) }

    fun preview() {
        // transformFileName() compiles the find pattern as a regex; an
        // unfinished pattern such as "(" used to crash here.
        regexInvalid = useRegex && findInput.isNotEmpty() &&
            !SearchRegex.isValidPattern(findInput)
        conflicts.clear()
        currentList.clear()
        if (regexInvalid) {
            currentList.addAll(originalList)
            return
        }
        val cumulativeNames = Array(originalList.size) { emptyString }
        originalList.forEachIndexed { index, reference ->
            val lastModified by lazy { reference.second.lastModified }
            val newFileName = reference.first.transformFileName(
                newName = newNameInput.text,
                index = index,
                textToFind = findInput,
                replaceText = replaceInput,
                useRegex = useRegex,
                onLastModified = { lastModified }
            )

            currentList.add(newFileName to reference.second)

            if (!RenameRules.isValidName(newFileName) ||
                cumulativeNames.contains(newFileName) ||
                remainingFiles.contains(newFileName)
            ) {
                // Invalid names (empty, separators, reserved, too long) are
                // surfaced like conflicts so the rename cannot be confirmed.
                conflicts.add(newFileName)
            } else {
                cumulativeNames[index] = newFileName
            }
        }
    }

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            dismissOnClickOutside = true,
            decorFitsSystemWindows = false,
            usePlatformDefaultWidth = false
        )
    ) {
        val color = MaterialTheme.colorScheme.surfaceContainerHigh
        val view = LocalView.current
        DisposableEffect(view, color, useDarkIcons) {
            val window = (view.parent as? DialogWindowProvider)?.window
            val previousStatusBarColor = window?.statusBarColor
            if (window != null) {
                @Suppress("DEPRECATION")
                window.statusBarColor = color.toArgb()
                WindowCompat.getInsetsController(window, view)
                    .isAppearanceLightStatusBars = useDarkIcons
            }
            onDispose {
                if (window != null && previousStatusBarColor != null) {
                    @Suppress("DEPRECATION")
                    window.statusBarColor = previousStatusBarColor
                }
            }
        }

        Card(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .statusBarsPadding(),
            shape = RectangleShape,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = 8.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Column {
                    Text(
                        modifier = Modifier.fillMaxWidth(),
                        text = stringResource(R.string.batch_rename),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Space(8.dp)
                    HorizontalDivider(
                        thickness = 1.dp,
                        color = MaterialTheme.colorScheme.outlineVariant
                    )
                }

                TextField(
                    modifier = Modifier.fillMaxWidth(),
                    value = newNameInput,
                    onValueChange = { newNameInput = it.also { isReady = false } },
                    label = { Text(text = stringResource(R.string.new_name)) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    trailingIcon = {
                        IconButton(
                            onClick = { showInfo = true }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Info,
                                contentDescription = null
                            )
                        }
                    },
                    colors = TextFieldDefaults.colors(
                        errorIndicatorColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent
                    )
                )

                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(items = suggestions, key = { it.first }) { suggestion ->
                        FilterChip(
                            onClick = {
                                val selection = newNameInput.selection
                                val newText: String
                                val newSelection: TextRange

                                if (selection.collapsed) {
                                    val cursorPosition = selection.start
                                    val text = newNameInput.text
                                    val textBeforeCursor = text.substring(0, cursorPosition)
                                    val textAfterCursor =
                                        text.substring(cursorPosition, text.length)
                                    newText = textBeforeCursor + suggestion.first + textAfterCursor
                                    val newCursorPosition = cursorPosition + suggestion.first.length
                                    newSelection = TextRange(newCursorPosition)
                                } else {
                                    val text = newNameInput.text
                                    val textBeforeSelection = text.substring(0, selection.start)
                                    val textAfterSelection =
                                        text.substring(selection.end, text.length)
                                    newText =
                                        textBeforeSelection + suggestion.first + textAfterSelection
                                    val newCursorPosition =
                                        selection.start + suggestion.first.length
                                    newSelection = TextRange(newCursorPosition)
                                }

                                newNameInput = TextFieldValue(
                                    text = newText,
                                    selection = newSelection
                                )
                                isReady = false
                            },
                            label = {
                                Text(
                                    text = suggestion.second,
                                    style = MaterialTheme.typography.labelMedium
                                )
                            },
                            selected = false,
                            shape = RoundedCornerShape(8.dp)
                        )
                    }
                }

                // Find & Replace Section
                Column(
                    modifier = Modifier,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.find_n_replace),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        FilterChip(
                            onClick = { useRegex = !useRegex.also { isReady = false; regexInvalid = false } },
                            label = {
                                Text(
                                    text = stringResource(R.string.regex),
                                    style = MaterialTheme.typography.labelMedium
                                )
                            },
                            selected = useRegex,
                            shape = RoundedCornerShape(8.dp)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        TextField(
                            modifier = Modifier.weight(1f),
                            value = findInput,
                            onValueChange = { findInput = it.also { isReady = false; regexInvalid = false } },
                            label = { Text(text = stringResource(R.string.text_to_find)) },
                            isError = regexInvalid,
                            supportingText = if (regexInvalid) {
                                // No dedicated string resource yet; coordinator to localize.
                                { Text(text = "Invalid regular expression") }
                            } else {
                                null
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            colors = TextFieldDefaults.colors(
                                errorIndicatorColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                                disabledIndicatorColor = Color.Transparent
                            )
                        )
                        TextField(
                            modifier = Modifier.weight(1f),
                            value = replaceInput,
                            onValueChange = { replaceInput = it.also { isReady = false } },
                            label = { Text(text = stringResource(R.string.replace_with)) },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            colors = TextFieldDefaults.colors(
                                errorIndicatorColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                                disabledIndicatorColor = Color.Transparent
                            )
                        )
                    }
                }

                // Preview Section
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            modifier = Modifier.weight(1f),
                            text = stringResource(R.string.preview),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        TextButton(onClick = {
                            originalList.reverse()
                            currentList.clear()
                            currentList.addAll(originalList)
                            isReady = false
                        }) {
                            Text(stringResource(R.string.reverse))
                        }
                        ExposedDropdownMenuBox(
                            expanded = showSortingOptions,
                            onExpandedChange = { showSortingOptions = it }
                        ) {
                            TextButton(
                                onClick = {},
                                modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.Sort,
                                    contentDescription = null
                                )
                                Space(8.dp)
                                Text(currentSortingOption)
                            }
                            ExposedDropdownMenu(
                                matchTextFieldWidth = false,
                                expanded = showSortingOptions,
                                onDismissRequest = { showSortingOptions = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text(text = stringResource(R.string.name_a_z)) },
                                    onClick = {
                                        currentSortingOption =
                                            globalClass.getString(R.string.name_a_z)
                                        originalList.sortBy { it.first }
                                        currentList.clear()
                                        currentList.addAll(originalList)
                                        isReady = false
                                        showSortingOptions = false
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(text = stringResource(R.string.date_newer)) },
                                    onClick = {
                                        currentSortingOption =
                                            globalClass.getString(R.string.date_newer)
                                        originalList.sortByDescending { it.second.lastModified }
                                        currentList.clear()
                                        currentList.addAll(originalList)
                                        isReady = false
                                        showSortingOptions = false
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(text = stringResource(R.string.size_smaller)) },
                                    onClick = {
                                        currentSortingOption =
                                            globalClass.getString(R.string.size_smaller)
                                        originalList.sortBy { it.second.size }
                                        currentList.clear()
                                        currentList.addAll(originalList)
                                        isReady = false
                                        showSortingOptions = false
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(text = stringResource(R.string.type)) },
                                    onClick = {
                                        currentSortingOption = globalClass.getString(R.string.type)
                                        originalList.sortWith { a, b ->
                                            when {
                                                a.second.isFolder && !b.second.isFolder -> -1
                                                !a.second.isFolder && b.second.isFolder -> 1
                                                else -> a.second.extension.compareTo(b.second.extension)
                                            }
                                        }
                                        currentList.clear()
                                        currentList.addAll(originalList)
                                        isReady = false
                                        showSortingOptions = false
                                    }
                                )
                            }
                        }
                    }

                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        ),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        LazyColumn(
                            state = lazyListState,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            itemsIndexed(
                                items = currentList,
                                key = { index, item -> item.first + item.second.displayName }) { index, item ->
                                ReorderableItem(
                                    state = reorderableState,
                                    key = item.first + item.second.displayName
                                ) { isDragging ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .longPressDraggableHandle()
                                            .background(
                                                color = if (isDragging) MaterialTheme.colorScheme.surfaceVariant
                                                else MaterialTheme.colorScheme.surfaceContainer,
                                            ),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(30.dp)
                                                .clip(
                                                    RoundedCornerShape(6.dp)
                                                )
                                        ) {
                                            var useCoil by remember(item.second.uid) {
                                                mutableStateOf(canUseCoil(item.second))
                                            }
                                            if (useCoil) {
                                                AsyncImage(
                                                    modifier = Modifier.fillMaxSize(),
                                                    model = ImageRequest
                                                        .Builder(globalClass)
                                                        .data(item.second)
                                                        .build(),
                                                    filterQuality = FilterQuality.Low,
                                                    contentScale = ContentScale.Fit,
                                                    contentDescription = null,
                                                    onError = { useCoil = false }
                                                )
                                            } else {
                                                FileContentIcon(item.second)
                                            }
                                        }
                                        Space(12.dp)
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = item.second.displayName,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = if (conflicts.contains(item.first))
                                                    MaterialTheme.colorScheme.error
                                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2,
                                            )
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(16.dp),
                                                    tint = if (conflicts.contains(item.first))
                                                        MaterialTheme.colorScheme.error
                                                    else MaterialTheme.colorScheme.primary
                                                )
                                                Space(8.dp)
                                                Text(
                                                    text = item.first,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.Medium,
                                                    color = if (conflicts.contains(item.first))
                                                        MaterialTheme.colorScheme.error
                                                    else MaterialTheme.colorScheme.onSurface,
                                                    maxLines = 2
                                                )
                                            }
                                        }
                                    }
                                }
                                if (index isNot currentList.lastIndex) {
                                    Space(8.dp)
                                    HorizontalDivider()
                                }
                            }
                        }
                    }
                }

                // Action Buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        onClick = onDismissRequest,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.cancel),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }

                    Button(
                        modifier = Modifier.weight(1f),
                        onClick = {
                            if (isReady && conflicts.isEmpty()) {
                                onDismissRequest()
                                globalClass.taskManager.addTaskAndRun(
                                    task = RenameTask(tab.selectedFiles.values.toList()),
                                    parameters = RenameTaskParameters(
                                        newName = newNameInput.text,
                                        toFind = findInput,
                                        toReplace = replaceInput,
                                        useRegex = useRegex
                                    )
                                )
                            } else {
                                preview()
                                isReady = !regexInvalid
                            }
                        },
                        enabled = !isReady || conflicts.isEmpty(),
                        shape = RoundedCornerShape(12.dp),
                        border = if (isReady) null else ButtonDefaults.outlinedButtonBorder(),
                        colors = if (isReady) ButtonDefaults.buttonColors() else ButtonDefaults.outlinedButtonColors()
                    ) {
                        Text(
                            text = stringResource(if (isReady) R.string.rename else R.string.preview),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }
        }
    }

    if (showInfo) {
        AlertDialog(
            onDismissRequest = { showInfo = false },
            title = {
                Text(
                    text = stringResource(R.string.syntax),
                    style = MaterialTheme.typography.headlineSmall
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.batch_rename_info),
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { showInfo = false },
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.close),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            },
            shape = RoundedCornerShape(16.dp)
        )
    }
}
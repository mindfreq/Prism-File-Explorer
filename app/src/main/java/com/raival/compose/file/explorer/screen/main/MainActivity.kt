package com.raival.compose.file.explorer.screen.main

import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.raival.compose.file.explorer.PickRequest
import com.raival.compose.file.explorer.common.emptyString
import com.raival.compose.file.explorer.provider.StorageRoots
import com.raival.compose.file.explorer.provider.effectiveMimeFilters
import com.raival.compose.file.explorer.provider.validateDocumentDisplayName
import com.raival.compose.file.explorer.App.Companion.globalClass
import com.raival.compose.file.explorer.R
import com.raival.compose.file.explorer.base.BaseActivity
import com.raival.compose.file.explorer.common.isNot
import com.raival.compose.file.explorer.common.showMsg
import com.raival.compose.file.explorer.common.toJson
import com.raival.compose.file.explorer.common.ui.SafeSurface
import com.raival.compose.file.explorer.screen.main.tab.apps.AppsTab
import com.raival.compose.file.explorer.screen.main.tab.apps.ui.AppsTabContentView
import com.raival.compose.file.explorer.screen.main.tab.files.FilesTab
import com.raival.compose.file.explorer.screen.main.tab.files.holder.LocalFileHolder
import com.raival.compose.file.explorer.screen.main.tab.files.ui.FilesTabContentView
import com.raival.compose.file.explorer.screen.main.tab.home.HomeTab
import com.raival.compose.file.explorer.screen.main.tab.home.ui.HomeTabContentView
import com.raival.compose.file.explorer.screen.main.ui.AppInfoDialog
import com.raival.compose.file.explorer.screen.main.ui.JumpToPathDialog
import com.raival.compose.file.explorer.screen.main.ui.SaveTextEditorFilesDialog
import com.raival.compose.file.explorer.screen.main.ui.StartupTabsSettingsScreen
import com.raival.compose.file.explorer.screen.main.ui.TabLayout
import com.raival.compose.file.explorer.screen.main.ui.Toolbar
import com.raival.compose.file.explorer.theme.FileExplorerTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs
import kotlin.math.exp

class MainActivity : BaseActivity() {
    private val HOME_SCREEN_SHORTCUT_EXTRA_KEY = "filePath"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (isPickIntent(intent)) {
            // Default outcome; only a successful pick replaces this.
            setResult(RESULT_CANCELED)
            globalClass.pickRequest = parsePickRequest(intent)
            globalClass.pickResultHandler = { files -> returnPickResult(files) }
        }
        checkPermissions()
    }

    private fun isPickIntent(intent: Intent?): Boolean =
        intent?.action == Intent.ACTION_GET_CONTENT ||
            intent?.action == Intent.ACTION_OPEN_DOCUMENT ||
            intent?.action == Intent.ACTION_CREATE_DOCUMENT

    private fun parsePickRequest(intent: Intent): PickRequest {
        val createMode = intent.action == Intent.ACTION_CREATE_DOCUMENT
        return PickRequest(
            createMode = createMode,
            // GET_CONTENT is read-only; OPEN/CREATE may write.
            readOnly = intent.action == Intent.ACTION_GET_CONTENT,
            allowMultiple = !createMode &&
                intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false),
            mimeFilters = effectiveMimeFilters(
                intentType = intent.type,
                extraMimeTypes = intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)
            ),
            initialFileName = if (createMode) {
                validateDocumentDisplayName(intent.getStringExtra(Intent.EXTRA_TITLE))
                    ?: StorageRoots.extensionForMimeType(intent.type)
                        ?.let { "file.$it" } ?: "file"
            } else {
                emptyString
            }
        )
    }

    private fun returnPickResult(files: List<File>) {
        val readOnly = intent?.action == Intent.ACTION_GET_CONTENT
        // CREATE_DOCUMENT targets may not exist yet; the requesting app
        // creates the file through the granted URI.
        val picked = files.filter { it.isFile || !it.exists() }
        if (picked.isEmpty()) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }
        val uris = picked.map { file ->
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

    override fun onPermissionGranted() {
        setContent {
            FileExplorerTheme {
                SafeSurface {
                    val coroutineScope = rememberCoroutineScope()
                    val mainActivityManager = globalClass.mainActivityManager
                    val mainActivityState by mainActivityManager.state.collectAsState()
                    var backPressedOnce by remember { mutableStateOf(false) }

                    BackHandler {
                        coroutineScope.launch {
                            if (mainActivityManager.canExit()) {
                                if (globalClass.pickRequest != null) {
                                    globalClass.cancelPick()
                                    setResult(RESULT_CANCELED)
                                    finish()
                                } else if (!globalClass.preferencesManager.confirmBeforeAppClose || backPressedOnce) {
                                    finish()
                                } else {
                                    backPressedOnce = true
                                    showMsg(R.string.press_back_again)
                                    launch {
                                        delay(2000)
                                        backPressedOnce = false
                                    }
                                }
                            }
                        }
                    }

                    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
                        mainActivityManager.onResume()
                    }

                    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
                        mainActivityManager.onStop()
                    }

                    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
                        if (globalClass.preferencesManager.rememberLastSession)
                            mainActivityManager.saveSession()
                    }

                    LaunchedEffect(Unit) {
                        if (hasIntent()) {
                            handleIntent()
                            if (mainActivityState.tabs.isEmpty()) {
                                mainActivityManager.loadStartupTabs()
                            }
                        } else {
                            if (mainActivityState.tabs.isEmpty()) {
                                mainActivityManager.loadStartupTabs()
                            }
                        }
                    }

                    JumpToPathDialog(
                        show = mainActivityState.showJumpToPathDialog,
                        onDismiss = { mainActivityManager.toggleJumpToPathDialog(false) }
                    )

                    AppInfoDialog(
                        show = mainActivityState.showAppInfoDialog,
                        onDismiss = { mainActivityManager.toggleAppInfoDialog(false) }
                    )

                    SaveTextEditorFilesDialog(
                        show = mainActivityState.showSaveEditorFilesDialog,
                        isSaving = mainActivityState.isSavingFiles,
                        onDismiss = { mainActivityManager.toggleSaveEditorFilesDialog(false) },
                        onIgnore = {
                            mainActivityManager.ignoreTextEditorFiles()
                            finish()
                        },
                        onSave = { mainActivityManager.saveTextEditorFiles { finish() } }
                    )

                    StartupTabsSettingsScreen(mainActivityState.showStartupTabsDialog) {
                        mainActivityManager.toggleStartupTabsDialog(false)
                        globalClass.preferencesManager.startupTabs = it.toJson()
                    }

                    Column(Modifier.fillMaxSize()) {
                        if (!globalClass.preferencesManager.hideToolbar) {
                            Toolbar(
                                title = mainActivityState.title,
                                subtitle = mainActivityState.subtitle,
                                        onToggleAppInfoDialog = { mainActivityManager.toggleAppInfoDialog(it) }
                            )
                        }
                        TabLayout(
                            tabLayoutState = mainActivityState.tabLayoutState,
                            tabs = mainActivityState.tabs,
                            selectedTabIndex = mainActivityState.selectedTabIndex,
                            onReorder = { from, to -> mainActivityManager.reorderTabs(from, to) },
                            onAddNewTab = { mainActivityManager.addTabAndSelect(HomeTab()) },
                        )
                        TabsPager(mainActivityState)
                        PickBar(mainActivityState)
                    }
                }
            }
        }
    }

    @Composable
    fun ColumnScope.TabsPager(state: MainActivityState) {
        val manager = globalClass.mainActivityManager

        if (state.tabs.isEmpty()) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                CircularProgressIndicator()
            }
        } else {
            val pagerState = rememberPagerState(initialPage = state.selectedTabIndex) {
                state.tabs.size
            }

            LaunchedEffect(state.selectedTabIndex) {
                if (pagerState.currentPage isNot state.selectedTabIndex) {
                    pagerState.scrollToPage(state.selectedTabIndex)
                }
            }

            LaunchedEffect(pagerState.currentPage) {
                snapshotFlow { pagerState.currentPage }.collect { page ->
                    if (page isNot state.selectedTabIndex) {
                        manager.selectTabAt(page, true)
                    }
                    state.tabLayoutState.animateScrollToItem(page)
                }
            }

            var overscrollAmount by remember { mutableFloatStateOf(0f) }
            val threshold = 100f
            val animationScope = rememberCoroutineScope()
            var isAnimatingBack by remember { mutableStateOf(false) }

            fun applyExponentialTension(current: Float, addition: Float, threshold: Float): Float {
                return if (current < threshold) {
                    current + addition
                } else {
                    val excess = current - threshold
                    val decayFactor = exp(-excess / threshold * 2f)
                    current + (addition * decayFactor)
                }
            }

            val nestedScrollConnection = remember {
                object : NestedScrollConnection {
                    override fun onPreScroll(
                        available: Offset,
                        source: NestedScrollSource
                    ): Offset {
                        val isLastPage = pagerState.currentPage == pagerState.pageCount - 1

                        // If we're overscrolling and user drags back (positive x),
                        // consume the scroll and reduce overscroll manually
                        if (isLastPage && overscrollAmount > 0 && available.x > 0 && !isAnimatingBack) {
                            val consumeAmount = minOf(available.x, overscrollAmount)
                            overscrollAmount = maxOf(0f, overscrollAmount - consumeAmount)

                            // Consume exactly what we used to reduce overscroll
                            return Offset(consumeAmount, 0f)
                        }

                        return Offset.Zero
                    }

                    override fun onPostScroll(
                        consumed: Offset,
                        available: Offset,
                        source: NestedScrollSource
                    ): Offset {
                        val isLastPage = pagerState.currentPage == pagerState.pageCount - 1

                        // Only handle overscroll if we're on last page and scrolling right (negative x)
                        if (isLastPage && available.x < 0 && source == NestedScrollSource.UserInput && !isAnimatingBack) {
                            val availableAmount = abs(available.x)

                            overscrollAmount = applyExponentialTension(
                                overscrollAmount,
                                availableAmount,
                                threshold
                            )

                            return Offset(available.x, 0f) // Consume the scroll
                        }

                        return Offset.Zero
                    }

                    override suspend fun onPreFling(available: Velocity): Velocity {
                        val isLastPage = pagerState.currentPage == pagerState.pageCount - 1

                        if (isLastPage && overscrollAmount > 0 && !isAnimatingBack) {
                            // Trigger action when releasing overscroll
                            if (overscrollAmount > threshold) {
                                manager.addTabAndSelect(HomeTab())
                            }

                            // Animate overscroll back to 0
                            isAnimatingBack = true
                            animationScope.launch {
                                animate(
                                    initialValue = overscrollAmount,
                                    targetValue = 0f,
                                    animationSpec = tween(
                                        durationMillis = 200,
                                        easing = FastOutSlowInEasing
                                    )
                                ) { value, _ ->
                                    overscrollAmount = value
                                }
                                isAnimatingBack = false
                            }

                            // Consume all velocity to prevent pager interference
                            return Velocity.Zero
                        }

                        return Velocity.Zero
                    }
                }
            }

            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .weight(1f)
                    .nestedScroll(nestedScrollConnection),
                // Keep the neighboring tab composed so switching back does
                // not rebuild it from scratch.
                beyondViewportPageCount = 1,
                key = { state.tabs[it].id }
            ) { index ->
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .graphicsLayer {
                                translationX = -overscrollAmount
                            },
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        if (state.tabs.isNotEmpty()) {
                            val currentTab = state.tabs[index]
                            when (currentTab) {
                                is FilesTab -> {
                                    FilesTabContentView(currentTab)
                                }

                                is HomeTab -> {
                                    HomeTabContentView(currentTab)
                                }

                                is AppsTab -> {
                                    AppsTabContentView(currentTab)
                                }
                            }
                        }
                    }
            }
        }
    }

    override fun onDestroy() {
        if (isPickIntent(intent)) {
            globalClass.cancelPick()
        }
        super.onDestroy()
        globalClass.cleanOnExitDir()
    }

    /**
     * Pick-mode affordance under the tabs: the main UI is unchanged, this
     * bar only confirms the selection (multiple) or the file to create.
     */
    @Composable
    fun PickBar(state: MainActivityState) {
        val pick = globalClass.pickRequest ?: return
        val activeTab = state.tabs.getOrNull(state.selectedTabIndex) as? FilesTab
        val selectedFiles = state.tabs.filterIsInstance<FilesTab>()
            .flatMap { it.selectedFiles.values }
            .filterIsInstance<LocalFileHolder>()
            .filter { it.isFile() }
            .map { it.file }
            .distinctBy { it.absolutePath }

        HorizontalDivider()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (pick.createMode) {
                OutlinedTextField(
                    value = pick.createFileName,
                    onValueChange = { pick.createFileName = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = {
                        val name = validateDocumentDisplayName(pick.createFileName)
                        val folder = (activeTab?.activeFolder as? LocalFileHolder)?.file
                        if (name != null && folder != null) {
                            val target = File(folder, name)
                            if (target.exists()) {
                                pick.replaceTarget = target
                            } else {
                                globalClass.completePick(listOf(target))
                            }
                        }
                    },
                    enabled = activeTab?.activeFolder is LocalFileHolder &&
                        validateDocumentDisplayName(pick.createFileName) != null
                ) {
                    Text(stringResource(R.string.save))
                }
            } else {
                Text(
                    text = if (selectedFiles.isEmpty()) {
                        stringResource(R.string.app_name)
                    } else {
                        "${selectedFiles.size} ${stringResource(R.string.selected)}"
                    },
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = {
                    globalClass.cancelPick()
                    setResult(RESULT_CANCELED)
                    finish()
                }) {
                    Text(stringResource(R.string.cancel))
                }
                if (pick.allowMultiple) {
                    Button(
                        onClick = { globalClass.completePick(selectedFiles) },
                        enabled = selectedFiles.isNotEmpty()
                    ) {
                        Text(
                            if (selectedFiles.isEmpty()) {
                                stringResource(R.string.done)
                            } else {
                                "${stringResource(R.string.done)} (${selectedFiles.size})"
                            }
                        )
                    }
                }
            }
        }

        pick.replaceTarget?.let { target ->
            AlertDialog(
                onDismissRequest = { pick.replaceTarget = null },
                title = { Text(stringResource(R.string.replace)) },
                text = { Text(target.name) },
                confirmButton = {
                    TextButton(onClick = {
                        pick.replaceTarget = null
                        globalClass.completePick(listOf(target))
                    }) {
                        Text(stringResource(R.string.replace))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pick.replaceTarget = null }) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            )
        }
    }

    private fun hasIntent(): Boolean {
        if (intent == null) return false
        val action = intent!!.action
        return intent!!.hasExtra(HOME_SCREEN_SHORTCUT_EXTRA_KEY)
            || action == Intent.ACTION_SEND
            || action == Intent.ACTION_SEND_MULTIPLE
    }

    private fun handleIntent() {
        intent?.let {
            when (it.action) {
                Intent.ACTION_SEND -> {
                    @Suppress("DEPRECATION")
                    val uri = it.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                    if (uri != null) {
                        globalClass.shareUris = listOf(uri)
                        globalClass.isShareMode = true
                    }
                    intent = null
                }
                Intent.ACTION_SEND_MULTIPLE -> {
                    @Suppress("DEPRECATION")
                    val uris = it.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                    if (!uris.isNullOrEmpty()) {
                        globalClass.shareUris = uris
                        globalClass.isShareMode = true
                    }
                    intent = null
                }
                else -> {
                    if (it.hasExtra(HOME_SCREEN_SHORTCUT_EXTRA_KEY)) {
                        globalClass.mainActivityManager.jumpToFile(
                            file = LocalFileHolder(File(it.getStringExtra(HOME_SCREEN_SHORTCUT_EXTRA_KEY)!!)),
                            context = this
                        )
                        intent = null
                    }
                }
            }
        }
    }
}
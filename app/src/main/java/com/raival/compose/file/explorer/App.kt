package com.raival.compose.file.explorer

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.content.Context
import android.os.Environment
import android.os.Process
import android.widget.Toast
import androidx.annotation.StringRes
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.bitmapFactoryMaxParallelism
import coil3.gif.GifDecoder
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.addLastModifiedToFileCacheKey
import coil3.request.allowConversionToBitmap
import coil3.request.crossfade
import coil3.svg.SvgDecoder
import coil3.video.VideoFrameDecoder
import com.raival.compose.file.explorer.coil.apk.ApkFileDecoder
import com.raival.compose.file.explorer.coil.audio.AudioFileDecoder
import com.raival.compose.file.explorer.coil.pdf.PdfFileDecoder
import com.raival.compose.file.explorer.coil.zip.ZipFileFetcher
import com.raival.compose.file.explorer.coil.zip.ZipFileKeyer
import com.raival.compose.file.explorer.common.AppDataMigration
import com.raival.compose.file.explorer.common.FileExplorerLogger
import com.raival.compose.file.explorer.screen.main.MainActivityManager
import com.raival.compose.file.explorer.screen.main.tab.files.coil.DocumentFileMapper
import com.raival.compose.file.explorer.screen.main.tab.files.holder.LocalFileHolder
import com.raival.compose.file.explorer.screen.main.tab.files.search.SearchManager
import com.raival.compose.file.explorer.screen.main.tab.files.task.TaskManager
import com.raival.compose.file.explorer.screen.main.tab.files.zip.ZipManager
import com.raival.compose.file.explorer.screen.preferences.PreferencesManager
import com.raival.compose.file.explorer.screen.textEditor.TextEditorManager
import com.raival.compose.file.explorer.screen.viewer.ViewersManager
import io.github.rosemoe.sora.langs.textmate.registry.FileProviderRegistry
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
import io.github.rosemoe.sora.langs.textmate.registry.model.ThemeModel
import io.github.rosemoe.sora.langs.textmate.registry.provider.AssetsFileResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.eclipse.tm4e.core.registry.IThemeSource
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.exitProcess

class App : Application(), coil3.SingletonImageLoader.Factory {

    // Share mode
    var isShareMode: Boolean by mutableStateOf(false)
    var shareUris: List<Uri> by mutableStateOf(emptyList())

    // Pick mode: another app asked Prism to select/create a file
    // (GET_CONTENT / OPEN_DOCUMENT / CREATE_DOCUMENT). The main UI stays
    // fully itself; only file taps return a result instead of opening,
    // and a pick bar is shown under the tabs. Null in normal use.
    var pickRequest: PickRequest? by mutableStateOf(null)
    var pickResultHandler: ((List<File>) -> Unit)? = null

    fun completePick(files: List<File>) {
        val handler = pickResultHandler
        pickRequest = null
        pickResultHandler = null
        handler?.invoke(files)
    }

    fun cancelPick() {
        pickRequest = null
        pickResultHandler = null
    }
    companion object {
        /** Copy/hash budget for the synchronous startup migration pass. */
        private const val STARTUP_MIGRATION_BUDGET_BYTES = 8L * 1024 * 1024

        lateinit var appContext: Context

        val globalClass
            get() = appContext as App

        val logger
            get() = globalClass.logger
    }

    private val applicationScope = CoroutineScope(SupervisorJob() + IO)

    lateinit var logger: FileExplorerLogger
        private set

    /**
     * App-private data directory: `<external files dir>/prism`, i.e.
     * `Android/data/<package>/files/prism` on the primary volume.
     *
     * App-specific external storage is chosen over internal [filesDir]
     * because the recycle bin can hold arbitrarily large user files and
     * lives on the same volume as shared storage, so moving a file into
     * (or restoring it from) the bin stays a fast same-volume rename
     * instead of a cross-filesystem copy, and the user can still recover
     * binned files manually. Unlike the legacy shared-storage root
     * (`.prism`), it needs no storage permission, is not media-scanned,
     * and is removed on uninstall. Internal storage is only a fallback
     * for devices where external storage is unavailable.
     */
    private val appDataDir: File by lazy {
        File(getExternalFilesDir(null) ?: filesDir, "prism")
            .apply { if (!exists()) mkdirs() }
    }

    val appFiles: LocalFileHolder
        get() = LocalFileHolder(appDataDir.apply { if (!exists()) mkdirs() })

    val recycleBinDir: LocalFileHolder
        get() = LocalFileHolder(
            File(appDataDir, "bin").apply { if (!exists()) mkdirs() }
        )

    private var uid = AtomicInteger(0)

    val cleanOnExitDir
        get() = LocalFileHolder(
            File(
                getExternalFilesDir(null) ?: filesDir,
                "cleanOnExit"
            ).apply { mkdirs() }
        )

    val textEditorManager: TextEditorManager by lazy { TextEditorManager().also { setupTextMate() } }
    val mainActivityManager: MainActivityManager by lazy { MainActivityManager() }
    val preferencesManager: PreferencesManager by lazy { PreferencesManager() }
    val viewersManager: ViewersManager by lazy {
        setupTextMate()
        ViewersManager()
    }
    val taskManager: TaskManager by lazy { TaskManager() }
    val zipManager: ZipManager by lazy { ZipManager() }
    val searchManager: SearchManager by lazy { SearchManager() }

    override fun onCreate() {
        super.onCreate()

        logger = FileExplorerLogger(this, applicationScope)
        setupGlobalExceptionHandler()

        appContext = this

        migrateLegacyAppData()
        cleanOnExitDir()
    }

    /**
     * Moves legacy app data (shared-storage `.prism`, including the
     * recycle bin) into app-private storage. A small-budget pass runs
     * synchronously so small app data is migrated before the UI reads it;
     * same-volume renames are not budget-limited, so the recycle bin
     * normally moves instantly too. Anything deferred (large cross-volume
     * copies) finishes in the background. The migration is idempotent and
     * never deletes legacy data before its replacement is verified, so it
     * is safe to run on every launch; once the legacy directory is gone
     * it is a no-op. See [AppDataMigration].
     */
    private fun migrateLegacyAppData() {
        val legacyDirs = buildList {
            add(File(Environment.getExternalStorageDirectory(), ".prism"))
            // If external storage was unavailable on a previous launch the
            // data may live in internal storage instead; merge it in too.
            val internalDir = File(filesDir, "prism")
            if (internalDir.canonicalFile != appDataDir.canonicalFile) {
                add(internalDir)
            }
        }.filter { it.exists() }
        if (legacyDirs.isEmpty()) return

        // Synchronous pass only on the first launch that sees legacy data,
        // so small data is in place before the UI reads it. If anything is
        // deferred or fails, later launches must not repeat copy/hash work
        // on the main thread in Application.onCreate; the background pass
        // below finishes it instead.
        val marker = File(appDataDir, ".migration-attempted")
        var needsBackgroundPass = marker.exists()
        if (!needsBackgroundPass) {
            for (legacyDir in legacyDirs) {
                try {
                    val result = AppDataMigration.migrate(
                        legacyRoot = legacyDir,
                        newRoot = appDataDir,
                        maxExpensiveBytes = STARTUP_MIGRATION_BUDGET_BYTES
                    )
                    logMigrationResult(legacyDir, result)
                    if (result.deferredFiles > 0) needsBackgroundPass = true
                } catch (e: Exception) {
                    logger.logError(e)
                    needsBackgroundPass = true
                }
            }
            try {
                marker.createNewFile()
            } catch (e: Exception) {
                logger.logError(e)
            }
        }

        if (needsBackgroundPass) {
            applicationScope.launch {
                for (legacyDir in legacyDirs) {
                    try {
                        val result = AppDataMigration.migrate(
                            legacyRoot = legacyDir,
                            newRoot = appDataDir
                        )
                        logMigrationResult(legacyDir, result)
                    } catch (e: Exception) {
                        logger.logError(e)
                    }
                }
            }
        }
    }

    private fun logMigrationResult(legacyDir: File, result: AppDataMigration.Result) {
        if (result.movedFiles > 0 || result.copiedFiles > 0 ||
            result.identicalSkipped > 0 || result.collisionsRenamed > 0 ||
            result.hasWorkRemaining
        ) {
            logger.logInfo(
                "App data migration from ${legacyDir.path}: " +
                    "moved=${result.movedFiles}, copied=${result.copiedFiles}, " +
                    "identical=${result.identicalSkipped}, " +
                    "collisions=${result.collisionsRenamed}, " +
                    "deferred=${result.deferredFiles}, failed=${result.failedFiles}, " +
                    "skippedSymlinks=${result.skippedSymlinks}, " +
                    "legacyRemoved=${result.legacyRemoved}"
            )
        }
        result.failures.forEach { logger.logWarning(it) }
    }

    fun cleanOnExitDir() {
        applicationScope.launch {
            if (cleanOnExitDir.file.exists()) {
                cleanOnExitDir.file.deleteRecursively()
            }
        }
    }

    private fun setupGlobalExceptionHandler() {
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, exception ->
            logger.logError(exception)
            defaultHandler?.uncaughtException(thread, exception)
            Process.killProcess(Process.myPid())
            exitProcess(2)
        }
    }

    private fun setupTextMate() {
        applicationScope.launch {
            FileProviderRegistry.getInstance().addFileProvider(
                AssetsFileResolver(
                    appContext.assets
                )
            )

            GrammarRegistry.getInstance().loadGrammars("textmate/languages.json")

            val themeRegistry = ThemeRegistry.getInstance()
            themeRegistry.loadTheme(
                ThemeModel(
                    IThemeSource.fromInputStream(
                        FileProviderRegistry
                            .getInstance()
                            .tryGetInputStream("textmate/dark.json"),
                        "dark.json", null
                    ),
                    "dark"
                )
            )

            themeRegistry.loadTheme(
                ThemeModel(
                    IThemeSource.fromInputStream(
                        FileProviderRegistry
                            .getInstance()
                            .tryGetInputStream("textmate/light.tmTheme"),
                        "light.tmTheme",
                        null
                    ),
                    "light"
                )
            )
        }
    }

    fun showMsg(@StringRes msgSrc: Int) {
        showMsg(getString(msgSrc))
    }

    fun showMsg(msg: String) {
        CoroutineScope(Dispatchers.Main).launch {
            Toast.makeText(this@App, msg, Toast.LENGTH_SHORT).show()
        }
    }


    fun generateUid() = uid.andIncrement

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        return ImageLoader(context)
            .newBuilder()
            .addLastModifiedToFileCacheKey(true)
            .crossfade(true)
            .allowConversionToBitmap(true)
            // Fetch/intercept is IO-bound (file reads, retrievers); decode
            // stays on Default. Parallelism 1 serialized every thumbnail
            // decode in a media folder; 4 bounds memory while filling the
            // screen quickly on low-end SoCs.
            .coroutineContext(Dispatchers.Default)
            .interceptorCoroutineContext(Dispatchers.IO)
            .bitmapFactoryMaxParallelism(4)
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, 0.35)
                    .build()
            }
            .diskCachePolicy(CachePolicy.ENABLED)
            .components {
                add(DocumentFileMapper())
                add(GifDecoder.Factory())
                add(SvgDecoder.Factory())
                add(VideoFrameDecoder.Factory())
                add(ApkFileDecoder.Factory())
                add(PdfFileDecoder.Factory())
                add(AudioFileDecoder.Factory())
                add(ZipFileFetcher.Factory())
                add(ZipFileKeyer())
            }
            .build()
    }
}
/** One in-flight pick request from another app. */
class PickRequest(
    val createMode: Boolean,
    val readOnly: Boolean,
    val allowMultiple: Boolean,
    val mimeFilters: List<String>,
    initialFileName: String
) {
    var createFileName: String by mutableStateOf(initialFileName)
    var replaceTarget: File? by mutableStateOf(null)
}

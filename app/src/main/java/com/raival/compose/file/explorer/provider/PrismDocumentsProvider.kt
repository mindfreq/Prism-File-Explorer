package com.raival.compose.file.explorer.provider

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import com.raival.compose.file.explorer.R
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files

/**
 * Exposes internal shared storage and mounted removable volumes to the
 * system file picker (ACTION_OPEN_DOCUMENT / ACTION_CREATE_DOCUMENT), so
 * Prism appears as a source in other apps' upload flows.
 *
 * Document IDs are `"<rootId>:<relativePath>"` (see [encodeDocumentId]);
 * every ID is resolved through [resolveWithinRoot], which rejects `..`,
 * absolute paths, and symlink escapes on canonical paths, so no crafted ID
 * can reach outside its volume.
 *
 * Permission state: roots carry FLAG_EMPTY, so DocumentsUI lists them for
 * CREATE_DOCUMENT / OPEN_DOCUMENT_TREE but not for OPEN / GET_CONTENT,
 * where the GET_CONTENT picker activity is Prism's entry point instead.
 * Without access
 * (`MANAGE_EXTERNAL_STORAGE` not granted on API 30+, legacy read permission
 * below) a root carries no create flag, shows a summary telling the user to
 * open Prism and grant access, its children query returns an empty cursor,
 * and opening/creating/deleting/renaming fails with
 * [FileNotFoundException] instead of crashing. Nothing here requests
 * permissions or adds new ones.
 *
 * Manifest entry required (coordinator-owned, not added here):
 * ```
 * <provider
 *     android:name=".provider.PrismDocumentsProvider"
 *     android:authorities="com.raival.compose.file.explorer.documents"
 *     android:exported="true"
 *     android:grantUriPermissions="true"
 *     android:permission="android.permission.MANAGE_DOCUMENTS">
 *     <intent-filter>
 *         <action android:name="android.content.action.DOCUMENTS_PROVIDER" />
 *     </intent-filter>
 * </provider>
 * ```
 * [AUTHORITY] must match `android:authorities` exactly.
 */
class PrismDocumentsProvider : DocumentsProvider() {

    companion object {
        const val AUTHORITY: String = "com.raival.compose.file.explorer.documents"

        private val DEFAULT_ROOT_PROJECTION: Array<String> = arrayOf(
            Root.COLUMN_ROOT_ID,
            Root.COLUMN_DOCUMENT_ID,
            Root.COLUMN_TITLE,
            Root.COLUMN_FLAGS,
            Root.COLUMN_ICON,
            Root.COLUMN_SUMMARY,
            Root.COLUMN_AVAILABLE_BYTES,
            Root.COLUMN_MIME_TYPES
        )

        private val DEFAULT_DOCUMENT_PROJECTION: Array<String> = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_FLAGS,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED
        )

        private val SUPPORTED_OPEN_MODES: Set<String> =
            setOf("r", "w", "wt", "wa", "rw", "rwt")

        private const val PERMISSION_SUMMARY: String =
            "Storage permission not granted. Open Prism and grant access."
    }

    private data class ResolvedDocument(
        val root: StorageRoot,
        val relativePath: String,
        val file: File
    ) {
        val isRoot: Boolean get() = relativePath.isEmpty()
    }

    override fun onCreate(): Boolean = true

    // ---------------------------------------------------------------- roots

    override fun queryRoots(projection: Array<String>?): Cursor {
        val context = providerContext()
        val columns = projection ?: DEFAULT_ROOT_PROJECTION
        val cursor = MatrixCursor(columns)
        val hasAccess = StorageRoots.hasStorageAccess(context)
        for (root in StorageRoots.roots(context)) {
            // FLAG_EMPTY hides the root for ACTION_OPEN / ACTION_GET_CONTENT
            // while keeping it for ACTION_CREATE_DOCUMENT (with
            // FLAG_SUPPORTS_CREATE). That is deliberate: for picking a file
            // to upload, Prism's entry point is its GET_CONTENT picker
            // activity, so DocumentsUI shows a single app row whose name
            // opens the picker (like Material Files, which has no provider
            // root at all) instead of a combined root+app row with two
            // click targets separated by a divider. For saving
            // (CREATE_DOCUMENT) and OPEN_DOCUMENT_TREE the root still
            // appears and browses inside DocumentsUI as before.
            var flags = Root.FLAG_SUPPORTS_IS_CHILD or Root.FLAG_LOCAL_ONLY or
                Root.FLAG_EMPTY
            if (hasAccess) flags = flags or Root.FLAG_SUPPORTS_CREATE
            addRow(
                cursor, columns, mapOf(
                    Root.COLUMN_ROOT_ID to root.id,
                    Root.COLUMN_DOCUMENT_ID to encodeDocumentId(root.id, ""),
                    Root.COLUMN_TITLE to root.title,
                    Root.COLUMN_FLAGS to flags,
                    Root.COLUMN_ICON to R.mipmap.ic_launcher,
                    Root.COLUMN_SUMMARY to
                        if (hasAccess) root.summary else PERMISSION_SUMMARY,
                    Root.COLUMN_AVAILABLE_BYTES to
                        if (hasAccess) root.dir.usableSpace else null,
                    Root.COLUMN_MIME_TYPES to "*/*"
                )
            )
        }
        return cursor
    }

    // ------------------------------------------------------------- querying

    override fun queryDocument(documentId: String, projection: Array<String>?): Cursor {
        val context = providerContext()
        val resolved = resolve(documentId)
        // The root document itself stays queryable without access so the
        // picker can render the (empty, restricted) root; children do not.
        if (!resolved.isRoot) requireStorageAccess(context)
        val columns = projection ?: DEFAULT_DOCUMENT_PROJECTION
        val cursor = MatrixCursor(columns)
        includeDocument(
            cursor, columns, resolved,
            hasAccess = StorageRoots.hasStorageAccess(context)
        )
        return cursor
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<String>?,
        sortOrder: String?
    ): Cursor {
        val context = providerContext()
        val parent = resolve(parentDocumentId)
        val columns = projection ?: DEFAULT_DOCUMENT_PROJECTION
        val cursor = MatrixCursor(columns)
        cursor.setNotificationUri(
            context.contentResolver,
            DocumentsContract.buildChildDocumentsUri(AUTHORITY, parentDocumentId)
        )
        val hasAccess = StorageRoots.hasStorageAccess(context)
        // Restricted-but-visible root: empty listing instead of an error.
        if (!hasAccess || !parent.file.isDirectory) return cursor

        val children = parent.file.listFiles()?.toList().orEmpty()
            .filter { child ->
                // Skip entries whose canonical path escapes the volume
                // (symlink to outside); they are not ours to expose.
                resolveWithinRoot(parent.root.dir, childRelativePath(parent, child)) != null
            }
            .sortedWith(
                compareByDescending<File> { it.isDirectory }
                    .thenBy { it.name.lowercase() }
            )
        for (child in children) {
            includeDocument(
                cursor, columns,
                ResolvedDocument(parent.root, childRelativePath(parent, child), child),
                hasAccess = true
            )
        }
        return cursor
    }

    override fun getDocumentType(documentId: String): String {
        val context = providerContext()
        val resolved = resolve(documentId)
        if (!resolved.isRoot) requireStorageAccess(context)
        return StorageRoots.mimeTypeForFile(resolved.file)
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
        isChildDocumentId(parentDocumentId, documentId)

    override fun findDocumentPath(
        rootId: String?,
        childDocumentId: String
    ): DocumentsContract.Path {
        val decoded = decodeDocumentId(childDocumentId)
            ?: throw FileNotFoundException("Invalid document id: $childDocumentId")
        if (rootId != null && rootId != decoded.rootId) {
            throw FileNotFoundException("Document is not in root $rootId")
        }
        // Verify the root is still mounted (throws otherwise).
        resolve(childDocumentId)
        val pathIds = mutableListOf(encodeDocumentId(decoded.rootId, ""))
        if (decoded.relativePath.isNotEmpty()) {
            var current = ""
            for (segment in decoded.relativePath.split('/')) {
                current = if (current.isEmpty()) segment else "$current/$segment"
                pathIds.add(encodeDocumentId(decoded.rootId, current))
            }
        }
        return DocumentsContract.Path(decoded.rootId, pathIds)
    }

    // -------------------------------------------------------------- opening

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?
    ): ParcelFileDescriptor {
        val context = providerContext()
        requireStorageAccess(context)
        if (mode !in SUPPORTED_OPEN_MODES) {
            throw FileNotFoundException("Unsupported open mode: $mode")
        }
        val resolved = resolve(documentId)
        if (!resolved.file.isFile) {
            throw FileNotFoundException("Not a file: $documentId")
        }
        return try {
            // parseMode maps r/w/wt/wa/rw/rwt to the right truncate/append
            // flags; "w" truncates, "wa" appends.
            ParcelFileDescriptor.open(
                resolved.file,
                ParcelFileDescriptor.parseMode(mode)
            )
        } catch (e: IOException) {
            throw FileNotFoundException("Could not open $documentId: ${e.message}")
                .apply { initCause(e) }
        } catch (e: SecurityException) {
            throw FileNotFoundException("Could not open $documentId: ${e.message}")
                .apply { initCause(e) }
        }
    }

    // ------------------------------------------------------------- mutation

    override fun createDocument(
        parentDocumentId: String,
        mimeType: String,
        displayName: String
    ): String {
        val context = providerContext()
        requireStorageAccess(context)
        val parent = resolve(parentDocumentId)
        if (!parent.file.isDirectory) {
            throw FileNotFoundException("Parent is not a directory: $parentDocumentId")
        }
        val validatedName = validateDocumentDisplayName(displayName)
            ?: throw FileNotFoundException("Invalid display name: $displayName")
        val isDirectory = mimeType == Document.MIME_TYPE_DIR
        val desiredName = if (isDirectory) {
            validatedName
        } else {
            appendExtensionIfMissing(
                validatedName,
                StorageRoots.extensionForMimeType(mimeType)
            )
        }

        // Never overwrite: pick a unique name, and let createNewFile/mkdir
        // arbitrate races by retrying with a fresh listing.
        repeat(100) {
            val existingNames = parent.file.list()?.toSet().orEmpty()
            val candidateName = uniqueDocumentName(existingNames, desiredName)
            val candidateRelativePath = if (parent.isRoot) {
                candidateName
            } else {
                "${parent.relativePath}/$candidateName"
            }
            val candidate = resolveWithinRoot(parent.root.dir, candidateRelativePath)
                ?: throw FileNotFoundException("Invalid display name: $displayName")
            val created = try {
                if (isDirectory) candidate.mkdir() else candidate.createNewFile()
            } catch (e: IOException) {
                throw FileNotFoundException("Could not create $candidateName: ${e.message}")
                    .apply { initCause(e) }
            } catch (e: SecurityException) {
                throw FileNotFoundException("Could not create $candidateName: ${e.message}")
                    .apply { initCause(e) }
            }
            if (created) {
                notifyChildrenChanged(parentDocumentId)
                return encodeDocumentId(parent.root.id, candidateRelativePath)
            }
            if (!candidate.exists()) {
                throw FileNotFoundException("Could not create $candidateName")
            }
            // Lost a race with another creator; loop and pick a new name.
        }
        throw FileNotFoundException("Could not create a unique document for $displayName")
    }

    override fun deleteDocument(documentId: String) {
        val context = providerContext()
        requireStorageAccess(context)
        val resolved = resolve(documentId)
        if (resolved.isRoot) {
            throw FileNotFoundException("Cannot delete a storage root")
        }
        if (!deleteRecursivelyNoFollow(resolved.file)) {
            throw FileNotFoundException("Could not delete $documentId")
        }
        parentDocumentId(documentId)?.let { notifyChildrenChanged(it) }
        notifyDocumentChanged(documentId)
    }

    override fun renameDocument(documentId: String, displayName: String): String? {
        val context = providerContext()
        requireStorageAccess(context)
        val resolved = resolve(documentId)
        if (resolved.isRoot) {
            throw FileNotFoundException("Cannot rename a storage root")
        }
        val validatedName = validateDocumentDisplayName(displayName)
            ?: throw FileNotFoundException("Invalid display name: $displayName")
        if (validatedName == resolved.file.name) return null // ID unchanged

        val parentDir = resolved.file.parentFile
            ?: throw FileNotFoundException("Document has no parent: $documentId")
        val parentRelativePath = resolved.relativePath.substringBeforeLast('/', "")
        // Unique-ify instead of overwriting an existing sibling.
        val existingNames = parentDir.list()?.toSet().orEmpty() - resolved.file.name
        val candidateName = uniqueDocumentName(existingNames, validatedName)
        val candidateRelativePath = if (parentRelativePath.isEmpty()) {
            candidateName
        } else {
            "$parentRelativePath/$candidateName"
        }
        val target = resolveWithinRoot(resolved.root.dir, candidateRelativePath)
            ?: throw FileNotFoundException("Invalid display name: $displayName")
        if (!resolved.file.renameTo(target)) {
            throw FileNotFoundException("Could not rename $documentId to $candidateName")
        }
        parentDocumentId(documentId)?.let { notifyChildrenChanged(it) }
        notifyDocumentChanged(documentId)
        return encodeDocumentId(resolved.root.id, candidateRelativePath)
    }

    // -------------------------------------------------------------- helpers

    private fun providerContext(): Context =
        context ?: throw FileNotFoundException("Provider is not initialized")

    private fun requireStorageAccess(context: Context) {
        if (!StorageRoots.hasStorageAccess(context)) {
            throw FileNotFoundException(PERMISSION_SUMMARY)
        }
    }

    /**
     * Resolves a document ID to a file inside its root, verifying the root
     * is still mounted, the canonical path stays inside the volume, and the
     * file exists. Any failure is a [FileNotFoundException], per the
     * DocumentsProvider contract.
     */
    private fun resolve(documentId: String): ResolvedDocument {
        val context = providerContext()
        val decoded = decodeDocumentId(documentId)
            ?: throw FileNotFoundException("Invalid document id: $documentId")
        val root = StorageRoots.roots(context).firstOrNull { it.id == decoded.rootId }
            ?: throw FileNotFoundException("Storage volume not available: ${decoded.rootId}")
        val file = resolveWithinRoot(root.dir, decoded.relativePath)
            ?: throw FileNotFoundException("Document escapes its storage root: $documentId")
        if (!file.exists()) {
            throw FileNotFoundException("Document does not exist: $documentId")
        }
        return ResolvedDocument(root, decoded.relativePath, file)
    }

    private fun childRelativePath(parent: ResolvedDocument, child: File): String =
        if (parent.isRoot) child.name else "${parent.relativePath}/${child.name}"

    private fun includeDocument(
        cursor: MatrixCursor,
        columns: Array<String>,
        resolved: ResolvedDocument,
        hasAccess: Boolean
    ) {
        val file = resolved.file
        val isDirectory = file.isDirectory
        var flags = 0
        if (hasAccess) {
            if (isDirectory) flags = flags or Document.FLAG_DIR_SUPPORTS_CREATE
            if (!resolved.isRoot) {
                flags = flags or Document.FLAG_SUPPORTS_DELETE or
                    Document.FLAG_SUPPORTS_RENAME
                if (!isDirectory) flags = flags or Document.FLAG_SUPPORTS_WRITE
            }
        }
        addRow(
            cursor, columns, mapOf(
                Document.COLUMN_DOCUMENT_ID to
                    encodeDocumentId(resolved.root.id, resolved.relativePath),
                Document.COLUMN_DISPLAY_NAME to
                    if (resolved.isRoot) resolved.root.title else file.name,
                Document.COLUMN_MIME_TYPE to StorageRoots.mimeTypeForFile(file),
                Document.COLUMN_FLAGS to flags,
                Document.COLUMN_SIZE to if (file.isFile) file.length() else null,
                Document.COLUMN_LAST_MODIFIED to
                    file.lastModified().takeIf { it > 0L },
                Document.COLUMN_SUMMARY to when {
                    !resolved.isRoot -> null
                    hasAccess -> resolved.root.summary
                    else -> PERMISSION_SUMMARY
                },
                Document.COLUMN_ICON to null
            )
        )
    }

    private fun addRow(
        cursor: MatrixCursor,
        columns: Array<String>,
        values: Map<String, Any?>
    ) {
        val row = cursor.newRow()
        for (column in columns) {
            row.add(column, values[column])
        }
    }

    /**
     * Recursive delete that never follows symlinks: a symlinked directory
     * loses only the link, never the target's contents. (Containment was
     * already verified by [resolve]; this is belt-and-braces for links
     * inside a deleted tree pointing elsewhere in the volume.)
     */
    private fun deleteRecursivelyNoFollow(file: File): Boolean {
        if (Files.isSymbolicLink(file.toPath()) || !file.isDirectory) {
            return file.delete() || !file.exists()
        }
        val children = file.listFiles() ?: return false
        var success = true
        for (child in children) {
            if (!deleteRecursivelyNoFollow(child)) success = false
        }
        return file.delete() && success
    }

    private fun notifyChildrenChanged(parentDocumentId: String) {
        val resolver = context?.contentResolver ?: return
        resolver.notifyChange(
            DocumentsContract.buildChildDocumentsUri(AUTHORITY, parentDocumentId),
            null
        )
    }

    private fun notifyDocumentChanged(documentId: String) {
        val resolver = context?.contentResolver ?: return
        resolver.notifyChange(
            DocumentsContract.buildDocumentUri(AUTHORITY, documentId),
            null
        )
    }
}

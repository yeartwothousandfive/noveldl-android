package com.noveldl.app.core.epub

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import com.noveldl.app.core.database.entity.ExportedEpubRecord
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages finalized EPUB 3 export files:
 * 1. Writes canonical app-owned copy into `filesDir/exports/` (exposed safely via `FileProvider`).
 * 2. Publishes a user-visible copy into `Downloads/NovelDL/` via `MediaStore.Downloads` on API 29+.
 * 3. Supports copying any exported EPUB to a user-chosen Storage Access Framework (SAF) `Uri`.
 */
@Singleton
class EpubExportManager @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val exportsDir: File
        get() = File(context.filesDir, EXPORTS_DIR_NAME)

    /**
     * Creates a collision-safe target file under `filesDir/exports/` for building a new EPUB.
     */
    fun createExportTargetFile(desiredFileName: String): File {
        val dir = exportsDir
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("Failed to create exports directory: ${dir.absolutePath}")
        }
        val cleanName = sanitizeExportFileName(desiredFileName)
        val stem = cleanName.removeSuffix(".epub")
        var candidate = File(dir, "$stem.epub")
        var counter = 2
        while (candidate.exists()) {
            candidate = File(dir, "${stem}_$counter.epub")
            counter++
        }
        return candidate
    }

    /**
     * Publishes [localFile] to public `Downloads/NovelDL/` on Android 10+ (API 29+) via MediaStore.
     * Returns the resulting MediaStore `content://` URI string, or `null` on API 26–28 or if
     * MediaStore insertion fails (the app-local `FileProvider` copy remains valid for Share/Open/Save).
     */
    suspend fun publishToPublicDownloads(
        localFile: File,
        displayName: String,
    ): String? = withContext(Dispatchers.IO) {
        if (!localFile.isFile) return@withContext null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                publishViaMediaStore(localFile, sanitizeExportFileName(displayName))
            }.getOrNull()
        } else {
            null
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun publishViaMediaStore(localFile: File, displayName: String): String? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, EPUB_MIME_TYPE)
            put(
                MediaStore.MediaColumns.RELATIVE_PATH,
                "${Environment.DIRECTORY_DOWNLOADS}/$PUBLIC_SUBFOLDER",
            )
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: return null

        try {
            val outStream = resolver.openOutputStream(itemUri)
                ?: throw IOException("Unable to open MediaStore output stream.")
            outStream.use { output ->
                FileInputStream(localFile).use { input ->
                    input.copyTo(output, bufferSize = 32 * 1024)
                }
            }
            val finalizeValues = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            resolver.update(itemUri, finalizeValues, null, null)
            return itemUri.toString()
        } catch (t: Throwable) {
            runCatching { resolver.delete(itemUri, null, null) }
            throw t
        }
    }

    /**
     * Resolves a shareable `content://` URI for [record], preferring `FileProvider` over the
     * app-owned export file and falling back to the MediaStore URI if needed.
     */
    fun resolveShareUri(record: ExportedEpubRecord): Uri? {
        val localFile = resolveOwnedExportFile(record.localPath)
        if (localFile != null && localFile.isFile) {
            return FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                localFile,
            )
        }
        val mediaUriStr = record.mediaStoreUri?.takeIf { it.isNotBlank() } ?: return null
        return runCatching { Uri.parse(mediaUriStr) }.getOrNull()
    }

    /**
     * Copies an exported EPUB to a user-selected SAF destination URI (e.g. `CreateDocument`).
     */
    suspend fun copyToDocumentUri(
        record: ExportedEpubRecord,
        destinationUri: Uri,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val localFile = resolveOwnedExportFile(record.localPath)
            val resolver = context.contentResolver
            val outputStream = resolver.openOutputStream(destinationUri)
                ?: throw IOException("Unable to write to selected destination.")

            outputStream.use { output ->
                if (localFile != null && localFile.isFile) {
                    FileInputStream(localFile).use { input ->
                        input.copyTo(output, bufferSize = 32 * 1024)
                    }
                } else {
                    val mediaUri = record.mediaStoreUri?.let { Uri.parse(it) }
                        ?: throw IOException("Exported EPUB file is no longer available.")
                    val inputStream = resolver.openInputStream(mediaUri)
                        ?: throw IOException("Unable to read exported EPUB.")
                    inputStream.use { input ->
                        input.copyTo(output, bufferSize = 32 * 1024)
                    }
                }
            }
            Unit
        }
    }

    /**
     * Deletes the app-internal export file for [record] (leaving any user copy in `Downloads/NovelDL/`
     * untouched unless explicitly managed by the OS/user).
     */
    fun deleteLocalExport(record: ExportedEpubRecord) {
        val localFile = resolveOwnedExportFile(record.localPath) ?: return
        if (localFile.exists()) {
            localFile.delete()
        }
    }

    /**
     * Removes any `.epub` files under `filesDir/exports/` that are not referenced by any
     * active or historical job in [referencedLocalPaths]. Returns the number of pruned files.
     */
    fun pruneOrphanedExports(referencedLocalPaths: Set<String>): Int {
        val dir = exportsDir
        if (!dir.isDirectory) return 0
        val referencedCanonical = referencedLocalPaths
            .mapNotNull { resolveOwnedExportFile(it)?.path }
            .toSet()
        var deleted = 0
        dir.listFiles { file -> file.isFile && file.name.endsWith(".epub", ignoreCase = true) }
            ?.forEach { file ->
                val canonical = runCatching { file.canonicalFile.path }.getOrNull() ?: return@forEach
                if (canonical !in referencedCanonical && file.delete()) {
                    deleted++
                }
            }
        return deleted
    }

    fun isLocalExportAvailable(record: ExportedEpubRecord): Boolean {
        val local = resolveOwnedExportFile(record.localPath)
        return (local != null && local.isFile) || !record.mediaStoreUri.isNullOrBlank()
    }

    private fun resolveOwnedExportFile(localPath: String): File? {
        if (localPath.isBlank()) return null
        val candidate = File(localPath)
        val canonicalRoot = exportsDir.canonicalFile
        val canonicalTarget = runCatching { candidate.canonicalFile }.getOrNull() ?: return null
        return if (canonicalTarget.path.startsWith(canonicalRoot.path + File.separator)) {
            canonicalTarget
        } else {
            null
        }
    }

    private fun sanitizeExportFileName(rawName: String): String {
        val base = rawName.trim()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[^a-zA-Z0-9._\\- ]"), "_")
            .trim()
            .ifEmpty { "Novel.epub" }
        return if (base.endsWith(".epub", ignoreCase = true)) {
            base
        } else {
            "$base.epub"
        }
    }

    companion object {
        const val EXPORTS_DIR_NAME = "exports"
        const val PUBLIC_SUBFOLDER = "NovelDL"
        const val EPUB_MIME_TYPE = "application/epub+zip"
    }
}

package com.noveldl.app.core.download

import com.noveldl.app.core.epub.EpubImageAsset
import com.noveldl.app.core.epub.ImageFormatDetector
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Thrown when a worker lane attempts to write chapter or image cache data for a job
 * that has already been marked deleted.
 */
class JobDeletedException(val jobId: Long) :
    IOException("Download job #$jobId was deleted.")

/**
 * Manages disk-backed per-job chapter HTML and image caches in app-private storage
 * (`filesDir/chapter_cache/job_<id>/`) so paused, interrupted, or Cloudflare-blocked
 * downloads resume without re-fetching completed chapters.
 */
class ChapterCacheStorage(
    baseFilesDir: File,
) {
    private val cacheRoot: File = File(baseFilesDir, CACHE_ROOT_DIR)
    private val deletedJobIds = ConcurrentHashMap.newKeySet<Long>()
    private val jobLocks = ConcurrentHashMap<Long, Any>()

    fun markJobDeleted(jobId: Long) {
        if (jobId > 0) {
            deletedJobIds.add(jobId)
        }
    }

    fun isJobDeleted(jobId: Long): Boolean = jobId > 0 && deletedJobIds.contains(jobId)

    fun clearJobDeleted(jobId: Long) {
        if (jobId > 0) {
            deletedJobIds.remove(jobId)
        }
    }

    private fun jobLock(jobId: Long): Any = jobLocks.computeIfAbsent(jobId) { Any() }

    fun ensureJobDir(jobId: Long) {
        require(jobId > 0) { "Invalid jobId: $jobId" }
        synchronized(jobLock(jobId)) {
            if (isJobDeleted(jobId)) {
                throw JobDeletedException(jobId)
            }
            val jobDir = resolveJobDir(jobId)
            if (!jobDir.exists() && !jobDir.mkdirs()) {
                throw IOException("Failed to create chapter cache directory: ${jobDir.absolutePath}")
            }
        }
    }

    fun writeChapter(jobId: Long, orderIndex: Int, html: String): String {
        require(jobId > 0) { "Invalid jobId: $jobId" }
        require(orderIndex >= 0) { "Invalid orderIndex: $orderIndex" }

        synchronized(jobLock(jobId)) {
            if (isJobDeleted(jobId)) {
                throw JobDeletedException(jobId)
            }
            val jobDir = resolveJobDir(jobId)
            if (!jobDir.exists() && !jobDir.mkdirs()) {
                throw IOException("Failed to create chapter cache directory: ${jobDir.absolutePath}")
            }
            val fileName = chapterFileName(orderIndex)
            val target = File(jobDir, fileName)
            atomicWriteBytes(target, html.toByteArray(Charsets.UTF_8))
            return "job_$jobId/$fileName"
        }
    }

    fun hasChapter(relativePath: String?): Boolean {
        if (relativePath.isNullOrBlank()) return false
        val file = runCatching { resolveRelativeFile(relativePath) }.getOrNull() ?: return false
        return file.isFile && file.length() > 0L
    }

    fun readChapter(relativePath: String): String {
        val file = resolveRelativeFile(relativePath)
        if (!file.isFile) {
            throw IOException("Cached chapter file missing: $relativePath")
        }
        return file.readText(Charsets.UTF_8)
    }

    fun writeImage(jobId: Long, imageKey: String, asset: EpubImageAsset): File {
        require(jobId > 0) { "Invalid jobId: $jobId" }
        synchronized(jobLock(jobId)) {
            if (isJobDeleted(jobId)) {
                throw JobDeletedException(jobId)
            }
            val imagesDir = File(resolveJobDir(jobId), IMAGES_SUBDIR)
            if (!imagesDir.exists() && !imagesDir.mkdirs()) {
                throw IOException("Failed to create image cache directory: ${imagesDir.absolutePath}")
            }
            val hash = sha256Hex(imageKey).take(24)
            val safeExt = ImageFormatDetector.fromExtension(asset.extension)?.extension ?: "bin"
            val target = File(imagesDir, "img_${hash}.$safeExt")
            atomicWriteBytes(target, asset.bytes)
            return target
        }
    }

    fun readImage(jobId: Long, imageKey: String): EpubImageAsset? {
        if (jobId <= 0) return null
        val imagesDir = File(resolveJobDir(jobId), IMAGES_SUBDIR)
        if (!imagesDir.isDirectory) return null
        val hash = sha256Hex(imageKey).take(24)
        for (ext in KNOWN_IMAGE_EXTENSIONS) {
            val candidate = File(imagesDir, "img_${hash}.$ext")
            if (candidate.isFile && candidate.length() > 0L) {
                val bytes = runCatching { candidate.readBytes() }.getOrNull() ?: continue
                val format = ImageFormatDetector.detect(bytes)
                    ?: ImageFormatDetector.fromExtension(ext)
                    ?: continue
                return EpubImageAsset(
                    bytes = bytes,
                    mimeType = format.mimeType,
                    extension = format.extension,
                )
            }
        }
        return null
    }

    fun deleteJobCache(jobId: Long) {
        if (jobId <= 0) return
        synchronized(jobLock(jobId)) {
            val jobDir = resolveJobDir(jobId)
            if (jobDir.exists()) {
                jobDir.deleteRecursively()
            }
        }
    }

    fun calculateJobCacheBytes(jobId: Long): Long {
        if (jobId <= 0) return 0L
        val jobDir = resolveJobDir(jobId)
        if (!jobDir.exists()) return 0L
        return jobDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun resolveJobDir(jobId: Long): File {
        val dir = File(cacheRoot, "job_$jobId")
        val canonicalRoot = cacheRoot.canonicalFile
        val canonicalTarget = dir.canonicalFile
        require(canonicalTarget.path.startsWith(canonicalRoot.path + File.separator)) {
            "Refusing to access directory outside chapter cache root."
        }
        return dir
    }

    private fun resolveRelativeFile(relativePath: String): File {
        val cleaned = relativePath.trim()
        require(cleaned.isNotEmpty() && !cleaned.startsWith("/")) {
            "Invalid cached chapter path."
        }
        val candidate = File(cacheRoot, cleaned)
        val canonicalRoot = cacheRoot.canonicalFile
        val canonicalTarget = candidate.canonicalFile
        require(canonicalTarget.path.startsWith(canonicalRoot.path + File.separator)) {
            "Refusing to access cached chapter outside cache root: $relativePath"
        }
        return canonicalTarget
    }

    private fun atomicWriteBytes(target: File, bytes: ByteArray) {
        val tempFile = File(target.parentFile, "${target.name}.tmp")
        tempFile.writeBytes(bytes)
        if (target.exists()) {
            target.delete()
        }
        if (!tempFile.renameTo(target)) {
            tempFile.copyTo(target, overwrite = true)
            tempFile.delete()
        }
    }

    private fun chapterFileName(orderIndex: Int): String =
        "ch_${orderIndex.toString().padStart(6, '0')}.html"

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val CACHE_ROOT_DIR = "chapter_cache"
        private const val IMAGES_SUBDIR = "images"
        private val KNOWN_IMAGE_EXTENSIONS = listOf("jpg", "png", "webp", "gif")
    }
}

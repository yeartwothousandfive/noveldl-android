package com.noveldl.app.core.plugin.repository

import com.noveldl.app.core.database.dao.AvailablePluginDao
import com.noveldl.app.core.database.dao.InstalledPluginDao
import com.noveldl.app.core.database.dao.PluginRepositoryDao
import com.noveldl.app.core.database.entity.AvailablePluginEntity
import com.noveldl.app.core.database.entity.InstalledPluginEntity
import com.noveldl.app.core.database.entity.PluginRepositoryEntity
import com.noveldl.app.core.logging.AppLogger
import com.noveldl.app.core.network.SsrfGuard
import com.noveldl.app.core.plugin.model.AvailablePlugin
import com.noveldl.app.core.plugin.model.InstalledPlugin
import com.noveldl.app.core.plugin.model.PluginBackupEntry
import com.noveldl.app.core.plugin.model.PluginBackupPayload
import com.noveldl.app.core.plugin.model.PluginBackupRepository
import com.noveldl.app.core.plugin.model.PluginRepository
import com.noveldl.app.core.plugin.runtime.LnReaderJsRuntime
import com.noveldl.app.core.plugin.storage.PluginKeyValueStore
import com.noveldl.app.core.plugin.storage.PluginScriptStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class RepoRefreshSummary(
    val totalRepos: Int,
    val succeededRepos: Int,
    val failedRepos: Int,
    val totalPlugins: Int,
)

/**
 * Coordinates import-only LNReader plugin repositories (`plugins.min.json`),
 * local `.js` plugin imports, script downloads, verification via [LnReaderJsRuntime],
 * and Room persistence. Zero scrapers are bundled.
 */
@Singleton
open class PluginRepositoryManager(
    private val repositoryDao: PluginRepositoryDao,
    private val availablePluginDao: AvailablePluginDao,
    private val installedPluginDao: InstalledPluginDao,
    okHttpClient: OkHttpClient,
    private val scriptStorage: PluginScriptStorage,
    private val keyValueStore: PluginKeyValueStore,
    private val jsRuntime: LnReaderJsRuntime,
    private val json: Json,
    private val logger: AppLogger,
    allowPrivateNetworkHosts: Boolean = false,
) {
    @Inject
    constructor(
        repositoryDao: PluginRepositoryDao,
        availablePluginDao: AvailablePluginDao,
        installedPluginDao: InstalledPluginDao,
        okHttpClient: OkHttpClient,
        scriptStorage: PluginScriptStorage,
        keyValueStore: PluginKeyValueStore,
        jsRuntime: LnReaderJsRuntime,
        json: Json,
        logger: AppLogger,
    ) : this(
        repositoryDao = repositoryDao,
        availablePluginDao = availablePluginDao,
        installedPluginDao = installedPluginDao,
        okHttpClient = okHttpClient,
        scriptStorage = scriptStorage,
        keyValueStore = keyValueStore,
        jsRuntime = jsRuntime,
        json = json,
        logger = logger,
        allowPrivateNetworkHosts = false,
    )

    private val effectiveClient: OkHttpClient = SsrfGuard.guardClient(
        client = okHttpClient,
        allowPrivateNetworkHosts = allowPrivateNetworkHosts,
    )
    private val scriptCache = ConcurrentHashMap<String, String>()

    fun observeRepositories(): Flow<List<PluginRepository>> =
        repositoryDao.observeAll().map { list -> list.map { it.toDomain() } }

    fun observeAvailablePlugins(): Flow<List<AvailablePlugin>> =
        availablePluginDao.observeAllFromEnabledRepos().map { list -> list.map { it.toDomain() } }

    fun observeInstalledPlugins(): Flow<List<InstalledPlugin>> =
        installedPluginDao.observeAll().map { list -> list.map { it.toDomain() } }

    suspend fun getInstalledPlugin(pluginId: String): InstalledPlugin? =
        installedPluginDao.getById(pluginId)?.toDomain()

    suspend fun getInstalledPluginEntity(pluginId: String): InstalledPluginEntity? =
        installedPluginDao.getById(pluginId)

    suspend fun addRepository(
        rawUrl: String,
        customName: String? = null,
    ): Result<PluginRepository> = runCatching {
        val normalizedUrl = PluginManifestParser.normalizeRepositoryUrl(rawUrl)
        if (repositoryDao.getByUrl(normalizedUrl) != null) {
            throw IllegalStateException("This repository URL is already added.")
        }

        val manifestBody = downloadText(normalizedUrl, MAX_MANIFEST_BYTES)
        val manifestItems = PluginManifestParser.parseManifest(manifestBody, json)
        require(manifestItems.isNotEmpty()) {
            "Manifest contained no valid plugins."
        }

        val now = System.currentTimeMillis()
        val displayName = PluginManifestParser.deriveRepositoryName(normalizedUrl, customName)
        val insertedId = repositoryDao.insert(
            PluginRepositoryEntity(
                url = normalizedUrl,
                name = displayName,
                enabled = true,
                pluginCount = manifestItems.size,
                lastSyncedAt = now,
                lastError = null,
            ),
        )

        val entities = manifestItems.map { item ->
            AvailablePluginEntity(
                repoId = insertedId,
                pluginId = item.id,
                name = item.name,
                site = item.site,
                lang = item.lang,
                version = item.version,
                url = item.url,
                iconUrl = item.iconUrl,
                signature = item.signature,
            )
        }
        availablePluginDao.replaceForRepo(insertedId, entities)
        logger.i("Plugins", "Added repository '$displayName' (${entities.size} plugins)")

        (
            repositoryDao.getById(insertedId)
                ?: PluginRepositoryEntity(
                    id = insertedId,
                    url = normalizedUrl,
                    name = displayName,
                    enabled = true,
                    pluginCount = entities.size,
                    lastSyncedAt = now,
                )
            ).toDomain()
    }

    suspend fun refreshRepository(repoId: Long): Result<Int> = runCatching {
        val repo = repositoryDao.getById(repoId)
            ?: throw IllegalArgumentException("Repository not found.")
        try {
            val manifestBody = downloadText(repo.url, MAX_MANIFEST_BYTES)
            val manifestItems = PluginManifestParser.parseManifest(manifestBody, json)
            val entities = manifestItems.map { item ->
                AvailablePluginEntity(
                    repoId = repo.id,
                    pluginId = item.id,
                    name = item.name,
                    site = item.site,
                    lang = item.lang,
                    version = item.version,
                    url = item.url,
                    iconUrl = item.iconUrl,
                    signature = item.signature,
                )
            }
            availablePluginDao.replaceForRepo(repo.id, entities)
            repositoryDao.markSynced(repo.id, entities.size, System.currentTimeMillis())
            logger.i("Plugins", "Refreshed repository '${repo.name}' (${entities.size} plugins)")
            entities.size
        } catch (e: Exception) {
            logger.e("Plugins", "Failed to refresh repository '${repo.name}': ${e.message}", e)
            repositoryDao.markError(repo.id, e.message ?: "Failed to sync repository")
            throw e
        }
    }

    suspend fun refreshAllRepositories(): RepoRefreshSummary {
        val repos = repositoryDao.getAllEnabled()
        var succeeded = 0
        var failed = 0
        var totalPlugins = 0
        for (repo in repos) {
            val result = refreshRepository(repo.id)
            result.onSuccess { count ->
                succeeded++
                totalPlugins += count
            }.onFailure {
                failed++
            }
        }
        return RepoRefreshSummary(
            totalRepos = repos.size,
            succeededRepos = succeeded,
            failedRepos = failed,
            totalPlugins = totalPlugins,
        )
    }

    suspend fun setRepositoryEnabled(repoId: Long, enabled: Boolean) {
        repositoryDao.setEnabled(repoId, enabled)
    }

    suspend fun removeRepository(repoId: Long) {
        installedPluginDao.clearSourceRepo(repoId)
        repositoryDao.deleteById(repoId)
    }

    suspend fun installPlugin(plugin: AvailablePlugin): Result<InstalledPlugin> =
        runCatching {
            val scriptCode = downloadText(plugin.url, PluginScriptStorage.MAX_SCRIPT_BYTES)
            val metadata = jsRuntime.inspectPlugin(
                plugin.pluginId,
                scriptCode,
            )

            val savedFile = withContext(Dispatchers.IO) {
                scriptStorage.saveScript(plugin.pluginId, scriptCode)
            }

            val existing = installedPluginDao.getById(plugin.pluginId)
            val now = System.currentTimeMillis()
            val entity = InstalledPluginEntity(
                id = plugin.pluginId,
                name = plugin.name.ifBlank { metadata.name.ifBlank { plugin.pluginId } },
                site = plugin.site.ifBlank { metadata.site },
                lang = plugin.lang.ifBlank { "Unknown" },
                version = plugin.version.ifBlank { metadata.version },
                iconUrl = plugin.iconUrl,
                scriptPath = savedFile.absolutePath,
                sourceRepoId = plugin.repoId,
                sourceUrl = plugin.url,
                signature = plugin.signature,
                isLocalImport = false,
                installedAt = existing?.installedAt ?: now,
                updatedAt = now,
            )
            installedPluginDao.upsert(entity)
            scriptCache[entity.id] = scriptCode
            jsRuntime.invalidateSession(entity.id)
            logger.i("Plugins", "Installed plugin '${entity.name}' (${entity.id} v${entity.version})")
            entity.toDomain()
        }.onFailure { err ->
            logger.e("Plugins", "Failed to install plugin '${plugin.pluginId}': ${err.message}", err)
        }

    suspend fun updatePlugin(pluginId: String): Result<InstalledPlugin> = runCatching {
        val candidates = availablePluginDao.getEnabledByPluginId(pluginId)
        val best = candidates.maxWithOrNull { a, b ->
            PluginVersionComparator.compare(a.version, b.version)
        } ?: throw IllegalStateException("No enabled repository provides '$pluginId'.")

        installPlugin(best.toDomain()).getOrThrow()
    }

    suspend fun importLocalPlugin(
        fileName: String,
        rawScript: String,
    ): Result<InstalledPlugin> = runCatching {
        require(rawScript.isNotBlank()) { "Selected JavaScript file is empty." }
        require(rawScript.toByteArray(Charsets.UTF_8).size <= PluginScriptStorage.MAX_SCRIPT_BYTES) {
            "Selected script exceeds 5 MB limit."
        }

        val fallbackId = fileName
            .substringAfterLast('/')
            .substringBeforeLast('.', missingDelimiterValue = fileName)
            .trim()
            .ifEmpty { "local-plugin-${System.currentTimeMillis()}" }

        val metadata = jsRuntime.inspectPlugin(fallbackId, rawScript)
        val pluginId = metadata.id.trim().ifEmpty { fallbackId }
        val pluginName = metadata.name.trim().ifEmpty { pluginId }
        val pluginSite = metadata.site.trim()

        val savedFile = withContext(Dispatchers.IO) {
            scriptStorage.saveScript(pluginId, rawScript)
        }

        val existing = installedPluginDao.getById(pluginId)
        val now = System.currentTimeMillis()
        val entity = InstalledPluginEntity(
            id = pluginId,
            name = pluginName,
            site = pluginSite,
            lang = existing?.lang ?: "Local",
            version = metadata.version.ifBlank { "0.0.0" },
            iconUrl = existing?.iconUrl.orEmpty(),
            scriptPath = savedFile.absolutePath,
            sourceRepoId = null,
            sourceUrl = null,
            isLocalImport = true,
            installedAt = existing?.installedAt ?: now,
            updatedAt = now,
        )
        installedPluginDao.upsert(entity)
        scriptCache[entity.id] = rawScript
        jsRuntime.invalidateSession(entity.id)
        logger.i("Plugins", "Imported local plugin '${entity.name}' (${entity.id} v${entity.version})")
        entity.toDomain()
    }.onFailure { err ->
        logger.e("Plugins", "Failed to import local plugin '$fileName': ${err.message}", err)
    }

    suspend fun uninstallPlugin(pluginId: String) {
        val existing = installedPluginDao.getById(pluginId)
        scriptCache.remove(pluginId)
        jsRuntime.invalidateSession(pluginId)
        withContext(Dispatchers.IO) {
            scriptStorage.deleteScript(pluginId, existing?.scriptPath)
            keyValueStore.clearPlugin(pluginId)
        }
        installedPluginDao.deleteById(pluginId)
        logger.i("Plugins", "Uninstalled plugin '$pluginId'")
    }

    suspend fun readInstalledPluginScript(pluginId: String): Result<String> = runCatching {
        scriptCache[pluginId]?.let { return@runCatching it }
        val installed = installedPluginDao.getById(pluginId)
            ?: throw IllegalStateException("Plugin '$pluginId' is not installed.")
        val script = withContext(Dispatchers.IO) {
            scriptStorage.readScript(installed.scriptPath)
        }
        scriptCache[pluginId] = script
        script
    }

    /**
     * Exports all configured plugin repositories and installed plugin metadata as a versioned
     * JSON backup payload. Plugin JavaScript source contents are intentionally omitted so
     * restored entries are re-downloaded cleanly from their repositories.
     */
    suspend fun exportPlugins(): Result<String> = runCatching {
        val repos = repositoryDao.observeAll().first()
        val installed = installedPluginDao.getAll()
        val payload = PluginBackupPayload(
            version = PluginBackupPayload.CURRENT_VERSION,
            exportedAt = System.currentTimeMillis(),
            repositories = repos.map { repo ->
                PluginBackupRepository(
                    url = repo.url,
                    name = repo.name,
                    enabled = repo.enabled,
                )
            },
            installedPlugins = installed.map { plugin ->
                PluginBackupEntry(
                    id = plugin.id,
                    name = plugin.name,
                    site = plugin.site,
                    lang = plugin.lang,
                    version = plugin.version,
                    sourceUrl = plugin.sourceUrl,
                )
            },
        )
        val exportJson = Json(json) {
            prettyPrint = true
            encodeDefaults = true
        }
        exportJson.encodeToString(payload)
    }.onFailure { err ->
        logger.e("Plugins", "Failed to export plugin backup: ${err.message}", err)
    }

    /**
     * Validates and restores repositories from a JSON backup created by [exportPlugins].
     * No JavaScript is downloaded or executed during import; returns the count of newly added
     * repositories (skipping any repository URLs already configured).
     */
    suspend fun importPlugins(rawJson: String): Result<Int> = runCatching {
        require(rawJson.isNotBlank()) { "Backup JSON is empty." }
        val strictJson = Json(json) { isLenient = false }
        val payload = strictJson.decodeFromString<PluginBackupPayload>(rawJson)
        require(payload.version in 1..PluginBackupPayload.CURRENT_VERSION) {
            "Unsupported plugin backup version: ${payload.version}"
        }
        require(payload.repositories.isNotEmpty() || payload.installedPlugins.isNotEmpty()) {
            "Backup JSON contains no repositories or installed plugin entries."
        }

        var importedRepos = 0
        for (repo in payload.repositories) {
            val normalizedUrl = PluginManifestParser.normalizeRepositoryUrl(repo.url)
            if (repositoryDao.getByUrl(normalizedUrl) != null) continue
            val displayName = PluginManifestParser.deriveRepositoryName(
                normalizedUrl,
                repo.name.takeIf { it.isNotBlank() },
            )
            repositoryDao.insert(
                PluginRepositoryEntity(
                    url = normalizedUrl,
                    name = displayName,
                    enabled = repo.enabled,
                    pluginCount = 0,
                    lastSyncedAt = null,
                    lastError = null,
                ),
            )
            importedRepos++
        }
        logger.i(
            "Plugins",
            "Imported plugin backup v${payload.version}: $importedRepos new repo(s) " +
                "(${payload.installedPlugins.size} plugin reference(s))",
        )
        importedRepos
    }.onFailure { err ->
        logger.e("Plugins", "Failed to import plugin backup: ${err.message}", err)
    }

    private suspend fun downloadText(url: String, maxBytes: Int): String =
        withContext(Dispatchers.IO) {
            val parsed = url.toHttpUrlOrNull()
                ?: throw IllegalArgumentException("Invalid URL: $url")
            require(parsed.scheme == "http" || parsed.scheme == "https") {
                "Only HTTP/HTTPS URLs are supported."
            }

            val request = Request.Builder()
                .url(parsed)
                .get()
                .build()

            effectiveClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.code} ${response.message} while fetching ${parsed.host}")
                }
                val body = response.body ?: throw IOException("Empty response body from ${parsed.host}")
                val declaredLength = body.contentLength()
                if (declaredLength > maxBytes) {
                    throw IOException("Response exceeds maximum allowed size (${maxBytes / (1024 * 1024)} MB).")
                }
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8 * 1024)
                var total = 0
                body.byteStream().use { input ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        total += read
                        if (total > maxBytes) {
                            throw IOException(
                                "Response exceeds maximum allowed size (${maxBytes / (1024 * 1024)} MB).",
                            )
                        }
                        out.write(buffer, 0, read)
                    }
                }
                out.toString(Charsets.UTF_8.name())
            }
        }

    companion object {
        private const val MAX_MANIFEST_BYTES = 10 * 1024 * 1024 // 10 MB
    }
}

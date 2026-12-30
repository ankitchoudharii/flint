package dev.flint.browser.extensions

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipInputStream

/**
 * Manages installed Chrome content-script extensions (.crx / .zip) and userscripts (.user.js).
 *
 * Stores extracted extension files under `filesDir/flint_extensions/<dirName>/`, persists
 * metadata in `registry.json`, caches script/CSS payloads in memory for fast page-load matching,
 * and backs per-extension `chrome.storage.local` / `GM_*` values with SharedPreferences.
 */
object ExtensionRepository {

    private const val STORAGE_PREFS = "flint_ext_storage"
    private const val REGISTRY_FILE = "registry.json"
    private const val MAX_ARCHIVE_BYTES = 24 * 1024 * 1024 // 24 MiB safety cap
    const val CHROME_WEB_STORE_URL = "https://chromewebstore.google.com/"
    private val STORE_ID_ONLY_REGEX = Regex("^[a-p]{32}$", RegexOption.IGNORE_CASE)
    private val STORE_URL_ID_REGEX = Regex("/detail/(?:[^/]+/)?([a-p]{32})(?:[/?#]|$)", RegexOption.IGNORE_CASE)
    private val QUERY_ID_REGEX = Regex("[?&]id=([a-p]{32})(?:[&#]|$)", RegexOption.IGNORE_CASE)

    private var rootDir: File? = null
    private var storagePrefs: SharedPreferences? = null

    private val _extensions = MutableStateFlow<List<InstalledExtension>>(emptyList())
    val extensions: StateFlow<List<InstalledExtension>> = _extensions.asStateFlow()

    /** Cached file contents keyed by "<dirName>/<relativePath>" to avoid disk reads on page loads. */
    private val fileCache = ConcurrentHashMap<String, String>()

    fun init(context: Context) {
        val appCtx = context.applicationContext
        val dir = File(appCtx.filesDir, "flint_extensions").apply { mkdirs() }
        rootDir = dir
        storagePrefs = appCtx.getSharedPreferences(STORAGE_PREFS, Context.MODE_PRIVATE)
        _extensions.value = loadRegistry(dir)
    }

    fun hasEnabledExtensions(): Boolean = _extensions.value.any { it.enabled }

    fun isStoreExtensionInstalled(storeId: String): Boolean =
        _extensions.value.any { it.storeId.equals(storeId, ignoreCase = true) }

    /**
     * Extracts a 32-character Chrome Web Store extension ID from a store URL or raw ID string.
     */
    fun extractChromeStoreId(urlOrId: String?): String? {
        val trimmed = urlOrId?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (STORE_ID_ONLY_REGEX.matches(trimmed)) return trimmed.lowercase()
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return null
        val host = uri.host?.lowercase().orEmpty()
        val isStoreHost = host == "chromewebstore.google.com" ||
            (host == "chrome.google.com" && (uri.path?.startsWith("/webstore") == true))
        if (!isStoreHost) return null
        val pathMatch = STORE_URL_ID_REGEX.find(uri.path.orEmpty())
        if (pathMatch != null) return pathMatch.groupValues[1].lowercase()
        val queryMatch = QUERY_ID_REGEX.find(trimmed)
        return queryMatch?.groupValues?.get(1)?.lowercase()
    }

    /**
     * Downloads a `.crx` extension directly from the Chrome Web Store and installs it.
     */
    suspend fun installFromChromeWebStore(urlOrId: String): Result<InstalledExtension> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = rootDir ?: throw IllegalStateException("ExtensionRepository not initialized")
                val storeId = extractChromeStoreId(urlOrId)
                    ?: throw IllegalArgumentException("Enter a valid Chrome Web Store URL or 32-character extension ID")
                val crxUrl = "https://clients2.google.com/service/update2/crx" +
                    "?response=redirect&prodversion=131.0.0.0&acceptformat=crx2,crx3" +
                    "&x=id%3D${storeId}%26installsource%3Dondemand%26uc"
                val rawBytes = downloadBytesWithRedirects(crxUrl)
                installArchive(base, rawBytes, "$storeId.crx", storeId = storeId)
            }
        }

    private fun downloadBytesWithRedirects(startUrl: String, maxRedirects: Int = 6): ByteArray {
        var currentUrl = startUrl
        repeat(maxRedirects + 1) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
                )
            }
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")
                        ?: throw IllegalStateException("Redirect without Location header")
                    currentUrl = URL(URL(currentUrl), location).toString()
                    return@repeat
                }
                if (code == 204) {
                    throw IllegalArgumentException("Extension not available for download on Chrome Web Store")
                }
                if (code !in 200..299) {
                    throw IllegalStateException("Chrome Web Store download failed (HTTP $code)")
                }
                return conn.inputStream.use { readBounded(it, MAX_ARCHIVE_BYTES) }
            } finally {
                conn.disconnect()
            }
        }
        throw IllegalStateException("Too many redirects downloading extension")
    }

    fun setEnabled(id: String, enabled: Boolean) {
        _extensions.update { list ->
            val updated = list.map { if (it.id == id) it.copy(enabled = enabled) else it }
            saveRegistry(updated)
            updated
        }
    }

    fun remove(id: String) {
        val target = _extensions.value.firstOrNull { it.id == id } ?: return
        _extensions.update { list ->
            val updated = list.filterNot { it.id == id }
            saveRegistry(updated)
            updated
        }
        // Clear cached files & storage for this extension.
        val prefix = "${target.dirName}/"
        fileCache.keys.filter { it.startsWith(prefix) }.forEach { fileCache.remove(it) }
        rootDir?.let { File(it, target.dirName).deleteRecursively() }
        storagePrefs?.let { prefs ->
            val keyPrefix = "${target.id}:"
            val editor = prefs.edit()
            prefs.all.keys.filter { it.startsWith(keyPrefix) }.forEach { editor.remove(it) }
            editor.apply()
        }
    }

    // ---- per-extension key-value storage (chrome.storage.local / GM_*) -----

    fun getStorageValue(extId: String, key: String): String? =
        storagePrefs?.getString("$extId:$key", null)

    fun setStorageValue(extId: String, key: String, value: String) {
        storagePrefs?.edit()?.putString("$extId:$key", value)?.apply()
    }

    fun removeStorageValue(extId: String, key: String) {
        storagePrefs?.edit()?.remove("$extId:$key")?.apply()
    }

    // ---- matching & payload lookup -----------------------------------------

    fun injectionsForUrl(url: String, runAt: RunAt): List<MatchedInjection> {
        val current = _extensions.value
        if (current.isEmpty()) return emptyList()
        val results = ArrayList<MatchedInjection>(2)
        for (ext in current) {
            if (!ext.enabled) continue
            val cssList = ArrayList<String>()
            val jsList = ArrayList<String>()
            for (rule in ext.contentScripts) {
                if (rule.runAt != runAt) continue
                if (!matchesUrl(url, rule.matches, rule.excludeMatches)) continue
                for (cssPath in rule.cssFiles) {
                    readExtensionFile(ext.dirName, cssPath)?.let { cssList.add(it) }
                }
                for (jsPath in rule.jsFiles) {
                    readExtensionFile(ext.dirName, jsPath)?.let { jsList.add(it) }
                }
            }
            if (cssList.isNotEmpty() || jsList.isNotEmpty()) {
                results.add(
                    MatchedInjection(
                        extensionId = ext.id,
                        extensionName = ext.name,
                        cssContents = cssList,
                        jsContents = jsList,
                    ),
                )
            }
        }
        return results
    }

    private fun readExtensionFile(dirName: String, relPath: String): String? {
        val clean = relPath.trimStart('/', '\\')
        val cacheKey = "$dirName/$clean"
        fileCache[cacheKey]?.let { return it }
        val base = rootDir ?: return null
        val file = File(File(base, dirName), clean)
        if (!file.exists() || !file.isFile) return null
        val text = runCatching { file.readText() }.getOrNull() ?: return null
        fileCache[cacheKey] = text
        return text
    }

    // ---- importing (.crx, .zip, .user.js) ----------------------------------

    suspend fun importFromUri(context: Context, uri: Uri): Result<InstalledExtension> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = rootDir ?: throw IllegalStateException("ExtensionRepository not initialized")
                val displayName = queryDisplayName(context, uri).orEmpty()
                val rawBytes = context.contentResolver.openInputStream(uri)?.use { stream ->
                    readBounded(stream, MAX_ARCHIVE_BYTES)
                } ?: throw IllegalArgumentException("Unable to read selected file")

                if (isZipOrCrx(rawBytes, displayName)) {
                    installArchive(base, rawBytes, displayName)
                } else {
                    val text = rawBytes.toString(Charsets.UTF_8)
                    val fallbackName = displayName.ifBlank { "Userscript" }
                    installUserscriptText(base, text, fallbackName)
                }
            }
        }

    suspend fun installInlineUserscript(
        name: String,
        matchPattern: String,
        jsCode: String,
        runAt: RunAt = RunAt.DOCUMENT_IDLE,
    ): Result<InstalledExtension> = withContext(Dispatchers.IO) {
        runCatching {
            val base = rootDir ?: throw IllegalStateException("ExtensionRepository not initialized")
            val cleanName = name.trim().ifEmpty { "Custom Script" }
            val cleanMatch = matchPattern.trim().ifEmpty { "*://*/*" }
            val scriptContent = if (jsCode.contains("==UserScript==")) {
                jsCode
            } else {
                val runAtStr = when (runAt) {
                    RunAt.DOCUMENT_START -> "document-start"
                    RunAt.DOCUMENT_END -> "document-end"
                    RunAt.DOCUMENT_IDLE -> "document-idle"
                }
                """
                // ==UserScript==
                // @name        $cleanName
                // @version     1.0.0
                // @match       $cleanMatch
                // @run-at      $runAtStr
                // ==/UserScript==
                $jsCode
                """.trimIndent()
            }
            installUserscriptText(base, scriptContent, cleanName)
        }
    }

    private fun installUserscriptText(
        base: File,
        scriptText: String,
        fallbackName: String,
    ): InstalledExtension {
        val id = UUID.randomUUID().toString().take(12)
        val dirName = "ext_$id"
        val extDir = File(base, dirName).apply { mkdirs() }
        File(extDir, "script.user.js").writeText(scriptText)

        var name = fallbackName.removeSuffix(".user.js").removeSuffix(".js")
        var version = "1.0.0"
        var description = "Userscript"
        val matches = mutableListOf<String>()
        val excludes = mutableListOf<String>()
        var runAt = RunAt.DOCUMENT_IDLE

        val headerStart = scriptText.indexOf("==UserScript==")
        val headerEnd = scriptText.indexOf("==/UserScript==")
        if (headerStart >= 0 && headerEnd > headerStart) {
            val header = scriptText.substring(headerStart, headerEnd)
            for (line in header.lines()) {
                val trimmed = line.trim().removePrefix("//").trim()
                if (!trimmed.startsWith("@")) continue
                val parts = trimmed.split(Regex("\\s+"), limit = 2)
                if (parts.size < 2) continue
                val directive = parts[0].lowercase()
                val value = parts[1].trim()
                when (directive) {
                    "@name" -> if (value.isNotEmpty()) name = value
                    "@version" -> if (value.isNotEmpty()) version = value
                    "@description" -> if (value.isNotEmpty()) description = value
                    "@match", "@include" -> matches.add(value)
                    "@exclude", "@exclude-match" -> excludes.add(value)
                    "@run-at" -> runAt = parseRunAt(value)
                }
            }
        }
        if (matches.isEmpty()) matches.add("*://*/*")

        val ext = InstalledExtension(
            id = id,
            name = name,
            version = version,
            description = description,
            kind = ExtensionKind.USERSCRIPT,
            enabled = true,
            dirName = dirName,
            contentScripts = listOf(
                ContentScriptRule(
                    matches = matches,
                    excludeMatches = excludes,
                    jsFiles = listOf("script.user.js"),
                    runAt = runAt,
                ),
            ),
        )
        addExtension(ext)
        return ext
    }

    private fun installArchive(
        base: File,
        rawBytes: ByteArray,
        displayName: String,
        storeId: String? = null,
    ): InstalledExtension {
        val zipBytes = unwrapCrxIfNeeded(rawBytes)
        val id = UUID.randomUUID().toString().take(12)
        val dirName = "ext_$id"
        val extDir = File(base, dirName).apply { mkdirs() }

        try {
            unzipSafely(ByteArrayInputStream(zipBytes), extDir)
            val manifestFile = findManifest(extDir)
                ?: throw IllegalArgumentException("manifest.json not found in archive")
            val manifestRoot = manifestFile.parentFile ?: extDir
            val prefixFromExtDir = if (manifestRoot == extDir) "" else {
                manifestRoot.relativeTo(extDir).path.trim('/') + "/"
            }
            val manifest = JSONObject(manifestFile.readText())
            val rawName = manifest.optString("name", "").ifBlank {
                displayName.removeSuffix(".crx").removeSuffix(".zip").ifBlank { "Chrome Extension" }
            }
            val name = if (rawName.startsWith("__MSG_")) {
                resolveI18nMessage(manifestRoot, manifest.optString("default_locale", "en"), rawName) ?: rawName
            } else rawName

            val rawDesc = manifest.optString("description", "")
            val description = if (rawDesc.startsWith("__MSG_")) {
                resolveI18nMessage(manifestRoot, manifest.optString("default_locale", "en"), rawDesc) ?: rawDesc
            } else rawDesc

            val version = manifest.optString("version", "1.0")
            val permissions = mutableListOf<String>()
            manifest.optJSONArray("permissions")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i).takeIf { it.isNotBlank() }?.let { permissions.add(it) }
                }
            }

            val rules = mutableListOf<ContentScriptRule>()
            manifest.optJSONArray("content_scripts")?.let { csArr ->
                for (i in 0 until csArr.length()) {
                    val obj = csArr.optJSONObject(i) ?: continue
                    val matches = jsonStringList(obj.optJSONArray("matches"))
                    if (matches.isEmpty()) continue
                    val excludes = jsonStringList(obj.optJSONArray("exclude_matches"))
                    val jsFiles = jsonStringList(obj.optJSONArray("js")).map { prefixFromExtDir + it.trimStart('/') }
                    val cssFiles = jsonStringList(obj.optJSONArray("css")).map { prefixFromExtDir + it.trimStart('/') }
                    val runAt = parseRunAt(obj.optString("run_at", "document_idle"))
                    val allFrames = obj.optBoolean("all_frames", false)
                    rules.add(
                        ContentScriptRule(
                            matches = matches,
                            excludeMatches = excludes,
                            jsFiles = jsFiles,
                            cssFiles = cssFiles,
                            runAt = runAt,
                            allFrames = allFrames,
                        ),
                    )
                }
            }

            val ext = InstalledExtension(
                id = id,
                name = name,
                version = version,
                description = description,
                kind = ExtensionKind.CHROME_UNPACKED,
                enabled = true,
                dirName = dirName,
                contentScripts = rules,
                permissions = permissions,
                storeId = storeId,
            )
            addExtension(ext)
            return ext
        } catch (t: Throwable) {
            extDir.deleteRecursively()
            throw t
        }
    }

    private fun addExtension(ext: InstalledExtension) {
        val replaced = if (ext.storeId != null) {
            _extensions.value.filter { it.storeId.equals(ext.storeId, ignoreCase = true) }
        } else {
            emptyList()
        }
        _extensions.update { list ->
            val filtered = if (ext.storeId != null) {
                list.filterNot { it.storeId.equals(ext.storeId, ignoreCase = true) }
            } else {
                list
            }
            val updated = filtered + ext
            saveRegistry(updated)
            updated
        }
        for (old in replaced) {
            val prefix = "${old.dirName}/"
            fileCache.keys.filter { it.startsWith(prefix) }.forEach { fileCache.remove(it) }
            rootDir?.let { File(it, old.dirName).deleteRecursively() }
        }
    }

    // ---- CRX / ZIP helpers -------------------------------------------------

    private fun isZipOrCrx(bytes: ByteArray, fileName: String): Boolean {
        if (bytes.size >= 4) {
            // PK\x03\x04 (ZIP) or Cr24 (CRX)
            if (bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()) return true
            if (bytes[0] == 0x43.toByte() && bytes[1] == 0x72.toByte() &&
                bytes[2] == 0x32.toByte() && bytes[3] == 0x34.toByte()
            ) return true
        }
        val lower = fileName.lowercase()
        return lower.endsWith(".zip") || lower.endsWith(".crx")
    }

    private fun unwrapCrxIfNeeded(bytes: ByteArray): ByteArray {
        if (bytes.size < 16) return bytes
        // Check "Cr24" magic
        if (bytes[0] != 0x43.toByte() || bytes[1] != 0x72.toByte() ||
            bytes[2] != 0x32.toByte() || bytes[3] != 0x34.toByte()
        ) {
            return bytes
        }
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        bb.position(4)
        val version = bb.int
        val zipOffset = when (version) {
            2 -> {
                val pubKeyLen = bb.int
                val sigLen = bb.int
                16 + pubKeyLen + sigLen
            }
            3 -> {
                val headerSize = bb.int
                12 + headerSize
            }
            else -> throw IllegalArgumentException("Unsupported CRX version: $version")
        }
        if (zipOffset <= 0 || zipOffset >= bytes.size) {
            throw IllegalArgumentException("Invalid CRX header offset")
        }
        return bytes.copyOfRange(zipOffset, bytes.size)
    }

    private fun unzipSafely(input: InputStream, destDir: File) {
        val canonicalDest = destDir.canonicalPath
        ZipInputStream(BufferedInputStream(input)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val outFile = File(destDir, entry.name)
                    if (!outFile.canonicalPath.startsWith(canonicalDest + File.separator)) {
                        throw SecurityException("Blocked unsafe zip entry: ${entry.name}")
                    }
                    outFile.parentFile?.mkdirs()
                    outFile.outputStream().use { out -> zis.copyTo(out) }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    private fun findManifest(dir: File): File? {
        val direct = File(dir, "manifest.json")
        if (direct.exists()) return direct
        return dir.listFiles()?.firstOrNull { it.isDirectory && File(it, "manifest.json").exists() }
            ?.let { File(it, "manifest.json") }
    }

    private fun resolveI18nMessage(manifestRoot: File, locale: String, keyToken: String): String? {
        val key = keyToken.removePrefix("__MSG_").removeSuffix("__")
        val msgFile = File(manifestRoot, "_locales/$locale/messages.json")
            .takeIf { it.exists() }
            ?: File(manifestRoot, "_locales/en/messages.json").takeIf { it.exists() }
            ?: return null
        return runCatching {
            JSONObject(msgFile.readText()).optJSONObject(key)?.optString("message")?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    // ---- URL match pattern engine ------------------------------------------

    internal fun matchesUrl(
        url: String,
        matches: List<String>,
        excludeMatches: List<String> = emptyList(),
    ): Boolean {
        if (excludeMatches.any { patternMatches(it, url) }) return false
        return matches.any { patternMatches(it, url) }
    }

    private fun patternMatches(pattern: String, url: String): Boolean {
        val p = pattern.trim()
        if (p == "<all_urls>" || p == "*" || p == "*://*/*") return true
        val parsedUrl = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        val uScheme = parsedUrl.scheme?.lowercase() ?: return false
        val uHost = parsedUrl.host?.lowercase() ?: return false
        val rawPath = parsedUrl.encodedPath.orEmpty().ifEmpty { "/" }
        val uPath = rawPath + (parsedUrl.encodedQuery?.let { "?$it" } ?: "")

        val schemeSep = p.indexOf("://")
        if (schemeSep < 0) {
            return wildcardMatch(p, url)
        }
        val pScheme = p.substring(0, schemeSep).lowercase()
        if (pScheme != "*" && pScheme != uScheme) return false

        val rest = p.substring(schemeSep + 3)
        val slashIdx = rest.indexOf('/')
        val pHost = (if (slashIdx >= 0) rest.substring(0, slashIdx) else rest).lowercase()
        val pPath = if (slashIdx >= 0) rest.substring(slashIdx) else "/*"

        val hostMatched = when {
            pHost == "*" -> true
            pHost.startsWith("*.") -> {
                val base = pHost.substring(2)
                uHost == base || uHost.endsWith(".$base")
            }
            else -> uHost == pHost
        }
        if (!hostMatched) return false
        return wildcardMatch(pPath, uPath)
    }

    private fun wildcardMatch(pattern: String, text: String): Boolean {
        if (pattern == "*" || pattern == "/*") return true
        val regex = buildString {
            append('^')
            for (ch in pattern) {
                when (ch) {
                    '*' -> append(".*")
                    '?' -> append('.')
                    '.', '+', '(', ')', '[', ']', '{', '}', '^', '$', '|', '\\' -> {
                        append('\\').append(ch)
                    }
                    else -> append(ch)
                }
            }
            append('$')
        }
        return Regex(regex, RegexOption.IGNORE_CASE).matches(text)
    }

    // ---- registry persistence ----------------------------------------------

    private fun loadRegistry(dir: File): List<InstalledExtension> {
        val file = File(dir, REGISTRY_FILE)
        if (!file.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText())
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val rules = mutableListOf<ContentScriptRule>()
                    val csArr = o.optJSONArray("contentScripts")
                    if (csArr != null) {
                        for (j in 0 until csArr.length()) {
                            val r = csArr.getJSONObject(j)
                            rules.add(
                                ContentScriptRule(
                                    matches = jsonStringList(r.optJSONArray("matches")),
                                    excludeMatches = jsonStringList(r.optJSONArray("excludeMatches")),
                                    jsFiles = jsonStringList(r.optJSONArray("jsFiles")),
                                    cssFiles = jsonStringList(r.optJSONArray("cssFiles")),
                                    runAt = RunAt.entries.firstOrNull { it.name == r.optString("runAt") }
                                        ?: RunAt.DOCUMENT_IDLE,
                                    allFrames = r.optBoolean("allFrames", false),
                                ),
                            )
                        }
                    }
                    add(
                        InstalledExtension(
                            id = o.getString("id"),
                            name = o.getString("name"),
                            version = o.optString("version", "1.0"),
                            description = o.optString("description", ""),
                            kind = ExtensionKind.entries.firstOrNull { it.name == o.optString("kind") }
                                ?: ExtensionKind.CHROME_UNPACKED,
                            enabled = o.optBoolean("enabled", true),
                            dirName = o.getString("dirName"),
                            contentScripts = rules,
                            permissions = jsonStringList(o.optJSONArray("permissions")),
                            storeId = o.optString("storeId", "").takeIf { it.isNotBlank() },
                            installedAtMs = o.optLong("installedAtMs", 0L),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveRegistry(list: List<InstalledExtension>) {
        val dir = rootDir ?: return
        val arr = JSONArray()
        for (ext in list) {
            val csArr = JSONArray()
            for (r in ext.contentScripts) {
                csArr.put(
                    JSONObject().apply {
                        put("matches", JSONArray(r.matches))
                        put("excludeMatches", JSONArray(r.excludeMatches))
                        put("jsFiles", JSONArray(r.jsFiles))
                        put("cssFiles", JSONArray(r.cssFiles))
                        put("runAt", r.runAt.name)
                        put("allFrames", r.allFrames)
                    },
                )
            }
            arr.put(
                JSONObject().apply {
                    put("id", ext.id)
                    put("name", ext.name)
                    put("version", ext.version)
                    put("description", ext.description)
                    put("kind", ext.kind.name)
                    put("enabled", ext.enabled)
                    put("dirName", ext.dirName)
                    put("contentScripts", csArr)
                    put("permissions", JSONArray(ext.permissions))
                    if (ext.storeId != null) put("storeId", ext.storeId)
                    put("installedAtMs", ext.installedAtMs)
                },
            )
        }
        runCatching { File(dir, REGISTRY_FILE).writeText(arr.toString()) }
    }

    private fun parseRunAt(raw: String): RunAt = when (raw.lowercase().trim()) {
        "document_start", "document-start" -> RunAt.DOCUMENT_START
        "document_end", "document-end" -> RunAt.DOCUMENT_END
        else -> RunAt.DOCUMENT_IDLE
    }

    private fun jsonStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                arr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
            }
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull() ?: uri.lastPathSegment

    private fun readBounded(stream: InputStream, maxBytes: Int): ByteArray {
        val buf = ByteArray(8192)
        val out = java.io.ByteArrayOutputStream()
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n <= 0) break
            total += n
            if (total > maxBytes) {
                throw IllegalArgumentException("Extension archive exceeds ${maxBytes / (1024 * 1024)} MB limit")
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}

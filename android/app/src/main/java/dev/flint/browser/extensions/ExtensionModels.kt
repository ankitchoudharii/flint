package dev.flint.browser.extensions

enum class ExtensionKind {
    CHROME_UNPACKED,
    USERSCRIPT,
}

enum class RunAt {
    DOCUMENT_START,
    DOCUMENT_END,
    DOCUMENT_IDLE,
}

data class ContentScriptRule(
    val matches: List<String>,
    val excludeMatches: List<String> = emptyList(),
    val jsFiles: List<String> = emptyList(),
    val cssFiles: List<String> = emptyList(),
    val runAt: RunAt = RunAt.DOCUMENT_IDLE,
    val allFrames: Boolean = false,
)

data class InstalledExtension(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val kind: ExtensionKind,
    val enabled: Boolean,
    val dirName: String,
    val contentScripts: List<ContentScriptRule>,
    val permissions: List<String> = emptyList(),
    val storeId: String? = null,
    val installedAtMs: Long = System.currentTimeMillis(),
)

data class MatchedInjection(
    val extensionId: String,
    val extensionName: String,
    val cssContents: List<String>,
    val jsContents: List<String>,
)

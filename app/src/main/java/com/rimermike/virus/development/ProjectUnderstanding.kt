package com.rimermike.virus.development

/**
 * Bounded, rebuildable project inspection. Project contents are treated as data:
 * this component never executes scripts, follows external paths, or changes files.
 */
data class ProjectUnderstandingReport(
    val projectId: String,
    val detectedKind: ProjectKind,
    val languages: Map<String, Int>,
    val filesVisited: Int,
    val directoriesVisited: Int,
    val truncated: Boolean,
    val candidatePaths: List<String>,
    val sourceContext: List<ProjectTextDocument>,
    val warnings: List<String>
) {
    fun renderSummary(): String = buildString {
        append("Тип проекта: ").append(detectedKind)
        append("\nЯзыки: ").append(
            languages.entries.sortedByDescending { it.value }
                .joinToString(", ") { "${it.key} (${it.value})" }.ifBlank { "не определены" }
        )
        append("\nФайлов обнаружено: ").append(filesVisited)
        append("\nПапок просмотрено: ").append(directoriesVisited)
        append("\nФайлов исходного кода выбрано для контекста: ").append(sourceContext.size)
        if (truncated) append("\nОбход ограничен защитными лимитами; индекс неполный.")
        if (warnings.isNotEmpty()) append("\nПредупреждения: ").append(warnings.joinToString("; "))
        if (candidatePaths.isNotEmpty()) {
            append("\n\nКлючевые файлы:")
            candidatePaths.take(30).forEach { append("\n• ").append(it) }
        }
    }

    /** Bounded text for a future assistant-context integration; never includes arbitrary binary files. */
    fun renderSourceContext(maxChars: Int = DEFAULT_CONTEXT_CHARS): String {
        require(maxChars in 1..MAX_CONTEXT_CHARS)
        val output = StringBuilder()
        sourceContext.forEach { document ->
            if (output.length >= maxChars) return@forEach
            val header = "\n\n--- ${document.relativePath} ---\n"
            if (output.length + header.length >= maxChars) return@forEach
            output.append(header)
            val remaining = maxChars - output.length
            output.append(document.content.take(remaining))
        }
        return output.toString()
    }

    companion object {
        const val DEFAULT_CONTEXT_CHARS = 48_000
        const val MAX_CONTEXT_CHARS = 96_000
    }
}

class ProjectUnderstanding(private val workspaceProvider: ProjectWorkspaceProvider) {
    fun inspect(workspace: ProjectWorkspace): ProjectUnderstandingReport {
        require(workspace.providerId == workspaceProvider.providerId) {
            "Для проекта недоступен соответствующий поставщик рабочей папки."
        }
        val queue = ArrayDeque<Pair<String, Int>>()
        queue.add("" to 0)
        val visitedDirectories = mutableSetOf<String>()
        val files = mutableListOf<ProjectEntry>()
        val warnings = mutableListOf<String>()
        var truncated = false

        while (queue.isNotEmpty()) {
            if (visitedDirectories.size >= MAX_DIRECTORIES || files.size >= MAX_FILES) {
                truncated = true
                break
            }
            val (directory, depth) = queue.removeFirst()
            if (!visitedDirectories.add(directory)) continue
            val children = try {
                workspaceProvider.listEntries(workspace, directory)
            } catch (error: Exception) {
                warnings += "Не удалось прочитать каталог '${directory.ifBlank { "/" }}': ${error.message ?: error.javaClass.simpleName}"
                continue
            }
            for (entry in children) {
                if (entry.isDirectory) {
                    val name = entry.relativePath.substringAfterLast('/').lowercase()
                    if (depth < MAX_DEPTH && name !in IGNORED_DIRECTORIES) {
                        queue.add(entry.relativePath to depth + 1)
                    } else if (depth >= MAX_DEPTH) {
                        truncated = true
                    }
                } else {
                    if (files.size >= MAX_FILES) {
                        truncated = true
                        break
                    }
                    if (entry.relativePath.substringAfterLast('/').startsWith(".")) continue
                    files += entry
                }
            }
        }

        val languages = linkedMapOf<String, Int>()
        files.forEach { entry ->
            val language = languageFor(entry.relativePath) ?: return@forEach
            languages[language] = (languages[language] ?: 0) + 1
        }
        val paths = files.map { it.relativePath }.toSet()
        val kind = detectKind(paths)
        val candidates = files.filter { isContextCandidate(it.relativePath) }
            .sortedWith(compareBy<ProjectEntry> { candidatePriority(it.relativePath) }.thenBy { it.relativePath })
            .take(MAX_CONTEXT_FILES)
        val context = mutableListOf<ProjectTextDocument>()
        var contextBytes = 0
        candidates.forEach { entry ->
            if (contextBytes >= MAX_CONTEXT_BYTES) return@forEach
            try {
                val remaining = (MAX_CONTEXT_BYTES - contextBytes).coerceAtMost(MAX_SINGLE_FILE_BYTES)
                val document = workspaceProvider.readText(workspace, entry.relativePath, remaining)
                contextBytes += document.content.toByteArray(Charsets.UTF_8).size
                context += document
            } catch (error: Exception) {
                warnings += "Файл пропущен ${entry.relativePath}: ${error.message ?: error.javaClass.simpleName}"
            }
        }
        return ProjectUnderstandingReport(
            projectId = workspace.id,
            detectedKind = kind,
            languages = languages,
            filesVisited = files.size,
            directoriesVisited = visitedDirectories.size,
            truncated = truncated,
            candidatePaths = candidates.map { it.relativePath },
            sourceContext = context,
            warnings = warnings.take(MAX_WARNINGS)
        )
    }

    private fun detectKind(paths: Set<String>): ProjectKind {
        val lower = paths.map { it.lowercase() }.toSet()
        val hasGradle = lower.any { it == "settings.gradle" || it == "settings.gradle.kts" } ||
            lower.any { it == "build.gradle" || it == "build.gradle.kts" }
        val androidMarker = lower.any { it.endsWith("src/main/AndroidManifest.xml") } ||
            lower.any { path ->
                (path.endsWith("build.gradle") || path.endsWith("build.gradle.kts")) &&
                    path.substringAfterLast('/').let { it == "build.gradle" || it == "build.gradle.kts" }
            } && lower.any { it.endsWith("AndroidManifest.xml") }
        if (hasGradle && androidMarker) return ProjectKind.ANDROID_GRADLE
        if (hasGradle) return ProjectKind.JVM_GRADLE
        if (lower.any { it == "package.json" || it == "index.html" || it.endsWith("/index.html") }) return ProjectKind.WEB
        if (lower.any { it == "pyproject.toml" || it == "requirements.txt" || it == "setup.py" }) return ProjectKind.PYTHON
        if (lower.any { it == "cmakelists.txt" || it.endsWith(".cpp") || it.endsWith(".cc") || it.endsWith(".hpp") }) return ProjectKind.CPP
        return ProjectKind.UNKNOWN
    }

    private fun languageFor(path: String): String? = when (path.substringAfterLast('.').lowercase()) {
        "kt", "kts" -> "Kotlin"
        "java" -> "Java"
        "js", "jsx", "mjs", "cjs" -> "JavaScript"
        "ts", "tsx" -> "TypeScript"
        "html", "htm" -> "HTML"
        "css", "scss" -> "CSS"
        "py" -> "Python"
        "cpp", "cc", "cxx", "c", "h", "hpp", "hh" -> "C/C++"
        "json" -> "JSON"
        "xml" -> "XML"
        "gradle" -> "Gradle"
        "md" -> "Markdown"
        "toml", "yaml", "yml" -> "Config"
        else -> null
    }

    private fun isContextCandidate(path: String): Boolean {
        val lower = path.lowercase()
        if (lower.substringAfterLast('/') in setOf("readme.md", "settings.gradle", "settings.gradle.kts",
                "build.gradle", "build.gradle.kts", "package.json", "pyproject.toml", "requirements.txt",
                "cmakelists.txt", "manifest.xml", "androidmanifest.xml")) return true
        return languageFor(path) in setOf("Kotlin", "Java", "JavaScript", "TypeScript", "HTML", "CSS", "Python", "C/C++")
    }

    private fun candidatePriority(path: String): Int {
        val name = path.substringAfterLast('/').lowercase()
        return when (name) {
            "readme.md" -> 0
            "settings.gradle", "settings.gradle.kts", "package.json", "pyproject.toml", "cmakelists.txt" -> 1
            "build.gradle", "build.gradle.kts", "requirements.txt" -> 2
            "androidmanifest.xml", "index.html" -> 3
            else -> 10
        }
    }

    companion object {
        private const val MAX_DIRECTORIES = 128
        private const val MAX_FILES = 1_200
        private const val MAX_DEPTH = 8
        private const val MAX_CONTEXT_FILES = 16
        private const val MAX_SINGLE_FILE_BYTES = 32 * 1024
        private const val MAX_CONTEXT_BYTES = 192 * 1024
        private const val MAX_WARNINGS = 20
        private val IGNORED_DIRECTORIES = setOf(
            ".git", ".gradle", ".idea", ".dart_tool", "build", "node_modules",
            "dist", "out", "target", "__pycache__", ".venv", "venv"
        )
    }
}

package com.rimermike.virus.development

/**
 * Heuristic, bounded symbol/import index built only from documents already read by
 * ProjectUnderstanding. It does not execute project code or claim compiler-grade resolution.
 */
data class ProjectSymbol(
    val name: String,
    val kind: String,
    val relativePath: String,
    val line: Int,
    val declaration: String
)

data class ProjectImport(
    val target: String,
    val relativePath: String,
    val line: Int,
    val kind: String
)

data class ProjectSymbolIndex(
    val symbols: List<ProjectSymbol>,
    val imports: List<ProjectImport>,
    val indexedFiles: Int,
    val truncated: Boolean
) {
    fun relatedPaths(query: String, limit: Int = 8): List<String> {
        require(limit in 1..32)
        val terms = TOKEN.findAll(query.lowercase()).map { it.value }.toSet()
        if (terms.isEmpty()) return emptyList()
        val scores = linkedMapOf<String, Int>()
        symbols.forEach { symbol ->
            val name = symbol.name.lowercase()
            val score = terms.fold(0) { total, term ->
                total + when {
                    name == term -> 8
                    name.contains(term) -> 4
                    term.contains(name) && name.length >= 3 -> 2
                    else -> 0
                }
            }
            if (score > 0) scores[symbol.relativePath] = (scores[symbol.relativePath] ?: 0) + score
        }
        imports.forEach { item ->
            val target = item.target.lowercase()
            val score = terms.fold(0) { total, term -> total + if (target.contains(term)) 2 else 0 }
            if (score > 0) scores[item.relativePath] = (scores[item.relativePath] ?: 0) + score
        }
        return scores.entries.sortedWith(
            compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }
        ).take(limit).map { it.key }
    }

    fun render(maxChars: Int = DEFAULT_RENDER_CHARS): String {
        require(maxChars in 1..MAX_RENDER_CHARS)
        val out = StringBuilder()
        out.append("Индекс символов и импортов (эвристический; компиляторное разрешение имён не выполнялось).\n")
        out.append("Файлов проиндексировано: ").append(indexedFiles)
        out.append("; объявлений: ").append(symbols.size)
        out.append("; импортов: ").append(imports.size)
        if (truncated) out.append("; индекс ограничен лимитами")
        out.append("\n")
        symbols.take(MAX_SYMBOLS_IN_PROMPT).forEach {
            appendBounded(out, "• ${it.kind} ${it.name} — ${it.relativePath}:${it.line} [${it.declaration}]\n", maxChars)
        }
        if (out.length < maxChars && imports.isNotEmpty()) {
            appendBounded(out, "\nИмпорты и зависимости файлов:\n", maxChars)
            imports.take(MAX_IMPORTS_IN_PROMPT).forEach {
                appendBounded(out, "• ${it.relativePath}:${it.line} → ${it.target} (${it.kind})\n", maxChars)
            }
        }
        return out.toString()
    }

    companion object {
        const val DEFAULT_RENDER_CHARS = 12_000
        const val MAX_RENDER_CHARS = 24_000
        private const val MAX_SYMBOLS_IN_PROMPT = 100
        private const val MAX_IMPORTS_IN_PROMPT = 100
        private val TOKEN = Regex("[\\p{L}_][\\p{L}\\p{N}_]{1,63}")

        private fun appendBounded(out: StringBuilder, value: String, maxChars: Int) {
            if (out.length >= maxChars) return
            out.append(value.take(maxChars - out.length))
        }
    }
}

object ProjectSymbolIndexer {
    private const val MAX_SYMBOLS = 2_000
    private const val MAX_IMPORTS = 3_000
    private const val MAX_DECLARATION_CHARS = 180

    fun build(documents: List<ProjectTextDocument>): ProjectSymbolIndex {
        val symbols = mutableListOf<ProjectSymbol>()
        val imports = mutableListOf<ProjectImport>()
        var truncated = false
        documents.forEach { document ->
            val extension = document.relativePath.substringAfterLast('.', "").lowercase()
            if (extension !in SUPPORTED_EXTENSIONS) return@forEach
            document.content.lineSequence().forEachIndexed { index, rawLine ->
                val line = rawLine.trim()
                if (line.isBlank() || line.startsWith("//") || line.startsWith("/*") ||
                    line.startsWith("*") || line.startsWith("# ") || line.startsWith("<!--")) {
                    return@forEachIndexed
                }
                parseImport(extension, line)?.let { target ->
                    if (imports.size < MAX_IMPORTS) {
                        imports += ProjectImport(target, document.relativePath, index + 1, importKind(extension))
                    } else truncated = true
                }
                parseDeclaration(extension, line)?.let { declaration ->
                    if (symbols.size < MAX_SYMBOLS) {
                        symbols += ProjectSymbol(
                            declaration.first, declaration.second, document.relativePath,
                            index + 1, line.take(MAX_DECLARATION_CHARS)
                        )
                    } else truncated = true
                }
            }
        }
        return ProjectSymbolIndex(
            symbols = symbols.distinctBy { "${it.relativePath}:${it.line}:${it.name}" },
            imports = imports.distinctBy { "${it.relativePath}:${it.line}:${it.target}" },
            indexedFiles = documents.count { it.relativePath.substringAfterLast('.', "").lowercase() in SUPPORTED_EXTENSIONS },
            truncated = truncated
        )
    }

    private fun parseImport(extension: String, line: String): String? {
        return when (extension) {
            "kt", "java" -> IMPORT_PACKAGE.find(line)?.groupValues?.get(1)
            "py" -> PY_FROM.find(line)?.groupValues?.get(1)
                ?: PY_IMPORT.find(line)?.groupValues?.get(1)?.substringBefore(" as ")?.trim()
            "js", "jsx", "mjs", "cjs", "ts", "tsx" ->
                JS_FROM.find(line)?.groupValues?.get(1) ?: JS_REQUIRE.find(line)?.groupValues?.get(1)
            "cpp", "cc", "cxx", "h", "hpp", "hh", "c" -> CPP_INCLUDE.find(line)?.groupValues?.get(1)
            else -> null
        }?.take(240)
    }

    private fun parseDeclaration(extension: String, line: String): Pair<String, String>? {
        val match = when (extension) {
            "kt", "java" -> JVM_DECLARATION.find(line)
            "py" -> PY_DECLARATION.find(line)
            "js", "jsx", "mjs", "cjs", "ts", "tsx" -> JS_DECLARATION.find(line)
            "cpp", "cc", "cxx", "h", "hpp", "hh", "c" -> CPP_DECLARATION.find(line)
            else -> null
        } ?: return null
        return match.groupValues[2] to match.groupValues[1].lowercase()
    }

    private fun importKind(extension: String): String = when (extension) {
        "kt", "java" -> "package"
        "py" -> "python"
        "cpp", "cc", "cxx", "h", "hpp", "hh", "c" -> "include"
        else -> "module"
    }

    private val SUPPORTED_EXTENSIONS = setOf(
        "kt", "java", "py", "js", "jsx", "mjs", "cjs", "ts", "tsx",
        "cpp", "cc", "cxx", "c", "h", "hpp", "hh"
    )
    private val IMPORT_PACKAGE = Regex("^import\\s+(?:static\\s+)?([A-Za-z_][\\w.*]*(?:\\.[A-Za-z_*][\\w*]*)*)")
    private val PY_FROM = Regex("^from\\s+([\\w.]+)\\s+import\\b")
    private val PY_IMPORT = Regex("^import\\s+([\\w.]+)")
    private val JS_FROM = Regex("""^import\b.*?\sfrom\s*["']([^"']+)["']""")
    private val JS_REQUIRE = Regex("""(?:require\s*\(\s*|import\s*\(\s*)["']([^"']+)["']""")
    private val CPP_INCLUDE = Regex("""^#include\s*[<"]([^>"]+)[>"]""")
    private val JVM_DECLARATION = Regex(
        "^(?:(?:public|protected|private|internal|abstract|open|final|sealed|data|static|suspend|inline|override|lateinit|const)\\s+)*(class|interface|object|enum\\s+class|fun|val|var|typealias|record|enum)\\s+(?:<[^>]+>\\s*)?([A-Za-z_][A-Za-z0-9_]*)"
    )
    private val PY_DECLARATION = Regex("^(async\\s+def|def|class)\\s+([A-Za-z_][A-Za-z0-9_]*)")
    private val JS_DECLARATION = Regex(
        "^(?:(?:export|default|async|declare|abstract)\\s+)*(class|function|const|let|var|interface|type|enum)\\s+([A-Za-z_$][A-Za-z0-9_$]*)"
    )
    private val CPP_DECLARATION = Regex(
        "^(?:(?:template\\s*<.*?>)\\s*)?(class|struct|enum|namespace)\\s+([A-Za-z_][A-Za-z0-9_]*)"
    )
}

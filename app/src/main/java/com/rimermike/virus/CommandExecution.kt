package com.rimermike.virus

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

internal data class ValidatedCommand(val name: String, val arguments: List<String>)

internal object CommandValidator {
    private val allowed = setOf("ls", "cat", "date", "uname", "getprop", "df", "ps", "id", "stat", "wc", "head", "tail", "grep", "find", "du")

    fun validate(raw: String): Result<ValidatedCommand> = runCatching {
        require(raw.isNotBlank()) { "Пустая команда." }
        require(raw.length <= 512) { "Команда длиннее 512 символов." }
        require(raw.none { it == ';' || it == '|' || it == '&' || it == '>' || it == '<' || it == '$' || it == '`' || it == '\n' || it == '\r' }) {
            "Shell-цепочки, перенаправления и подстановки отключены."
        }
        val tokens = tokenize(raw) ?: error("Незакрытая кавычка.")
        require(tokens.isNotEmpty()) { "Пустая команда." }
        val name = tokens.first()
        require(name in allowed || name in setOf("help", "pwd", "echo", "whoami", "clear")) {
            "Команда '$name' не разрешена."
        }
        val args = tokens.drop(1)
        when (name) {
            "cat" -> require(args.size == 1) { "cat принимает ровно один путь." }
            "uname", "id", "pwd", "whoami", "clear", "help" -> require(args.isEmpty()) { "У команды $name нет аргументов." }
            "date" -> require(args.isEmpty()) { "Дополнительные параметры date отключены." }
            "ls", "find" -> require(args.size <= 1) { "$name принимает не более одного пути." }
            "getprop" -> require(args.size <= 1) { "getprop принимает не более одного имени свойства." }
            "stat", "wc", "head", "tail", "du" -> require(args.size == 1) { "$name принимает ровно один путь внутри рабочей папки." }
            "grep" -> require(args.size == 2) { "grep принимает текст для поиска и один путь." }
            "df", "ps" -> require(args.isEmpty()) { "Дополнительные параметры $name отключены." }
        }
        ValidatedCommand(name, args)
    }

    private fun tokenize(value: String): List<String>? {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var started = false
        for (char in value) {
            if (quote != null) {
                if (char == quote) quote = null else current.append(char)
            } else when {
                char == '"' || char == '\'' -> { quote = char; started = true }
                char.isWhitespace() -> if (started) {
                    result += current.toString(); current.setLength(0); started = false
                }
                else -> { current.append(char); started = true }
            }
        }
        if (quote != null) return null
        if (started) result += current.toString()
        return result
    }
}

internal data class ProcessResult(val output: String, val exitCode: Int?, val timedOut: Boolean, val truncated: Boolean)

internal object CommandResultParser {
    fun format(result: ProcessResult): String = buildString {
        append(result.output.ifBlank { "(пустой вывод)" })
        if (result.timedOut) append("\nОшибка: превышено ограничение времени (5 секунд).")
        else if (result.exitCode != null && result.exitCode != 0) append("\nКод завершения: ").append(result.exitCode)
        if (result.truncated) append("\n…вывод обрезан до 16 384 байт…")
    }
}

/** Drains process output concurrently to avoid pipe-buffer deadlocks and enforces time/output limits. */
internal object ProcessMonitor {
    fun run(arguments: List<String>, directory: File, timeoutMs: Long = 5_000, maxBytes: Int = 16_384): ProcessResult {
        val process = ProcessBuilder(arguments).directory(directory).redirectErrorStream(true).start()
        val captured = ByteArrayOutputStream(maxBytes)
        var truncated = false
        val reader = Thread {
            process.inputStream.use { input ->
                val buffer = ByteArray(2_048)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    synchronized(captured) {
                        val remaining = maxBytes - captured.size()
                        if (remaining > 0) captured.write(buffer, 0, minOf(count, remaining))
                        if (count > remaining) truncated = true
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        if (!finished) {
            process.destroy()
            if (!process.waitFor(150, TimeUnit.MILLISECONDS)) process.destroyForcibly()
        }
        reader.join(300)
        val output = synchronized(captured) { String(captured.toByteArray(), Charsets.UTF_8).trim() }
        return ProcessResult(output, if (finished) process.exitValue() else null, !finished, truncated)
    }
}

/** Runs a small, bounded sequence of individually validated commands; no script syntax or shell is evaluated. */
internal class ScriptRunner(private val commandRunner: (String) -> String) {
    fun run(commands: List<String>): String {
        if (commands.isEmpty()) return "Сценарий пуст."
        if (commands.size > 10) return "Сценарий ограничен 10 командами."
        return commands.mapIndexed { index, command ->
            val validation = CommandValidator.validate(command)
            if (validation.isFailure) return "Шаг ${index + 1} отклонён: ${validation.exceptionOrNull()?.message}"
            "[${index + 1}] $command\n${commandRunner(command)}"
        }.joinToString("\n\n")
    }
}

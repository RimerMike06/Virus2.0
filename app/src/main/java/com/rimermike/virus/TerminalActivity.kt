package com.rimermike.virus

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors

class TerminalActivity : Activity() {
    private val terminalBackgroundColor = Color.rgb(10, 15, 23)
    private val terminalForegroundColor = Color.rgb(188, 235, 202)
    private val terminalMutedColor = Color.rgb(139, 158, 177)
    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var output: TextView
    private lateinit var command: EditText
    private lateinit var scroll: ScrollView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = terminalBackgroundColor
        window.navigationBarColor = terminalBackgroundColor

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(12))
            setBackgroundColor(Color.rgb(10, 15, 23))
        }
        root.addView(TextView(this).apply {
            text = "VIRUS / TERMINAL"
            textSize = 19f
            setTextColor(terminalForegroundColor)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "Изолированная среда приложения • команды help"
            textSize = 12f
            setTextColor(terminalMutedColor)
        })
        scroll = ScrollView(this)
        output = TextView(this).apply {
            textSize = 13f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(terminalForegroundColor)
            setPadding(dp(8), dp(12), dp(8), dp(12))
            text = "VIRUS terminal ready.\nРабочая папка: ${filesDir.absolutePath}\nВведите help для списка команд.\n\n$ "
        }
        scroll.addView(output)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        command = EditText(this).apply {
            hint = "Введите команду"
            setHintTextColor(terminalMutedColor)
            setTextColor(Color.WHITE)
            typeface = android.graphics.Typeface.MONOSPACE
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_DONE
            setBackgroundColor(Color.rgb(28, 38, 51))
            setPadding(dp(10), 0, dp(10), 0)
            setOnEditorActionListener { _, action, _ ->
                if (action == EditorInfo.IME_ACTION_DONE) { executeCommand(); true } else false
            }
        }
        row.addView(command, LinearLayout.LayoutParams(0, dp(48), 1f))
        row.addView(Button(this).apply { text = "Выполнить"; setOnClickListener { executeCommand() } })
        root.addView(row)
        root.addView(Button(this).apply {
            text = "Очистить экран"
            setOnClickListener { output.text = "$ "; }
        })
        setContentView(root)
    }

    private fun executeCommand() {
        val raw = command.text?.toString()?.trim().orEmpty()
        if (raw.isBlank()) return
        command.text.clear()
        append("\n$ $raw\n")
        executor.execute {
            val result = TerminalCommandRunner(filesDir).run(raw)
            runOnUiThread { append(result + "\n\n$ ") }
        }
    }

    private fun append(value: String) {
        output.append(value)
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

internal class TerminalCommandRunner(private val workingDirectory: File) {
    fun run(raw: String): String {
        if (raw.length > 512) return "Ошибка: команда слишком длинная (максимум 512 символов)."
        if (raw.any { it == ';' || it == '|' || it == '&' || it == '>' || it == '<' || it == '$' || it == '`' || it == '\n' || it == '\r' }) {
            return "Команды shell-цепочек, перенаправления и подстановки отключены."
        }
        val args = tokenize(raw) ?: return "Ошибка: проверь кавычки и аргументы."
        if (args.isEmpty()) return ""
        val name = args.first()
        val rest = args.drop(1)
        return try {
            when (name) {
                "help" -> "Доступные команды:\nhelp — справка\npwd — текущая папка\nls [путь] — список файлов\ncat <файл> — прочитать файл\necho <текст> — вывести текст\ndate — дата и время\nwhoami — идентификатор приложения\nuname — сведения о системе\ngetprop [имя] — свойства Android\ndf — свободное место\nps — список процессов\nclear — очистить экран (введите команду в поле)"
                "pwd" -> workingDirectory.absolutePath
                "echo" -> rest.joinToString(" ")
                "whoami" -> "uid=${android.os.Process.myUid()} appId=${workingDirectory.absolutePath}"
                "clear" -> "Экран можно очистить кнопкой ниже."
                "ls" -> runSystem(listOf("/system/bin/ls", "-la") + rest)
                "cat" -> if (rest.size != 1) "Использование: cat <файл>" else runSystem(listOf("/system/bin/cat", rest[0]))
                "date" -> runSystem(listOf("/system/bin/date") + rest)
                "uname" -> runSystem(listOf("/system/bin/uname", "-a"))
                "getprop" -> runSystem(listOf("/system/bin/getprop") + rest)
                "df" -> runSystem(listOf("/system/bin/df") + rest)
                "ps" -> runSystem(listOf("/system/bin/ps") + rest)
                "id" -> runSystem(listOf("/system/bin/id"))
                else -> "Команда '$name' не разрешена. Введи help."
            }
        } catch (error: Exception) {
            "Ошибка выполнения: ${error.message ?: "неизвестная ошибка"}"
        }
    }

    private fun runSystem(arguments: List<String>): String {
        val process = ProcessBuilder(arguments)
            .directory(workingDirectory)
            .redirectErrorStream(true)
            .start()
        return try {
            if (!process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
                process.destroyForcibly()
                "Ошибка: превышено ограничение времени (5 секунд)."
            } else {
                val bytes = process.inputStream.use { input ->
                    val captured = ByteArrayOutputStream(16_384)
                    val buffer = ByteArray(4_096)
                    while (captured.size() < 16_384) {
                        val count = input.read(buffer, 0, minOf(buffer.size, 16_384 - captured.size()))
                        if (count <= 0) break
                        captured.write(buffer, 0, count)
                    }
                    captured.toByteArray()
                }
                val text = String(bytes, Charsets.UTF_8).trim()
                if (text.isBlank()) "(пустой вывод)" else text + if (bytes.size >= 16_384) "\n…вывод обрезан…" else ""
            }
        } finally {
            process.destroy()
        }
    }

    private fun tokenize(value: String): List<String>? {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var tokenStarted = false
        for (char in value) {
            if (quote != null) {
                if (char == quote) quote = null else current.append(char)
            } else when {
                char == '"' || char == '\'' -> { quote = char; tokenStarted = true }
                char.isWhitespace() -> {
                    if (tokenStarted) { result += current.toString(); current.setLength(0); tokenStarted = false }
                }
                else -> { current.append(char); tokenStarted = true }
            }
        }
        if (quote != null) return null
        if (tokenStarted) result += current.toString()
        return result
    }
}

package com.rimermike.virus

import android.app.Activity
import android.app.AlertDialog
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
            text = "Запустить безопасный сценарий"
            setOnClickListener {
                val scriptInput = EditText(this@TerminalActivity).apply {
                    hint = "Одна разрешённая команда на строку"
                    minLines = 4
                    maxLines = 8
                    inputType = android.text.InputType.TYPE_CLASS_TEXT or
                        android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                }
                AlertDialog.Builder(this@TerminalActivity)
                    .setTitle("Ограниченный сценарий")
                    .setMessage("До 10 команд. Каждая команда проверяется отдельно. Shell-синтаксис, цепочки и запись файлов запрещены.")
                    .setView(scriptInput)
                    .setPositiveButton("Выполнить") { _, _ ->
                        val lines = scriptInput.text.toString().lineSequence()
                            .map { it.trim() }.filter { it.isNotEmpty() }.toList()
                        if (lines.isEmpty()) return@setPositiveButton
                        append("\\n$ script ( ${lines.size} команд )\\n")
                        executor.execute {
                            val result = TerminalCommandRunner(filesDir).runScript(lines)
                            runOnUiThread { append(result + "\\n\\n$ ") }
                        }
                    }
                    .setNegativeButton("Отмена", null)
                    .show()
            }
        })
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
        val command = CommandValidator.validate(raw).getOrElse {
            return "Ошибка проверки команды: ${it.message ?: "недопустимая команда"}"
        }
        val rest = command.arguments
        return try {
            when (command.name) {
                "help" -> "Доступные команды:\nhelp — справка\npwd — текущая папка\nls [путь] — список файлов\nfind [путь] — поиск файлов до 4 уровней\ncat <файл> — прочитать файл\nhead <файл> / tail <файл> — первые/последние 50 строк\ngrep <текст> <файл> — поиск текста\nstat <путь> — метаданные файла\nwc <файл> — строки, слова и байты\ndu <путь> — размер файла или папки\necho <текст> — вывести текст\ndate — дата и время\nwhoami — идентификатор приложения\nuname — сведения о системе\ngetprop [имя] — свойства Android\ndf — свободное место\nps — список процессов\nid — идентификатор процесса\nclear — очистить экран"
                "pwd" -> workingDirectory.absolutePath
                "echo" -> rest.joinToString(" ")
                "whoami" -> "uid=${android.os.Process.myUid()} appId=${workingDirectory.absolutePath}"
                "clear" -> "Экран можно очистить кнопкой ниже."
                "ls" -> {
                    val path = rest.firstOrNull()?.let(::resolveSandboxPath)
                    if (rest.isNotEmpty() && path == null) "Ошибка: путь выходит за пределы рабочей папки VIRUS."
                    else runSystem(listOf("/system/bin/ls", "-la") + listOfNotNull(path?.absolutePath))
                }
                "cat" -> {
                    val path = resolveSandboxPath(rest[0])
                    if (path == null) "Ошибка: читать можно только файлы внутри рабочей папки VIRUS."
                    else runSystem(listOf("/system/bin/cat", path.absolutePath))
                }
                "stat", "wc", "head", "tail", "du" -> {
                    val path = resolveSandboxPath(rest[0])
                    if (path == null) "Ошибка: путь выходит за пределы рабочей папки VIRUS."
                    else when (command.name) {
                        "stat" -> runSystem(listOf("/system/bin/stat", path.absolutePath))
                        "wc" -> runSystem(listOf("/system/bin/wc", "-l", "-w", "-c", path.absolutePath))
                        "head" -> runSystem(listOf("/system/bin/head", "-n", "50", path.absolutePath))
                        "tail" -> runSystem(listOf("/system/bin/tail", "-n", "50", path.absolutePath))
                        else -> runSystem(listOf("/system/bin/du", "-h", path.absolutePath))
                    }
                }
                "grep" -> {
                    val path = resolveSandboxPath(rest[1])
                    if (path == null) "Ошибка: искать можно только внутри рабочей папки VIRUS."
                    else runSystem(listOf("/system/bin/grep", "-F", "-n", "--", rest[0], path.absolutePath))
                }
                "find" -> {
                    val path = rest.firstOrNull()?.let(::resolveSandboxPath) ?: if (rest.isEmpty()) workingDirectory.canonicalFile else null
                    if (path == null) "Ошибка: путь выходит за пределы рабочей папки VIRUS."
                    else runSystem(listOf("/system/bin/find", path.absolutePath, "-maxdepth", "4", "-type", "f", "-print"))
                }
                "date" -> runSystem(listOf("/system/bin/date"))
                "uname" -> runSystem(listOf("/system/bin/uname", "-a"))
                "getprop" -> runSystem(listOf("/system/bin/getprop") + rest)
                "df" -> runSystem(listOf("/system/bin/df"))
                "ps" -> runSystem(listOf("/system/bin/ps"))
                "id" -> runSystem(listOf("/system/bin/id"))
                else -> "Команда не поддерживается."
            }
        } catch (error: Exception) {
            "Ошибка выполнения: ${error.message ?: "неизвестная ошибка"}"
        }
    }

    fun runScript(lines: List<String>): String =
        ScriptRunner(::run).run(lines)

    private fun resolveSandboxPath(raw: String): File? {
        val root = workingDirectory.canonicalFile
        val candidate = File(root, raw).canonicalFile
        return candidate.takeIf { it.toPath().startsWith(root.toPath()) }
    }

    private fun runSystem(arguments: List<String>): String =
        CommandResultParser.format(ProcessMonitor.run(arguments, workingDirectory))
}

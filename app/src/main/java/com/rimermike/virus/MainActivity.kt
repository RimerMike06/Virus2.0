package com.rimermike.virus

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private val pageColor = Color.rgb(13, 18, 28)
    private val panelColor = Color.rgb(25, 33, 47)
    private val primaryText = Color.rgb(240, 244, 250)
    private val secondaryText = Color.rgb(166, 180, 199)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = pageColor
        window.navigationBarColor = pageColor
        window.decorView.systemUiVisibility = 0

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(28), dp(22), dp(24))
            setBackgroundColor(pageColor)
        }

        content.addView(label("VIRUS", 34, primaryText, true))
        content.addView(label("2.0  •  ТВОЙ ИИ-НАПАРНИК", 13, secondaryText, true))
        content.addView(space(24))
        content.addView(panel(
            "Ядро VIRUS",
            "Основа приложения установлена. Подключение ИИ-провайдера и инструментов будет добавлено следующими этапами.",
            "СТАТУС: БАЗОВАЯ ВЕРСИЯ"
        ))
        content.addView(space(14))
        content.addView(panel(
            "Голосовое общение",
            "Голосовой движок, непрерывный диалог и активация по слову «Вирус» — в разработке."
        ))
        content.addView(space(14))
        content.addView(panel(
            "Инструменты и разработка",
            "Планируются Termux, работа с файлами, диагностика Android и мастерская программирования."
        ))
        content.addView(space(14))
        content.addView(panel(
            "Безопасность данных",
            "VIRUS не должен удалять файлы, приложения или другие данные без явного подтверждения пользователя."
        ))
        content.addView(space(24))
        content.addView(label(
            "Это первая техническая сборка-платформа. Функции будут подключаться и проверяться поэтапно.",
            13, secondaryText, false
        ))

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        }
        setContentView(scroll)
    }

    private fun panel(title: String, description: String, status: String? = null): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(17), dp(18), dp(17))
            setBackgroundColor(panelColor)
            addView(label(title, 18, primaryText, true))
            addView(space(8))
            addView(label(description, 14, secondaryText, false))
            if (status != null) {
                addView(space(12))
                addView(label(status, 11, Color.rgb(116, 210, 170), true))
            }
        }
    }

    private fun label(text: String, size: Int, color: Int, bold: Boolean): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.START
            setLineSpacing(dp(3).toFloat(), 1f)
        }

    private fun space(height: Int) = TextView(this).apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(height)
        )
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}

package com.rimermike.virus.core

import android.annotation.SuppressLint
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * User-enabled accessibility bridge. It is intentionally inert until the user
 * enables VIRUS in Android Accessibility settings.
 */
class VirusAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun readVisibleTree(): String = onMain {
        val root = rootInActiveWindow ?: return@onMain "Нет активного окна или Android не предоставил дерево интерфейса."
        val lines = mutableListOf<String>()
        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (lines.size >= MAX_NODES || depth > MAX_DEPTH) return
            val text = node.text?.toString()?.take(180).orEmpty()
            val description = node.contentDescription?.toString()?.take(180).orEmpty()
            val viewId = node.viewIdResourceName.orEmpty()
            val bounds = android.graphics.Rect().also(node::getBoundsInScreen)
            if (text.isNotBlank() || description.isNotBlank() || viewId.isNotBlank() || node.isClickable) {
                lines += "${"  ".repeat(depth)}[${node.className?.toString()?.substringAfterLast('.') ?: "View"}]" +
                    (if (text.isNotBlank()) " text=\"$text\"" else "") +
                    (if (description.isNotBlank()) " description=\"$description\"" else "") +
                    (if (viewId.isNotBlank()) " id=$viewId" else "") +
                    (if (node.isClickable) " clickable" else "") +
                    " bounds=${bounds.flattenToString()}"
            }
            for (index in 0 until node.childCount) {
                if (lines.size >= MAX_NODES) break
                node.getChild(index)?.let { visit(it, depth + 1) }
            }
        }
        visit(root, 0)
        return if (lines.isEmpty()) "Активное окно найдено, но доступных элементов интерфейса нет."
        else "Дерево активного окна (ограничено $MAX_NODES элементами):\n" + lines.joinToString("\n")
    }

    fun tapText(query: String): Pair<Boolean, String> = onMain {
        require(query.isNotBlank()) { "Укажи текст или описание элемента для нажатия." }
        val root = rootInActiveWindow ?: return@onMain false to "Нет активного окна."
        val matches = root.findAccessibilityNodeInfosByText(query)
        val target = matches.firstOrNull() ?: return@onMain false to "Элемент с текстом «$query» не найден."
        var clickable: AccessibilityNodeInfo? = target
        while (clickable != null && !clickable.isClickable) clickable = clickable.parent
        val success = (clickable ?: target).performAction(AccessibilityNodeInfo.ACTION_CLICK)
        if (success) true to "Android принял команду нажатия элемента «$query»."
        else false to "Android отклонил нажатие элемента «$query»."
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): CompletableFuture<Boolean> {
        val result = CompletableFuture<Boolean>()
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        onMain {
            val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) { result.complete(true) }
                override fun onCancelled(gestureDescription: GestureDescription?) { result.complete(false) }
            }, null)
            if (!accepted) result.complete(false)
        }
        return result
    }

    @SuppressLint("NewApi")
    fun captureScreenshot(): File {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            "Системный снимок экрана через Accessibility API доступен начиная с Android 11."
        }
        // Keep only the newest screenshot in the private cache; older captures may
        // contain personal information and are not needed by the current vision tool.
        latestScreenshotFile?.delete()
        latestScreenshotFile = null
        cacheDir.listFiles()?.filter { it.name.startsWith("virus-screen-") }?.forEach { it.delete() }
        val future = CompletableFuture<File>()
        onMain { takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(screenshot: ScreenshotResult) {
                var bitmap: Bitmap? = null
                try {
                    bitmap = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                        ?: throw IllegalStateException("Не удалось преобразовать системный буфер снимка.")
                    val output = File(cacheDir, "virus-screen-${System.currentTimeMillis()}.png")
                    output.outputStream().use { stream ->
                        check(bitmap!!.compress(Bitmap.CompressFormat.PNG, 100, stream)) {
                            "Не удалось записать PNG снимок."
                        }
                    }
                    latestScreenshotFile = output
                    future.complete(output)
                } catch (error: Exception) {
                    future.completeExceptionally(error)
                } finally {
                    bitmap?.recycle()
                    screenshot.hardwareBuffer.close()
                }
            }

            override fun onFailure(errorCode: Int) {
                future.completeExceptionally(IllegalStateException("Android не разрешил снимок экрана. Код: $errorCode"))
            }
        }) }
        return future.get(SCREENSHOT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    }

    private fun <T> onMain(block: () -> T): T {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return block()
        val future = CompletableFuture<T>()
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            try { future.complete(block()) } catch (error: Throwable) { future.completeExceptionally(error) }
        }
        return future.get(5, TimeUnit.SECONDS)
    }

    companion object {
        private const val MAX_NODES = 120
        private const val MAX_DEPTH = 12
        private const val SCREENSHOT_TIMEOUT_SECONDS = 12L
        @Volatile private var instance: VirusAccessibilityService? = null
        @Volatile private var latestScreenshotFile: File? = null

        fun current(): VirusAccessibilityService? = instance
        fun latestScreenshot(): File? = latestScreenshotFile?.takeIf { it.isFile }

        /** True only while the exact screenshot shown in the approval dialog is still current and unchanged. */
        fun matchesCurrentScreenshot(path: String, expectedSha256: String): Boolean {
            val current = latestScreenshotFile?.takeIf { it.isFile } ?: return false
            if (current.absolutePath != path) return false
            return try {
                ApprovalResourceFingerprint.sha256(current) == expectedSha256
            } catch (_: Exception) {
                false
            }
        }
    }
}

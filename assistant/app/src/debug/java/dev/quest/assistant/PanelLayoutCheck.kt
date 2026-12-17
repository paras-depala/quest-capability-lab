package dev.quest.assistant

import android.app.Activity
import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.widget.Button
import kotlin.math.abs
import android.graphics.Rect
import android.os.Bundle
import android.view.ContextThemeWrapper
import android.view.View
import java.io.File
import kotlin.math.roundToInt

/** Named debug job. Only a new, detached panel is drawn, never the user's window. */
class PanelLayoutCheck : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        if (arguments?.getString("job") != "rosie-panel") {
            finish(Activity.RESULT_CANCELED, Bundle())
            return
        }
        start()
    }

    override fun onStart() {
        val report = Bundle()
        var passed = true
        for ((width, height) in listOf(960 to 720, 420 to 620, 640 to 320)) {
            val result = try {
                render(width, height)
            } catch (_: Exception) {
                "render-failed"
            }
            report.putString("panel_${width}x$height", result)
            if (result != "verified") passed = false
        }
        finish(if (passed) Activity.RESULT_OK else Activity.RESULT_CANCELED, report)
    }

    private fun render(width: Int, height: Int): String {
        // Measure at device density, then draw at one pixel per dp. Only one
        // other bitmap of at most 960 × 720 is needed for the active layout.
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            var result = "render-failed"
            runOnMainSync {
                try {
                    val theme = ContextThemeWrapper(targetContext, android.R.style.Theme_Material_NoActionBar)
                    val panel = RosiePanel(theme)
                    val density = theme.resources.displayMetrics.density
                    fun exact(dp: Int) = View.MeasureSpec.makeMeasureSpec(
                        (dp * density).roundToInt(), View.MeasureSpec.EXACTLY
                    )
                    panel.measure(exact(width), exact(height))
                    panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
                    check(!panel.isAttachedToWindow)
                    val canvas = Canvas(image)
                    canvas.scale(width.toFloat() / panel.width, height.toFloat() / panel.height)
                    panel.draw(canvas)
                    result = inspect(panel, image)
                    if (result == "verified") {
                        // Exercise the opposite layout without starting a session or using audio.
                        panel.voice(true, "Listening across apps", true)
                        panel.showMode("Work")
                        panel.stop.visibility = View.VISIBLE
                        panel.composer.setText("Sample draft")
                        panel.status.text = "Working…"
                        panel.status.visibility = View.VISIBLE
                        panel.measure(exact(width), exact(height))
                        panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
                        val working = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        try {
                            val preview = Canvas(working)
                            preview.scale(width.toFloat() / panel.width, height.toFloat() / panel.height)
                            panel.draw(preview)
                            result = inspect(panel, working, working = true)
                        } finally {
                            working.recycle()
                        }
                    }
                } catch (_: Exception) {
                    // Keep the instrumentation thread able to finish and report failures.
                    result = "render-failed"
                }
            }
            if (result != "render-failed") {
                File(targetContext.cacheDir, "rosie-$width.png").outputStream().use {
                    check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            return result
        } finally {
            image.recycle()
        }
    }

    // A node with a title and valid bounds can still have its text drawn off-screen.
    // Require visible ink inside the text area, excluding the icon and button edges.
    private fun visibleLabel(button: Button, rect: Rect, panel: RosiePanel, bitmap: Bitmap): Boolean {
        val left = (rect.left + button.compoundPaddingLeft) * bitmap.width / panel.width
        val right = (rect.right - button.compoundPaddingRight) * bitmap.width / panel.width
        val top = (rect.top + rect.height() / 4) * bitmap.height / panel.height
        val bottom = (rect.bottom - rect.height() / 4) * bitmap.height / panel.height
        val ink = button.currentTextColor
        var pixels = 0
        for (y in top until bottom) for (x in left until right) {
            val pixel = bitmap.getPixel(x, y)
            val delta = abs(Color.red(ink) - Color.red(pixel)) +
                abs(Color.green(ink) - Color.green(pixel)) + abs(Color.blue(ink) - Color.blue(pixel))
            if (delta < 140 && ++pixels >= 8) return true
        }
        return false
    }

    private fun inspect(panel: RosiePanel, bitmap: Bitmap, working: Boolean = false): String {
        if (!working && panel.stop.visibility == View.VISIBLE) return "stop-visible-while-idle"
        val controls = mutableListOf(
            "talk" to panel.talk, "send" to panel.send, "composer" to panel.composer,
            "menu" to panel.menu, "history" to panel.history
        )
        if (working) controls.add("stop" to panel.stop)
        controls.add("new-chat" to panel.newChat)
        controls.add("chat" to panel.chat)
        controls.add("work" to panel.work)
        controls.add("tools" to panel.tools)
        val bounds = mutableMapOf<String, Rect>()
        for ((name, control) in controls) {
            val rect = Rect(0, 0, control.width, control.height)
            if (rect.isEmpty) return "$name-empty"
            // isShown() always returns false for a detached hierarchy.
            var current: View = control
            while (current !== panel) {
                if (current.visibility != View.VISIBLE || current.alpha <= 0f) return "$name-hidden"
                val parent = current.parent as? View ?: return "$name-missing"
                rect.offset(current.left - parent.scrollX, current.top - parent.scrollY)
                if (!Rect(0, 0, parent.width, parent.height).contains(rect)) return "$name-clipped"
                current = parent
            }
            if (control is Button && control.text.isNotEmpty() && !visibleLabel(control, rect, panel, bitmap)) {
                return "$name-label-missing"
            }
            for ((other, previous) in bounds) {
                if (Rect.intersects(previous, rect)) return "$name-overlaps-$other"
            }
            bounds[name] = rect
        }
        return "verified"
    }
}

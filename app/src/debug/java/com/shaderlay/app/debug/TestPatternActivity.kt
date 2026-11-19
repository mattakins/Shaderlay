package com.shaderlay.app.debug

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController

/**
 * Stands in for an emulator: draws a small image scaled up with nearest-neighbor and black bars.
 * Extras: w, h (original size, default 160x144), scale (0 = largest whole number).
 */
class TestPatternActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val w = intent.getIntExtra("w", 160)
        val h = intent.getIntExtra("h", 144)
        val scale = intent.getIntExtra("scale", 0)
        // "frame" (default), "noframe", "darkedge" (black border inside the game), "dark" (mostly black)
        val style = intent.getStringExtra("style") ?: "frame"
        setContentView(PatternView(this, w, h, scale, style))
        window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private class PatternView(context: Context, w: Int, h: Int, private val scale: Int, style: String) : View(context) {
        private val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            val edge = if (style == "darkedge") w / 10 else 0
            for (y in 0 until h) for (x in 0 until w) {
                val checker = ((x / 8) + (y / 8)) % 2 == 0
                val r = (x * 255 / w)
                val g = (y * 255 / h)
                val b = if (checker) 200 else 60
                val dark = style == "dark" && !(x in w / 3 until w / 3 + 12 && y in h / 2 until h / 2 + 12)
                val inEdge = x < edge || y < edge || x >= w - edge || y >= h - edge
                setPixel(x, y, if (dark || inEdge) Color.BLACK else Color.rgb(r, g, b))
            }
            // A white frame and a cross so orientation and edges are easy to check.
            if (style == "frame") {
                for (x in 0 until w) { setPixel(x, 0, Color.WHITE); setPixel(x, h - 1, Color.WHITE) }
                for (y in 0 until h) { setPixel(0, y, Color.WHITE); setPixel(w - 1, y, Color.WHITE) }
            }
            for (i in 0 until minOf(w, h) / 3) setPixel(10 + i, 10, Color.RED)
            for (i in 0 until minOf(w, h) / 3) setPixel(10, 10 + i, Color.GREEN)
        }
        private val paint = Paint().apply { isFilterBitmap = false }
        private var frame = 0

        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(Color.BLACK)
            val k = if (scale > 0) scale else minOf(width / bitmap.width, height / bitmap.height).coerceAtLeast(1)
            val dw = bitmap.width * k
            val dh = bitmap.height * k
            val left = (width - dw) / 2
            val top = (height - dh) / 2
            canvas.drawBitmap(bitmap, null, Rect(left, top, left + dw, top + dh), paint)
            // A moving block keeps frames coming, like a running game.
            val bx = (frame % bitmap.width)
            paint.color = Color.YELLOW
            canvas.drawRect(
                (left + bx * k).toFloat(), (top + (bitmap.height - 12) * k).toFloat(),
                (left + (bx + 4) * k).toFloat(), (top + (bitmap.height - 8) * k).toFloat(), paint,
            )
            frame++
            postInvalidateOnAnimation()
        }
    }
}

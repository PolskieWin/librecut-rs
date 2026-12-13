package org.libre.cut.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

data class FontPreset(val id: String, val label: String, val typeface: Typeface)

data class StickerPreset(val id: String, val label: String, val category: String)

/**
 * Rasterizes styled text overlays, TikTok-style highlighted offline captions, and vector shapes/stickers
 * into crisp RGBA8 Bitmaps uploaded directly as GPU textures in Vulkan or OpenGL ES 3.0.
 */
object TextTextureRenderer {

    val fontPresets: List<FontPreset> = listOf(
        FontPreset("sans-bold", "Studio Bold", Typeface.create("sans-serif", Typeface.BOLD)),
        FontPreset("sans-black", "Impact Sans", Typeface.create("sans-serif-black", Typeface.NORMAL)),
        FontPreset("sans-condensed", "Condensed", Typeface.create("sans-serif-condensed", Typeface.BOLD)),
        FontPreset("sans-light", "Editorial Thin", Typeface.create("sans-serif-light", Typeface.NORMAL)),
        FontPreset("sans-medium", "Clean Medium", Typeface.create("sans-serif-medium", Typeface.NORMAL)),
        FontPreset("serif-bold", "Cinema Serif", Typeface.create(Typeface.SERIF, Typeface.BOLD)),
        FontPreset("serif-italic", "Classic Italic", Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)),
        FontPreset("mono-bold", "Timecode Mono", Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)),
        FontPreset("casual", "Creator Hand", Typeface.create("casual", Typeface.BOLD)),
        FontPreset("cursive", "Script", Typeface.create("cursive", Typeface.BOLD)),
    )

    val stickerPresets: List<StickerPreset> = listOf(
        StickerPreset("arrow_right", "Arrow Right", "Arrows"),
        StickerPreset("arrow_up", "Arrow Up", "Arrows"),
        StickerPreset("callout_pill", "Callout Pill", "Callouts"),
        StickerPreset("badge_live", "REC Badge", "Badges"),
        StickerPreset("badge_star", "Star Burst", "Badges"),
        StickerPreset("frame_focus", "Focus Box", "Shapes"),
        StickerPreset("badge_new", "NEW Tag", "Badges"),
        StickerPreset("heart_glow", "Heart", "Shapes"),
    )

    fun resolveTypeface(context: Context, fontId: String): Typeface {
        // Prefer bundled TTF if present in assets/fonts/<fontId>.ttf, otherwise resolve built-in family
        return try {
            Typeface.createFromAsset(context.assets, "fonts/$fontId.ttf")
        } catch (_: Throwable) {
            fontPresets.firstOrNull { it.id == fontId }?.typeface ?: Typeface.DEFAULT_BOLD
        }
    }

    fun renderTextBitmap(
        context: Context,
        spec: TextOverlaySpec,
        canvasWidth: Int,
        canvasHeight: Int,
        localTimeSec: Float = 0f,
    ): Bitmap {
        val w = canvasWidth.coerceIn(128, 1920)
        val h = canvasHeight.coerceIn(128, 1920)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        if (spec.content.isBlank()) return bmp

        val displayText = when (spec.animation) {
            TextAnimationKind.TYPEWRITER -> {
                val chars = ((localTimeSec * 18f).toInt()).coerceIn(1, spec.content.length)
                spec.content.take(chars)
            }
            else -> spec.content
        }

        val scaleFactor = w / 720f
        val textSizePx = (spec.fontSizeSp * 2.2f * scaleFactor).coerceIn(20f, 180f)
        val tf = resolveTypeface(context, spec.fontId)

        val fillPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = tf
            textSize = textSizePx
            color = spec.colorArgb.toInt()
            letterSpacing = spec.letterSpacing
            if (spec.shadowEnabled) {
                setShadowLayer(6f * scaleFactor, 0f, 3f * scaleFactor, Color.argb(180, 0, 0, 0))
            }
        }

        val maxTextWidth = (w * 0.86f).toInt().coerceAtLeast(64)
        val layout = StaticLayout.Builder.obtain(displayText, 0, displayText.length, fillPaint, maxTextWidth)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, spec.lineSpacing.coerceIn(0.8f, 2.0f))
            .build()

        // Compute animation transforms
        var animScale = 1f
        var animAlpha = 1f
        var animOffsetY = 0f
        when (spec.animation) {
            TextAnimationKind.FADE -> animAlpha = (localTimeSec / 0.35f).coerceIn(0f, 1f)
            TextAnimationKind.POP -> {
                val p = (localTimeSec / 0.25f).coerceIn(0f, 1f)
                animScale = 0.6f + 0.4f * p + 0.12f * sin(p * Math.PI).toFloat()
            }
            TextAnimationKind.SLIDE_UP -> {
                val p = (localTimeSec / 0.3f).coerceIn(0f, 1f)
                animOffsetY = (1f - p) * 60f * scaleFactor
                animAlpha = p
            }
            TextAnimationKind.BOUNCE -> {
                val p = (localTimeSec / 0.45f).coerceIn(0f, 1f)
                animOffsetY = -abs(sin(p * Math.PI * 2.0)).toFloat() * (1f - p) * 45f * scaleFactor
            }
            else -> Unit
        }

        val cx = w / 2f
        val cy = h / 2f + animOffsetY

        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(animScale, animScale)
        fillPaint.alpha = (Color.alpha(spec.colorArgb.toInt()) * animAlpha).toInt().coerceIn(0, 255)

        val contentW = (0 until layout.lineCount).maxOfOrNull { layout.getLineWidth(it) } ?: maxTextWidth.toFloat()
        val contentH = layout.height.toFloat()
        val padX = 24f * scaleFactor
        val padY = 14f * scaleFactor

        // Optional rounded background pill
        val bgAlpha = Color.alpha(spec.bgColorArgb.toInt())
        if (bgAlpha > 0) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = spec.bgColorArgb.toInt()
                alpha = (bgAlpha * animAlpha).toInt().coerceIn(0, 255)
            }
            val rect = RectF(
                -contentW / 2f - padX,
                -contentH / 2f - padY,
                contentW / 2f + padX,
                contentH / 2f + padY
            )
            val rad = spec.bgRadius * scaleFactor
            canvas.drawRoundRect(rect, rad, rad, bgPaint)
        }

        canvas.translate(-maxTextWidth / 2f, -contentH / 2f)

        // Optional outline stroke
        if (spec.strokeWidth > 0.1f) {
            val strokePaint = TextPaint(fillPaint).apply {
                style = Paint.Style.STROKE
                strokeWidth = spec.strokeWidth * 2f * scaleFactor
                strokeJoin = Paint.Join.ROUND
                color = spec.strokeColorArgb.toInt()
                alpha = (255 * animAlpha).toInt().coerceIn(0, 255)
                clearShadowLayer()
            }
            val strokeLayout = StaticLayout.Builder.obtain(displayText, 0, displayText.length, strokePaint, maxTextWidth)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(0f, spec.lineSpacing.coerceIn(0.8f, 2.0f))
                .build()
            strokeLayout.draw(canvas)
        }

        layout.draw(canvas)
        canvas.restore()
        return bmp
    }

    fun renderStickerBitmap(stickerId: String, canvasWidth: Int, canvasHeight: Int): Bitmap {
        val w = canvasWidth.coerceIn(128, 1080)
        val h = canvasHeight.coerceIn(128, 1080)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = w / 2f
        val cy = h / 2f
        val unit = min(w, h) * 0.22f

        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = unit * 0.12f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        when (stickerId) {
            "arrow_right" -> {
                fill.color = Color.parseColor("#FF7A3D")
                val p = Path().apply {
                    moveTo(cx - unit, cy - unit * 0.28f)
                    lineTo(cx + unit * 0.1f, cy - unit * 0.28f)
                    lineTo(cx + unit * 0.1f, cy - unit * 0.65f)
                    lineTo(cx + unit, cy)
                    lineTo(cx + unit * 0.1f, cy + unit * 0.65f)
                    lineTo(cx + unit * 0.1f, cy + unit * 0.28f)
                    lineTo(cx - unit, cy + unit * 0.28f)
                    close()
                }
                canvas.drawPath(p, fill)
            }
            "arrow_up" -> {
                fill.color = Color.parseColor("#38BDF8")
                val p = Path().apply {
                    moveTo(cx - unit * 0.28f, cy + unit)
                    lineTo(cx - unit * 0.28f, cy - unit * 0.1f)
                    lineTo(cx - unit * 0.65f, cy - unit * 0.1f)
                    lineTo(cx, cy - unit)
                    lineTo(cx + unit * 0.65f, cy - unit * 0.1f)
                    lineTo(cx + unit * 0.28f, cy - unit * 0.1f)
                    lineTo(cx + unit * 0.28f, cy + unit)
                    close()
                }
                canvas.drawPath(p, fill)
            }
            "badge_live" -> {
                fill.color = Color.parseColor("#E11D48")
                canvas.drawRoundRect(RectF(cx - unit * 1.1f, cy - unit * 0.45f, cx + unit * 1.1f, cy + unit * 0.45f), unit * 0.45f, unit * 0.45f, fill)
                fill.color = Color.WHITE
                canvas.drawCircle(cx - unit * 0.6f, cy, unit * 0.16f, fill)
                val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    textSize = unit * 0.45f
                    typeface = Typeface.DEFAULT_BOLD
                    textAlign = Paint.Align.LEFT
                }
                canvas.drawText("REC", cx - unit * 0.3f, cy + unit * 0.16f, tp)
            }
            "frame_focus" -> {
                stroke.color = Color.parseColor("#FACC15")
                val r = unit * 1.15f
                val corner = unit * 0.4f
                // 4 viewfinder corners
                canvas.drawLine(cx - r, cy - r, cx - r + corner, cy - r, stroke)
                canvas.drawLine(cx - r, cy - r, cx - r, cy - r + corner, stroke)
                canvas.drawLine(cx + r, cy - r, cx + r - corner, cy - r, stroke)
                canvas.drawLine(cx + r, cy - r, cx + r, cy - r + corner, stroke)
                canvas.drawLine(cx - r, cy + r, cx - r + corner, cy + r, stroke)
                canvas.drawLine(cx - r, cy + r, cx - r, cy + r - corner, stroke)
                canvas.drawLine(cx + r, cy + r, cx + r - corner, cy + r, stroke)
                canvas.drawLine(cx + r, cy + r, cx + r, cy + r - corner, stroke)
            }
            "heart_glow" -> {
                fill.color = Color.parseColor("#FB7185")
                val p = Path().apply {
                    moveTo(cx, cy + unit * 0.85f)
                    cubicTo(cx - unit * 1.3f, cy + unit * 0.1f, cx - unit * 0.9f, cy - unit * 0.95f, cx, cy - unit * 0.25f)
                    cubicTo(cx + unit * 0.9f, cy - unit * 0.95f, cx + unit * 1.3f, cy + unit * 0.1f, cx, cy + unit * 0.85f)
                    close()
                }
                canvas.drawPath(p, fill)
            }
            else -> {
                fill.color = Color.parseColor("#FF7A3D")
                canvas.drawRoundRect(RectF(cx - unit * 1.1f, cy - unit * 0.5f, cx + unit * 1.1f, cy + unit * 0.5f), unit * 0.5f, unit * 0.5f, fill)
                val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.parseColor("#111218")
                    textSize = unit * 0.42f
                    typeface = Typeface.DEFAULT_BOLD
                    textAlign = Paint.Align.CENTER
                }
                val label = stickerPresets.firstOrNull { it.id == stickerId }?.label?.uppercase() ?: "TAG"
                canvas.drawText(label.take(8), cx, cy + unit * 0.15f, tp)
            }
        }
        return bmp
    }
}

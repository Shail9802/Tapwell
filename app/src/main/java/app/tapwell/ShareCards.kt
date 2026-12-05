package app.tapwell

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** What a share card celebrates. Only what's shown here leaves the phone, and only when the user shares it. */
internal sealed interface ShareMoment {
    data class Streak(val habitTitle: String, val days: Int, val best: Int, val completions: Int) : ShareMoment
    data class BadgeEarned(val badge: Badge, val earnedAt: Long) : ShareMoment
    /** [detail] is already formatted, e.g. "1 L of 1 L" for Water or "Done today". */
    data class GoalReached(val habitTitle: String, val detail: String, val streak: Int) : ShareMoment
}

/** Card colours, taken from the app's current theme so cards follow the wallpaper palette. */
internal data class CardColors(val background: Int, val content: Int, val accent: Int)

private const val WIDTH = 1080
private const val HEIGHT = 1350
private const val SITE = "https://shail9802.github.io/Tapwell/"

internal fun shareText(moment: ShareMoment): String = when (moment) {
    is ShareMoment.Streak ->
        if (moment.days == 1) "Day 1 of a new ${moment.habitTitle} streak with Tapwell 🔥 $SITE"
        else "${moment.days} days in a row of ${moment.habitTitle} with Tapwell 🔥 $SITE"
    is ShareMoment.GoalReached ->
        "Hit my ${moment.habitTitle} goal today with Tapwell 🎉" +
            (if (moment.streak >= 2) " That’s ${moment.streak} days in a row." else "") + " $SITE"
    is ShareMoment.BadgeEarned ->
        "I unlocked “${moment.badge.title}” ${moment.badge.emoji} in Tapwell: ${moment.badge.detail.removeSuffix(".").replaceFirstChar { it.lowercase() }}. $SITE"
}

internal fun shareCardImage(moment: ShareMoment, colors: CardColors): Bitmap {
    val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(colors.background)
    // A soft accent panel behind the hero, inset from the edges.
    val panel = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colors.accent; alpha = 40 }
    canvas.drawRoundRect(RectF(72f, 72f, WIDTH - 72f, HEIGHT - 72f), 96f, 96f, panel)

    fun paint(size: Float, bold: Boolean = false, alpha: Int = 255, color: Int = colors.content) =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color; this.alpha = alpha; textSize = size
            typeface = if (bold) Typeface.create(Typeface.DEFAULT, Typeface.BOLD) else Typeface.DEFAULT
        }

    // Lay out every line first, then centre the block between the top of the panel and the footer.
    val blocks = mutableListOf<Pair<StaticLayout, Float>>()
    fun block(text: String, textPaint: TextPaint, gapAfter: Float) {
        blocks += StaticLayout.Builder.obtain(text, 0, text.length, textPaint, WIDTH - 240)
            .setAlignment(Layout.Alignment.ALIGN_CENTER).setMaxLines(3).setIncludePad(false)
            .setEllipsize(android.text.TextUtils.TruncateAt.END).build() to gapAfter
    }

    when (moment) {
        is ShareMoment.Streak -> {
            block("🔥", paint(170f), 0f)
            block(moment.days.toString(), paint(260f, bold = true, color = colors.accent), 0f)
            block("day streak", paint(68f, bold = true), 56f)
            block(moment.habitTitle, paint(80f, bold = true), 24f)
            val times = if (moment.completions == 1) "1 time logged" else "${"%,d".format(moment.completions)} times logged"
            block("Best ${moment.best} ${if (moment.best == 1) "day" else "days"} · $times", paint(44f, alpha = 200), 0f)
        }
        is ShareMoment.GoalReached -> {
            block("🎉", paint(200f), 36f)
            block("DAILY GOAL REACHED", paint(46f, bold = true, color = colors.accent).apply { letterSpacing = .12f }, 28f)
            block(moment.habitTitle, paint(104f, bold = true), 28f)
            block(moment.detail, paint(56f, alpha = 220), if (moment.streak >= 2) 48f else 0f)
            if (moment.streak >= 2) block("🔥 ${streakText(moment.streak)}", paint(56f, bold = true), 0f)
        }
        is ShareMoment.BadgeEarned -> {
            block(moment.badge.emoji, paint(220f), 40f)
            block("BADGE UNLOCKED", paint(46f, bold = true, color = colors.accent).apply { letterSpacing = .12f }, 28f)
            block(moment.badge.title, paint(96f, bold = true), 32f)
            block(moment.badge.detail, paint(52f, alpha = 220), 36f)
            val date = Instant.ofEpochMilli(moment.earnedAt).atZone(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG))
            block(date, paint(42f, alpha = 180), 0f)
        }
    }
    val top = 120f
    val bottom = HEIGHT - 240f
    var y = top + ((bottom - top) - blocks.sumOf { (layout, gap) -> (layout.height + gap).toDouble() }.toFloat()) / 2
    for ((layout, gap) in blocks) {
        canvas.save()
        canvas.translate(120f, y)
        layout.draw(canvas)
        canvas.restore()
        y += layout.height + gap
    }
    val footer = paint(44f, bold = true, alpha = 210)
    footer.textAlign = Paint.Align.CENTER
    canvas.drawText("Tracked with Tapwell", WIDTH / 2f, HEIGHT - 140f, footer)
    return bitmap
}

/** Writes the card to Tapwell's private cache and opens Android's share sheet; nothing is saved to the gallery. */
internal fun shareMoment(activity: Activity, moment: ShareMoment, colors: CardColors) {
    val uri = runCatching {
        val folder = File(activity.cacheDir, "shared").apply { mkdirs() }
        folder.listFiles()?.forEach { it.delete() }
        val file = File(folder, "tapwell-${System.currentTimeMillis()}.png")
        file.outputStream().use { shareCardImage(moment, colors).compress(Bitmap.CompressFormat.PNG, 100, it) }
        FileProvider.getUriForFile(activity, "${activity.packageName}.share", file)
    }.getOrNull()
    val send = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, shareText(moment))
    if (uri != null) {
        send.setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, uri)
    } else {
        send.setType("text/plain")
    }
    activity.startActivity(Intent.createChooser(send, when (moment) {
        is ShareMoment.Streak -> "Share your streak"
        is ShareMoment.BadgeEarned -> "Share your badge"
        is ShareMoment.GoalReached -> "Share your goal"
    }))
}

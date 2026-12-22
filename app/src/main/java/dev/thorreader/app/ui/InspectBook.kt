package dev.thorreader.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.LightingColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.thorreader.app.PageTheme
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.Book3D
import dev.thorreader.app.engine.BookFace
import dev.thorreader.app.engine.Rot
import dev.thorreader.app.engine.V3
import dev.thorreader.app.importer.BookFormat
import dev.thorreader.app.io.BackCovers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** The faces' pictures for the 3D book. */
class InspectTextures(
    val front: Bitmap,
    val back: Bitmap,
    val spine: Bitmap,
    /** Fore-edge (page lines run up and down). */
    val edgeSide: Bitmap,
    /** Top / bottom (page lines run across). */
    val edgeTopBottom: Bitmap,
    /** The back cover came from the book file (not generated). */
    val ownBack: Boolean,
) {
    fun recycle() = listOf(front, back, spine, edgeSide, edgeTopBottom).forEach { if (!it.isRecycled) it.recycle() }
}

/**
 * "Inspect book": the state of the 3D book on the top screen. Everything the Canvas reads is
 * snapshot state, so it only redraws when something changes (a drag, a coast, an animation).
 */
class InspectState(val book: Book, from: RectF?, series: String? = null) {
    /** Its cover in the library: it rises from there, and shrinks back into it (looked up again when closing). */
    var from by mutableStateOf(from)

    val comic = runCatching { BookFormat.valueOf(book.format).comic }.getOrDefault(false)

    /**
     * A manga volume / chapter: its series ([series] when opened from a collection). Then the top
     * screen shows the series' collection and the 3D book is on the bottom screen. A book of a
     * book series too, once its list is known (Dune 1-6) - a lone book with an unknown series
     * keeps its description.
     */
    val collection: String? = series ?: MangaShelf.seriesOf(book) ?: MangaShelf.bookSeriesOf(book)?.takeIf { s ->
        runCatching { ThorApp.instance.bookSeries.lists[dev.thorreader.app.data.seriesKey(s)] }.getOrNull()?.books?.isNotEmpty() == true
    }
    private val reflowable = runCatching { BookFormat.valueOf(book.format).reflowable }.getOrDefault(true)

    /** Pages as printed (books: estimated from the source count; comics / PDF: real pages). */
    val printedPages: Int = Book3D.printedPages(book.pageCount, reflowable)
    val pagesEstimated: Boolean = reflowable

    /** Thickness from the SOURCE page count (comic images / PDF pages / EPUB reference pages). */
    var model by mutableStateOf(Book3D(0.66f, Book3D.thicknessRatio(printedPages, comic && !book.rtl), book.rtl))
        private set
    var textures by mutableStateOf<InspectTextures?>(null)
        private set
    var rot by mutableStateOf(Rot.IDENTITY)
    var zoom by mutableFloatStateOf(1f)

    /** 0 = still in its library row, 1 = the 3D book in the middle (enter / exit animation). */
    var enter by mutableFloatStateOf(0f)

    /** Last touch / button (restarts the idle-spin timer). */
    var lastTouch by mutableLongStateOf(System.nanoTime())
    var closing by mutableStateOf(false)

    /**
     * "Read" was pressed: the open animation has taken over from the 3D book. Inspect draws no
     * book any more (the bottom screen shows the animation) but keeps the bottom screen until the
     * reader has it, so the launcher never shows through in between.
     */
    var handingOff by mutableStateOf(false)

    fun touched() {
        lastTouch = System.nanoTime()
    }

    suspend fun load(app: ThorApp) {
        val front = app.loadCover(book)
        val aspect = front.width.toFloat() / max(1, front.height)
        model = Book3D(aspect, Book3D.thicknessRatio(printedPages, comic && !book.rtl), book.rtl)
        textures = withContext(Dispatchers.IO) { buildTextures(app, book, front, model) }
        Log.i(TAG, "Inspect '${book.title}': ${book.pageCount} source pages (~$printedPages printed), thickness ${"%.3f".format(model.d)} of the height, ${if (textures?.ownBack == true) "the book's own back cover" else "generated back cover"}")
    }
}

// ---- textures ------------------------------------------------------------------------------------

/** The front cover's dominant colour (see [dev.thorreader.app.engine.CoverColors.dominantColor]). */
internal fun dominantColor(b: Bitmap): Int {
    val s = Bitmap.createScaledBitmap(b, 64, 64, true)
    val px = IntArray(64 * 64)
    s.getPixels(px, 0, 64, 0, 0, 64, 64)
    if (s != b) s.recycle()
    return dev.thorreader.app.engine.CoverColors.dominantColor(px)
}

internal fun shade(c: Int, k: Float) = android.graphics.Color.rgb(
    (android.graphics.Color.red(c) * k).toInt().coerceIn(0, 255),
    (android.graphics.Color.green(c) * k).toInt().coerceIn(0, 255),
    (android.graphics.Color.blue(c) * k).toInt().coerceIn(0, 255),
)

internal fun textOn(c: Int) = if (dev.thorreader.app.AccentMath.prefersDarkText(c)) android.graphics.Color.rgb(20, 20, 20) else android.graphics.Color.WHITE

private fun buildTextures(app: ThorApp, book: Book, front: Bitmap, model: Book3D): InspectTextures {
    // Spine and back in the front cover's dominant colour (only lightly shaded for depth).
    val base = dominantColor(front)
    val dark = shade(base, 0.8f)
    // Back cover: the user's picture (Edit info), else the book's own, else generated in the cover's colours.
    // The book's own back picture, else its series' (Edit info).
    val custom = dev.thorreader.app.io.CustomCovers.backFor(book)
        ?.let { runCatching { BitmapFactory.decodeFile(it.path) }.getOrNull() }
    val own = custom ?: BackCovers.find(app, book)?.let { bytes ->
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var sample = 1
        while (max(o.outWidth, o.outHeight) / (sample * 2) >= 1400) sample *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }
    val back = own ?: generatedBack(book, front.width, front.height, base, dark)
    val texH = 1200
    val spineW = (texH * model.d).toInt().coerceIn(24, 700)
    val spine = customSpine(book, spineW, texH) ?: generatedSpine(book, spineW, texH, base, dark, front)
    return InspectTextures(front, back, spine, pageEdges(spineW, texH, vertical = true, dark), pageEdges((texH * model.w).toInt().coerceAtLeast(64), spineW, vertical = false, dark), own != null)
}

private fun generatedBack(book: Book, w0: Int, h0: Int, base: Int, dark: Int): Bitmap {
    val w = 800
    val h = (800f * h0 / max(1, w0)).toInt().coerceIn(400, 1600)
    val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(b)
    c.drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 0f, h.toFloat(), base, shade(base, 0.88f), Shader.TileMode.CLAMP) })
    val ink = textOn(base)
    var y = 70f
    fun block(text: String, size: Float, bold: Boolean, alpha: Int, maxLines: Int): Float {
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink
            this.alpha = alpha
            textSize = size
            isFakeBoldText = bold
        }
        val l = StaticLayout.Builder.obtain(text, 0, text.length, tp, w - 120).setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setMaxLines(maxLines).setEllipsize(android.text.TextUtils.TruncateAt.END).setLineSpacing(0f, 1.15f).build()
        c.save(); c.translate(60f, y); l.draw(c); c.restore()
        return l.height.toFloat()
    }
    y += block(book.title, 46f, true, 255, 3) + 14f
    book.author?.let { y += block(it, 30f, false, 210, 2) + 34f }
    book.description?.let { y += block(it, 25f, false, 200, ((h - y - 120) / 30f).toInt().coerceAtLeast(1)) }
    // A small barcode-like block, for the look of a real back cover.
    val p = Paint().apply { color = ink; alpha = 150 }
    var x = w - 220f
    while (x < w - 70f) {
        c.drawRect(x, h - 130f, x + (if ((x / 7).toInt() % 3 == 0) 5f else 2.5f), h - 70f, p)
        x += 7f
    }
    return b
}

/**
 * The user's spine picture (Edit info), fitted to the spine: a picture wider than tall is a spine
 * photographed lying down, so it is stood up (reading top to bottom); then it is cropped from the
 * middle to the spine's shape.
 */
internal fun customSpine(book: Book, w: Int, h: Int): Bitmap? {
    val f = dev.thorreader.app.io.CustomCovers.file(book.id, dev.thorreader.app.io.CustomCovers.Part.SPINE) ?: return null
    val src = runCatching { BitmapFactory.decodeFile(f.path) }.getOrNull() ?: return null
    val upright = if (src.width > src.height) {
        Bitmap.createBitmap(src, 0, 0, src.width, src.height, Matrix().apply { postRotate(90f) }, true).also { src.recycle() }
    } else src
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(out)
    // Fill the spine, cropping the overflow evenly (like ContentScale.Crop).
    val k = max(w.toFloat() / upright.width, h.toFloat() / upright.height)
    val dw = upright.width * k
    val dh = upright.height * k
    c.drawBitmap(upright, null, android.graphics.RectF((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f), Paint(Paint.FILTER_BITMAP_FLAG))
    upright.recycle()
    return out
}

/**
 * A spine like a printed manga / comic one, on a solid colour taken from the cover:
 * the volume number in a box at the top, the series (or title) in a tall condensed type running
 * down the spine, the author under it, then the publisher and a small picture from the cover at
 * the bottom; fine rules near both ends and a rounded shading. Without a cover: its colour only.
 */
internal fun generatedSpine(book: Book, w: Int, h: Int, base: Int, dark: Int, front: Bitmap? = null): Bitmap {
    val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(b)
    // A deeper, richer version of the cover's colour reads better as a spine than the raw average.
    val hsv = FloatArray(3).also { android.graphics.Color.colorToHSV(base, it) }
    if (hsv[1] > 0.12f) hsv[1] = (hsv[1] * 1.25f).coerceAtMost(0.85f)
    hsv[2] = hsv[2].coerceIn(0.22f, 0.86f)
    val bg = android.graphics.Color.HSVToColor(hsv)
    c.drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 0f, h.toFloat(), shade(bg, 1.06f), shade(bg, 0.9f), Shader.TileMode.CLAMP) })
    if (w < 24) return roundSpine(c, w, h, b)
    val ink = textOn(bg)
    val inkA = { a: Int -> android.graphics.Color.argb(a, android.graphics.Color.red(ink), android.graphics.Color.green(ink), android.graphics.Color.blue(ink)) }
    val pad = w * 0.16f
    // Fine rules near both ends, as printed spines often have.
    val rule = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = inkA(120); strokeWidth = (w * 0.025f).coerceAtLeast(1f) }
    c.drawLine(pad * 0.6f, w * 0.18f, w - pad * 0.6f, w * 0.18f, rule)
    c.drawLine(pad * 0.6f, h - w * 0.18f, w - pad * 0.6f, h - w * 0.18f, rule)

    // Top: the volume number in a box.
    var top = w * 0.34f
    val number = book.seriesNumber?.let { n -> if (n % 1f == 0f) n.toInt().toString() else n.toString() }
    if (number != null && !book.series.isNullOrBlank()) {
        val box = android.graphics.RectF(pad, top, w - pad, top + (w - 2 * pad) * 1.05f)
        c.drawRoundRect(box, w * 0.06f, w * 0.06f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink })
        val np = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = bg
            typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            textSize = box.height() * 0.7f
            while (measureText(number) > box.width() * 0.86f && textSize > 6f) textSize *= 0.92f
        }
        c.drawText(number, box.centerX(), box.centerY() - (np.ascent() + np.descent()) / 2f, np)
        top = box.bottom + w * 0.32f
    }

    // Bottom: a small picture from the cover (its upper middle, where faces usually are), then the publisher.
    var bottom = h - w * 0.34f
    if (front != null && !front.isRecycled && front.width > 16 && h > w * 8) {
        val side = w - 2 * pad
        val pic = android.graphics.RectF(pad, bottom - side * 1.25f, w - pad, bottom)
        val sw = (front.width * 0.42f).toInt().coerceAtLeast(4)
        val sh = (sw * pic.height() / pic.width()).toInt().coerceAtMost(front.height)
        val sx = (front.width - sw) / 2
        val sy = (front.height * 0.18f).toInt().coerceAtMost(front.height - sh)
        c.save()
        c.clipRect(pic)
        c.drawBitmap(front, android.graphics.Rect(sx, sy, sx + sw, sy + sh), pic, Paint(Paint.FILTER_BITMAP_FLAG))
        c.restore()
        c.drawRect(pic, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = inkA(170); strokeWidth = (w * 0.03f).coerceAtLeast(1f) })
        bottom = pic.top - w * 0.3f
    }
    book.publisher?.takeIf { it.isNotBlank() && h > w * 10 }?.let { pub ->
        val pp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = inkA(200)
            typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.NORMAL)
            textSize = w * 0.34f
        }
        val text = android.text.TextUtils.ellipsize(pub.uppercase(), pp, h * 0.22f, android.text.TextUtils.TruncateAt.END).toString()
        val len = pp.measureText(text)
        c.save()
        c.translate(w / 2f + pp.textSize * 0.35f, bottom - len)
        c.rotate(90f)
        c.drawText(text, 0f, 0f, pp)
        c.restore()
        bottom -= len + w * 0.4f
    }

    // Middle: the series (or title) as large as the spine allows, then the author.
    val name = book.series?.takeIf { it.isNotBlank() } ?: book.title
    val room = (bottom - top).coerceAtLeast(w.toFloat())
    val author = book.author?.takeIf { it.isNotBlank() }?.substringBefore(',')?.trim()
    val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink
        typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD)
        textSize = (w - 2 * pad) * 0.92f
        letterSpacing = 0.02f
    }
    val ap = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = inkA(215)
        typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.NORMAL)
        textSize = (w - 2 * pad) * 0.48f
    }
    val gap = if (author != null) w * 0.5f else 0f
    val authorLen = author?.let { minOf(ap.measureText(it), room * 0.25f) } ?: 0f
    val fit = room - gap - authorLen
    val big = tp.textSize
    val least = (w - 2 * pad) * 0.42f
    // The whole name if it fits (shrinking down to a readable size), else without its subtitle
    // ("Hell's Paradise: Jigokuraku" -> "Hell's Paradise"), else cut with "…".
    val names = listOf(name, name.substringBefore(':').trim(), name.substringBefore(" - ").trim(), name.substringBefore(" – ").trim())
        .filter { it.isNotEmpty() }.distinct()
    var chosen: String? = null
    for (n in names) {
        tp.textSize = big
        while (tp.measureText(n) > fit && tp.textSize > least) tp.textSize *= 0.95f
        if (tp.measureText(n) <= fit) { chosen = n; break }
    }
    if (chosen == null) tp.textSize = least
    val title = chosen ?: android.text.TextUtils.ellipsize(names.last(), tp, fit, android.text.TextUtils.TruncateAt.END).toString()
    val titleLen = tp.measureText(title)
    val authorText = author?.let { android.text.TextUtils.ellipsize(it, ap, room - titleLen - gap, android.text.TextUtils.TruncateAt.END).toString() }
    val total = titleLen + (authorText?.let { gap + ap.measureText(it) } ?: 0f)
    var y = top + ((room - total) / 2f).coerceAtLeast(0f)
    // Reads top to bottom, as on most spines; the text's middle on the spine's middle.
    c.save()
    c.translate(w / 2f - (tp.ascent() + tp.descent()) / 2f, y)
    c.rotate(90f)
    c.drawText(title, 0f, 0f, tp)
    c.restore()
    y += titleLen + gap
    authorText?.let {
        c.save()
        c.translate(w / 2f - (ap.ascent() + ap.descent()) / 2f, y)
        c.rotate(90f)
        c.drawText(it, 0f, 0f, ap)
        c.restore()
    }
    return roundSpine(c, w, h, b)
}

/** The spine's rounded look: shading toward both long edges, a soft highlight off-centre. */
private fun roundSpine(c: android.graphics.Canvas, w: Int, h: Int, b: Bitmap): Bitmap {
    c.drawPaint(Paint().apply {
        shader = LinearGradient(
            0f, 0f, w.toFloat(), 0f,
            intArrayOf(
                android.graphics.Color.argb(130, 0, 0, 0), android.graphics.Color.argb(0, 0, 0, 0),
                android.graphics.Color.argb(28, 255, 255, 255), android.graphics.Color.argb(0, 0, 0, 0),
                android.graphics.Color.argb(150, 0, 0, 0),
            ),
            floatArrayOf(0f, 0.18f, 0.38f, 0.75f, 1f), Shader.TileMode.CLAMP,
        )
    })
    return b
}

/** Paper-tone page block with fine page lines; [dark] = the covers' colour at both ends. */
private fun pageEdges(w: Int, h: Int, vertical: Boolean, dark: Int): Bitmap {
    val b = Bitmap.createBitmap(w.coerceAtLeast(2), h.coerceAtLeast(2), Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(b)
    c.drawColor(android.graphics.Color.rgb(0xEC, 0xE4, 0xD2))
    val line = Paint().apply { strokeWidth = 1f }
    val across = if (vertical) w else h
    var i = 2
    while (i < across - 2) {
        line.color = android.graphics.Color.argb(if (i % 6 == 0) 46 else 22, 90, 70, 40)
        if (vertical) c.drawLine(i.toFloat(), 0f, i.toFloat(), h.toFloat(), line) else c.drawLine(0f, i.toFloat(), w.toFloat(), i.toFloat(), line)
        i += 3
    }
    // The cover boards at both ends.
    val board = Paint().apply { color = dark }
    val t = max(2f, across * 0.03f)
    if (vertical) {
        c.drawRect(0f, 0f, t, h.toFloat(), board); c.drawRect(w - t, 0f, w.toFloat(), h.toFloat(), board)
    } else {
        c.drawRect(0f, 0f, w.toFloat(), t, board); c.drawRect(0f, h - t, w.toFloat(), h.toFloat(), board)
    }
    return b
}

// ---- drawing -------------------------------------------------------------------------------------

private val faceMatrix = Matrix()
private val facePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
private val src = FloatArray(8)
private val dst = FloatArray(8)

/** Draws the book: each face the camera sees, its picture mapped onto its projected corners. */
private fun drawBook(c: android.graphics.Canvas, s: InspectState, t: InspectTextures, heightPx: Float, cx: Float, cy: Float) {
    val m = s.model
    val r = s.rot
    for (face in BookFace.entries) {
        if (!m.visible(face, r)) continue
        val bmp = when (face) {
            BookFace.FRONT -> t.front
            BookFace.BACK -> t.back
            BookFace.SPINE -> t.spine
            BookFace.FORE_EDGE -> t.edgeSide
            BookFace.TOP, BookFace.BOTTOM -> t.edgeTopBottom
        }
        if (bmp.isRecycled) continue
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        src[0] = 0f; src[1] = 0f; src[2] = bw; src[3] = 0f; src[4] = bw; src[5] = bh; src[6] = 0f; src[7] = bh
        m.corners(face).forEachIndexed { i, p ->
            val (x, y) = m.project(p, r, heightPx, cx, cy)
            dst[i * 2] = x
            dst[i * 2 + 1] = y
        }
        if (!faceMatrix.setPolyToPoly(src, 0, dst, 0, 4)) continue
        // Warm studio light: brightness by how the face turns to the key light.
        val k = m.brightness(face, r)
        val mul = android.graphics.Color.rgb((255 * min(1f, k)).toInt(), (255 * min(1f, k * 0.96f)).toInt(), (255 * min(1f, k * 0.88f)).toInt())
        val add = ((k - 1f).coerceAtLeast(0f) * 60).toInt()
        facePaint.colorFilter = LightingColorFilter(mul, android.graphics.Color.rgb(add, add, (add * 0.7f).toInt()))
        c.save()
        c.concat(faceMatrix)
        c.drawBitmap(bmp, 0f, 0f, facePaint)
        c.restore()
    }
}

/**
 * The Inspect screen on the top screen: the library hidden behind a warm studio backdrop, the 3D
 * book, and a round X where the gear is. One finger spins it (with inertia), two fingers zoom,
 * a quick tap on the book reads it. Idle spin after 3 s, at most 20 s.
 */
@Composable
fun InspectOverlay(
    s: InspectState,
    /** Where the book rises from (its library cover); null on the bottom screen (manga collection). */
    fromRect: RectF? = s.from,
) {
    val app = ThorApp.instance
    val night = app.settings.theme == PageTheme.NIGHT
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    LaunchedEffect(s) { s.load(app) }
    // Enter: lift out of the row into the middle (and the reverse when closing).
    LaunchedEffect(s, s.closing) {
        val from = s.enter
        val to = if (s.closing) 0f else 1f
        val startRot = s.rot
        val (axis, angle) = startRot.toAxisAngle()
        val ms = if (s.closing) 420f else 480f
        var start = -1L
        while (true) {
            val now = withFrameNanos { it }
            if (start < 0) start = now
            val x = ((now - start) / 1_000_000f / ms).coerceIn(0f, 1f)
            val e = dev.thorreader.app.engine.PageTurnMath.easeInOut(x)
            s.enter = from + (to - from) * e
            // Closing: turn back to the front while shrinking into the row.
            if (s.closing) {
                s.rot = Rot.axisAngle(axis, angle * (1f - min(1f, x * 1.6f)))
                s.zoom = s.zoom + (1f - s.zoom) * 0.2f
            }
            if (x >= 1f) break
        }
        if (s.closing) app.endInspect(s)
    }
    // Idle spin: starts 3 s after the last touch, stops on touch and after 20 s.
    LaunchedEffect(s, s.lastTouch, s.textures != null, s.closing) {
        if (s.textures == null || s.closing) return@LaunchedEffect
        delay(3000)
        var last = -1L
        val start = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            if (last >= 0) s.rot = s.rot.then(Rot.axisAngle(V3(0f, 1f, 0f), 0.45f * (now - last) / 1e9f)).cleaned()
            last = now
            if (now - start > 20_000_000_000L) break
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(s) {
                    // One finger: spin (trackball) with inertia; two fingers: zoom; a quick, still
                    // tap on the book: read it (straight away - there is no double-tap to wait for).
                    val pxPerRad = 260.dp.toPx()
                    val slop = viewConfiguration.touchSlop
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        s.touched()
                        val vt = VelocityTracker()
                        var multi = false
                        var moved = 0f
                        while (true) {
                            val ev = awaitPointerEvent()
                            val pressed = ev.changes.filter { it.pressed }
                            if (pressed.isEmpty()) break
                            if (pressed.size >= 2) {
                                multi = true
                                s.zoom = (s.zoom * ev.calculateZoom()).coerceIn(0.6f, 2.4f)
                            } else if (!multi) {
                                val ch = pressed[0]
                                val d = ch.positionChange()
                                vt.addPosition(ch.uptimeMillis, ch.position)
                                moved = max(moved, (ch.position - down.position).getDistance())
                                // Within the tap slop the book doesn't turn yet (a tap stays a tap).
                                if (moved > slop) Book3D.dragRotation(d.x, d.y, pxPerRad)?.let { s.rot = s.rot.then(it).cleaned() }
                            }
                            ev.changes.forEach { it.consume() }
                            s.touched()
                        }
                        if (multi) return@awaitEachGesture
                        val heldMs = (currentEvent.changes.firstOrNull()?.uptimeMillis ?: down.uptimeMillis) - down.uptimeMillis
                        if (InspectGestures.isTap(moved, heldMs, slop)) {
                            if (s.bookRect(w, h).contains(down.position.x, down.position.y)) app.readFromInspect()
                            return@awaitEachGesture
                        }
                        // Coast: keep turning and slow down (stops when touched again, or when closing:
                        // the close animation turns the book back to the front).
                        val v = vt.calculateVelocity()
                        val touchedAt = s.lastTouch
                        scope.launch {
                            var vx = v.x
                            var vy = v.y
                            var last = -1L
                            while (sqrt(vx * vx + vy * vy) > 30f && s.lastTouch == touchedAt && !s.closing) {
                                val now = withFrameNanos { it }
                                if (s.closing) break
                                if (last >= 0) {
                                    val dt = (now - last) / 1e9f
                                    Book3D.dragRotation(vx * dt, vy * dt, pxPerRad)?.let { s.rot = s.rot.then(it).cleaned() }
                                    vx *= 0.93f
                                    vy *= 0.93f
                                }
                                last = now
                            }
                        }
                    }
                },
        ) {
            val e = s.enter
            // Studio backdrop (the library behind fades away).
            drawIntoCanvas { cv ->
                val nc = cv.nativeCanvas
                val bgPaint = Paint().apply {
                    shader = RadialGradient(
                        w * 0.5f, h * 0.42f, max(w, h) * 0.75f,
                        if (night) android.graphics.Color.rgb(0x22, 0x1D, 0x18) else android.graphics.Color.rgb(0x4A, 0x3E, 0x32),
                        if (night) android.graphics.Color.rgb(0x05, 0x05, 0x05) else android.graphics.Color.rgb(0x14, 0x11, 0x0E),
                        Shader.TileMode.CLAMP,
                    )
                    alpha = (e * 255).toInt()
                }
                nc.drawRect(0f, 0f, w, h, bgPaint)
                val tex = s.textures ?: s.let { null }
                // Where the book is: from its row (e = 0) to the middle of the screen (e = 1).
                val target = h * 0.66f * s.zoom
                val rowH = fromRect?.height() ?: (h * 0.2f)
                val heightPx = rowH + (target - rowH) * e
                val fx = fromRect?.centerX() ?: (w / 2f)
                val fy = fromRect?.centerY() ?: (h / 2f)
                val cx = fx + (w / 2f - fx) * e
                val cy = fy + (h * 0.47f - fy) * e
                // Soft floor shadow under the book.
                val sw = heightPx * s.model.w * 0.75f
                val shadow = Paint().apply {
                    shader = RadialGradient(cx, cy + heightPx * 0.55f, max(1f, sw), android.graphics.Color.argb((120 * e).toInt(), 0, 0, 0), 0, Shader.TileMode.CLAMP)
                }
                nc.save()
                nc.scale(1f, 0.18f, cx, cy + heightPx * 0.55f)
                nc.drawCircle(cx, cy + heightPx * 0.55f, sw, shadow)
                nc.restore()
                if (tex != null) {
                    drawBook(nc, s, tex, heightPx, cx, cy)
                } else {
                    // Still loading: the flat cover from the row.
                    fromRect?.let { r ->
                        val p = Paint().apply { color = android.graphics.Color.rgb(0x2A, 0x2A, 0x2A) }
                        nc.drawRect(cx - r.width() / 2, cy - r.height() / 2, cx + r.width() / 2, cy + r.height() / 2, p)
                    }
                }
            }
        }
        // The only control: a round X where the gear normally is.
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .padding(top = 16.dp, end = 16.dp)
                .size(48.dp)
                .clip(CircleShape)
                .background(Color(0x99000000))
                .border(1.dp, HouseStyle.Hairline, CircleShape)
                .focusClick(CircleShape) { app.closeInspect("X") },
            contentAlignment = Alignment.Center,
        ) {
            ThorIcon(ThorIcons.Close, "Close", 22.dp)
        }
    }
}

/**
 * Where the front cover is on screen right now, as the book is turned (for "Read": the open
 * animation starts exactly there).
 */
fun InspectState.frontRect(w: Float, h: Float): RectF = projectedRect(w, h, listOf(BookFace.FRONT))

/**
 * The front cover as it's seen right now - centre, size and tilt (see
 * [dev.thorreader.app.engine.BookAnimMath.boxFromQuad]) - or null when it's turned away (then
 * the open animation starts from [frontRect], upright).
 */
fun InspectState.frontBox(w: Float, h: Float): dev.thorreader.app.engine.CoverBox? {
    if (!model.visible(BookFace.FRONT, rot)) return null
    val target = h * 0.66f * zoom
    val pts = model.corners(BookFace.FRONT).map { model.project(it, rot, target, w / 2f, h * 0.47f) }
    return dev.thorreader.app.engine.BookAnimMath.boxFromQuad(
        FloatArray(4) { pts[it].first }, FloatArray(4) { pts[it].second },
    )
}

/** The whole book on screen right now (a tap inside it = Read). */
fun InspectState.bookRect(w: Float, h: Float): RectF = projectedRect(w, h, BookFace.entries)

private fun InspectState.projectedRect(w: Float, h: Float, faces: List<BookFace>): RectF {
    val target = h * 0.66f * zoom
    val cx = w / 2f
    val cy = h * 0.47f
    val pts = faces.flatMap { model.corners(it) }.map { model.project(it, rot, target, cx, cy) }
    return RectF(pts.minOf { it.first }, pts.minOf { it.second }, pts.maxOf { it.first }, pts.maxOf { it.second })
}

/** Inspect's tap rule, kept apart so it can be tested. */
object InspectGestures {
    /** Longest press that still counts as a tap. */
    const val TAP_MS = 300L

    /** A tap = the finger moved less than [slop] px and lifted within [TAP_MS]; else a spin. */
    fun isTap(movedPx: Float, heldMs: Long, slop: Float): Boolean = movedPx < slop && heldMs <= TAP_MS
}

/**
 * The bottom screen while inspecting (taken over like the keyboard): the book's details, the
 * full description (scrolls) and a "Read" button.
 */
@Composable
fun InspectInfo(s: InspectState) {
    val app = ThorApp.instance
    val b = s.book
    androidx.compose.foundation.layout.Column(
        Modifier
            .fillMaxSize()
            .background(Ink.Base)
            .padding(20.dp),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
    ) {
        androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.Top) {
            androidx.compose.foundation.layout.Column(Modifier.weight(1f), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(4.dp)) {
                Text(b.title, color = Color.White, fontSize = 22.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                b.author?.let { Text(it, color = SubtleText, fontSize = 15.sp, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) }
                b.series?.let { sr ->
                    Text(sr + (b.seriesNumber?.let { " #" + dev.thorreader.app.importer.formatNumber(it) } ?: ""), color = Accent, fontSize = 14.sp)
                }
            }
            // Reset view: back to the front view (also the Y button).
            Box(
                Modifier
                    .padding(end = 12.dp)
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(Surface.Row)
                    .border(1.dp, HouseStyle.Hairline, CircleShape)
                    .focusClick(CircleShape) { app.resetInspectView("button") },
                contentAlignment = Alignment.Center,
            ) {
                ThorIcon(ThorIcons.Refresh, "Reset view", 22.dp)
            }
            // "Read": opens the book with the normal open animation, from the 3D book.
            Box(
                Modifier
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                    .accentFill()
                    .focusClick(androidx.compose.foundation.shape.RoundedCornerShape(12.dp), AccentRing) { app.readFromInspect() }
                    .padding(horizontal = 28.dp, vertical = 14.dp),
            ) {
                Text("Read", color = OnAccent, fontSize = 18.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            }
        }
        val facts = listOfNotNull(
            LibraryLogic.typeOf(b),
            b.year?.let { "Published $it" },
            if (b.pageCount > 0) (if (s.pagesEstimated) "≈ ${s.printedPages} printed pages" else "${s.printedPages} pages") else null,
            when {
                b.completed -> "Finished"
                b.lastOpenedAt == 0L -> "Not started"
                else -> "${(b.progress * 100).toInt()} % read" + (if (b.lastPage > 0 && b.layoutPages > 0) " (page ${b.lastPage} of ${b.layoutPages})" else "")
            },
        )
        Text(facts.joinToString("  ·  "), color = Color.White, fontSize = 14.sp)
        dev.thorreader.app.metadata.Genres.split(b.genres).takeIf { it.isNotEmpty() }?.let {
            Text(it.joinToString(" · "), color = SubtleText, fontSize = 13.sp)
        }
        Box(Modifier.weight(1f).fillMaxSize().verticalScroll(rememberScrollState())) {
            Text(b.description ?: "No description.", color = Ink.Secondary, fontSize = 15.sp, lineHeight = 22.sp)
        }
        Text(INSPECT_HINT, color = Ink.Tertiary, fontSize = 12.sp)
    }
}

/** The help line under Inspect's details (bottom screen). */
const val INSPECT_HINT = "Tap the book to read · Drag to spin · Pinch to zoom · Y resets the view · B closes"

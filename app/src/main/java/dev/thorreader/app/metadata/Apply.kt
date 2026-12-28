package dev.thorreader.app.metadata

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dev.thorreader.app.data.Book
import dev.thorreader.app.importer.BookFormat
import dev.thorreader.app.importer.FilenameParser
import dev.thorreader.app.importer.formatNumber
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Putting an online match into a book's fields. Pure (unit-tested). */
object MetaApply {

    /** What we know about [b], for searching. */
    fun queryFor(b: Book): Query {
        val format = runCatching { BookFormat.valueOf(b.format) }.getOrNull()
        val parsed = FilenameParser.parse(if (format == BookFormat.IMAGES) "${b.fileName}.dir" else b.fileName, format?.comic == true)
        // Manga named "Series 03" / "Series 1.5" (no "Vol."): a volume, not issue #3.
        val mangaVolume = if (parsed.volume == null && (b.isManga || b.rtl || b.typeOverride == "Manga")) {
            dev.thorreader.app.engine.MangaUnits.fromFileName(b.fileName)
                ?.takeIf { it.kind == dev.thorreader.app.engine.MangaUnits.Kind.VOLUME }?.volume
        } else {
            null
        }
        val volume = parsed.volume ?: mangaVolume
        return Query(
            title = b.title, series = b.series ?: parsed.series, volume = volume,
            issue = if (mangaVolume != null) null else parsed.issue ?: if (parsed.volume == null) b.seriesNumber else null,
            year = b.year ?: parsed.year, author = b.author, publisher = b.publisher, isbn = b.isbn,
        )
    }

    /** Was [b]'s title just made up from its file name (so a real title may replace it)? */
    fun titleFromFileName(b: Book): Boolean {
        val format = runCatching { BookFormat.valueOf(b.format) }.getOrNull()
        val parsed = FilenameParser.parse(if (format == BookFormat.IMAGES) "${b.fileName}.dir" else b.fileName, format?.comic == true)
        return b.title == parsed.title || b.title == b.fileName
    }

    /**
     * [b] with [c] applied. Fields edited by hand, or said by the book's server, never change. Comics/manga take the online
     * series, people and a "Series Vol. 1" style title (when the title was only the file
     * name); books keep what their file says and only fill gaps.
     */
    fun apply(b: Book, c: Candidate): Book {
        val format = runCatching { BookFormat.valueOf(b.format) }.getOrNull()
        val comic = format?.comic == true
        val fromName = titleFromFileName(b)
        val q = queryFor(b)
        fun can(field: String) = !b.held(field)

        val series = if (can("series") && c.series != null && (comic || b.series == null)) c.series else b.series
        // A manga chapter file ("Series v05 c047" is chapter 47 of volume 5): never made a volume.
        // (Western comics' "#12" issues keep their "Series #12" titles as before.)
        val chapterFile = (b.isManga || c.isManga == true || b.rtl || b.typeOverride == "Manga") && dev.thorreader.app.engine.MangaUnits.fromFileName(
            if (format == BookFormat.IMAGES) "${b.fileName}.dir" else b.fileName,
        )?.kind == dev.thorreader.app.engine.MangaUnits.Kind.CHAPTER
        val volumeNumber = c.volumeNumber.takeUnless { chapterFile }
        val number = when {
            !can("number") -> b.seriesNumber
            b.seriesNumber == null -> volumeNumber ?: c.number
            // A number from an older import that the file name itself now reads otherwise
            // ("Tome 1.5" once read as 5): the file name's volume. Never just the online one.
            volumeNumber != null && volumeNumber == q.volume -> volumeNumber
            else -> b.seriesNumber
        }
        val title = when {
            !can("title") -> b.title
            // A chapter file keeps its own title.
            chapterFile -> b.title
            comic && fromName && series != null -> series + when {
                volumeNumber != null && volumeNumber == number -> ", Vol. ${formatNumber(volumeNumber)}" + (c.volumeTitle?.let { ": $it" } ?: "")
                q.volume != null && q.issue != null -> " v${formatNumber(q.volume)} #${formatNumber(q.issue)}"
                q.volume != null -> ", Vol. ${formatNumber(q.volume)}"
                number != null -> " #${formatNumber(number)}"
                else -> ""
            }
            !comic && fromName -> c.title
            else -> b.title
        }
        val authors = if (can("authors") && c.authors.isNotEmpty() && (comic || b.author == null)) c.authors.joinToString(", ") else b.author
        val genres = if (can("genres")) Genres.join(Genres.split(b.genres) + c.genres) else b.genres
        // Only fills a gap: the file's own description (ComicInfo / EPUB) is never replaced by an
        // online one; for an empty one, this volume's own story before the series'.
        val description = when {
            !can("description") -> b.description
            !b.description.isNullOrBlank() -> b.description
            else -> c.volumeDescription.takeUnless { chapterFile } ?: c.description
        }
        val manga = b.isManga || c.isManga == true
        return b.copy(
            title = title, series = series, seriesNumber = number, author = authors, genres = genres,
            description = description, isManga = manga,
            // Japanese manga reads right-to-left. Only the automatic flag: a direction set by
            // hand (rtlOverride) always wins over it.
            mangaRtl = b.mangaRtl || (manga && c.country == "JP"),
            country = c.country ?: b.country, publisher = b.publisher ?: c.publisher,
            // First published / release year: the online one is the original, the file often has
            // an edition date. A year typed in Edit info, or from the server, stays.
            year = if (can("year") && c.year != null) c.year else b.year,
            storyArc = c.storyArc ?: b.storyArc,
            isbn = b.isbn ?: c.isbn,
        )
    }
}

/**
 * The ComicVine key, encrypted with an AES key that lives in the Android Keystore (it never
 * leaves the device's secure hardware). Only the encrypted text is stored in preferences.
 */
class SecretStore(context: Context) {
    private val prefs = context.getSharedPreferences("thor_reader_secrets", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return gen.generateKey()
    }

    var comicVineKey: String?
        get() = read("cv")
        set(value) = write("cv", value?.trim())

    /** Metron API token (metron.cloud account). */
    var metronToken: String?
        get() = read("metron")
        set(value) = write("metron", value?.trim())

    /** A secret stored under [name] (decrypted), or null. Also used for the sync sign-in key. */
    fun read(name: String): String? = runCatching {
        val stored = prefs.getString(name, null) ?: return null
        val (iv, data) = stored.split(':').map { Base64.decode(it, Base64.NO_WRAP) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        String(c.doFinal(data), Charsets.UTF_8)
    }.getOrNull()

    /** Store [value] encrypted under [name] (null / empty removes it). */
    fun write(name: String, value: String?) {
        if (value.isNullOrEmpty()) {
            prefs.edit().remove(name).apply()
            return
        }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val out = Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(c.doFinal(value.toByteArray()), Base64.NO_WRAP)
        prefs.edit().putString(name, out).apply()
    }

    private companion object {
        const val ALIAS = "thor_reader_comicvine"
    }
}

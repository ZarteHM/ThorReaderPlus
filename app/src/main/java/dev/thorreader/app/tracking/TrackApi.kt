package dev.thorreader.app.tracking

import dev.thorreader.app.R
import dev.thorreader.app.SaidException
import dev.thorreader.app.UiText
import dev.thorreader.app.io.Limits
import dev.thorreader.app.metadata.Http
import dev.thorreader.app.plain
import dev.thorreader.app.said
import dev.thorreader.app.ui
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import org.json.JSONObject

/** The site no longer accepts the sign-in (expired or revoked): connect again. */
class SignedOutException(why: UiText) : SaidException(why)

/**
 * The three sites' web APIs. Plain blocking calls (run them on Dispatchers.IO). Only HTTPS;
 * tokens go in the Authorization header and are never logged.
 */
object TrackApi {
    const val REDIRECT = "thorreaderplus://auth"

    // ---- one request -----------------------------------------------------------------------------

    /** (status, body). [form] = x-www-form-urlencoded body; [json] = JSON body. */
    fun call(
        method: String,
        url: String,
        token: String? = null,
        json: String? = null,
        form: Map<String, String>? = null,
    ): Pair<Int, String> {
        val conn = try {
            (URL(Http.requireHttps(url)).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 10_000
                readTimeout = 20_000
                setRequestProperty("User-Agent", Http.USER_AGENT)
                setRequestProperty("Accept", "application/json")
                if (token != null) setRequestProperty("Authorization", "Bearer $token")
                val body = when {
                    json != null -> { setRequestProperty("Content-Type", "application/json"); json }
                    form != null -> {
                        setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                        form.entries.joinToString("&") { (k, v) -> enc(k) + "=" + enc(v) }
                    }
                    else -> null
                }
                if (body != null) {
                    doOutput = true
                    outputStream.use { it.write(body.toByteArray()) }
                }
            }
        } catch (e: UnknownHostException) {
            throw said(R.string.why_no_network)
        } catch (e: SocketTimeoutException) {
            throw said(R.string.why_timed_out)
        }
        try {
            val code = try {
                conn.responseCode
            } catch (e: UnknownHostException) {
                throw said(R.string.why_no_network)
            } catch (e: SocketTimeoutException) {
                throw said(R.string.why_timed_out)
            }
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val text = stream?.use { String(Limits.readCapped(it, Http.MAX_JSON, "a list answer"), Charsets.UTF_8) } ?: ""
            if (code == 401) throw SignedOutException(ui(R.string.why_signed_out))
            if (code == 429) throw said(R.string.why_wait)
            return code to text
        } finally {
            conn.disconnect()
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun ok(r: Pair<Int, String>, what: String): String {
        if (r.first !in 200..299) throw IOException("$what: HTTP ${r.first}")
        return r.second
    }

    /** GraphQL: the "data" part, or an IOException with the first error message. */
    private fun graphql(url: String, token: String?, query: String, vars: JSONObject = JSONObject()): JSONObject {
        val text = ok(call("POST", url, token, json = JSONObject().put("query", query).put("variables", vars).toString()), "query")
        val j = JSONObject(text)
        j.optJSONArray("errors")?.optJSONObject(0)?.optString("message")?.let { msg ->
            if (msg.contains("invalid", true) && msg.contains("token", true)) throw SignedOutException(plain(msg.take(120)))
            throw IOException(msg.take(120))
        }
        return j.optJSONObject("data") ?: throw said(R.string.why_unexpected)
    }

    // ---- AniList ---------------------------------------------------------------------------------

    object AniList {
        private const val URL = "https://graphql.anilist.co"
        private const val FIELDS = "id idMal title { romaji english native } synonyms chapters volumes startDate { year }"

        /** Implicit grant; [state] comes back in the #fragment next to the token and is checked. */
        fun authorizeUrl(clientId: String, state: String) =
            "https://anilist.co/api/v2/oauth/authorize?client_id=${enc(clientId)}&response_type=token&state=${enc(state)}"

        fun viewer(token: String): String =
            graphql(URL, token, "{ Viewer { id name } }").optJSONObject("Viewer")?.optString("name") ?: throw IOException("no account")

        fun search(term: String, token: String?): List<Work> {
            val q = "query (\$s: String) { Page(perPage: 8) { media(search: \$s, type: MANGA) { $FIELDS } } }"
            val data = graphql(URL, token, q, JSONObject().put("s", term))
            return TrackLogic.parseAniSearch(JSONObject().put("data", data).toString())
        }

        fun entry(id: Long, token: String): Pair<Work, Entry?> {
            val q = "query (\$id: Int) { Media(id: \$id, type: MANGA) { $FIELDS mediaListEntry { status progress progressVolumes } } }"
            val data = graphql(URL, token, q, JSONObject().put("id", id))
            return TrackLogic.parseAniEntry(JSONObject().put("data", data).toString()) ?: throw said(R.string.why_not_found)
        }

        fun save(id: Long, e: Entry, token: String) {
            val q = "mutation (\$id: Int, \$s: MediaListStatus, \$p: Int, \$v: Int) { " +
                "SaveMediaListEntry(mediaId: \$id, status: \$s, progress: \$p, progressVolumes: \$v) { id } }"
            graphql(
                URL, token, q,
                JSONObject().put("id", id).put("s", TrackLogic.aniStatusName(e.status ?: ListStatus.READING))
                    .put("p", e.chapters).put("v", e.volumes),
            )
        }
    }

    // ---- MyAnimeList -----------------------------------------------------------------------------

    object Mal {
        private const val API = "https://api.myanimelist.net/v2"
        private const val TOKEN = "https://myanimelist.net/v1/oauth2/token"
        private const val FIELDS = "title,alternative_titles,num_volumes,num_chapters"

        /** MyAnimeList only takes the "plain" PKCE method: the challenge is the verifier itself. */
        fun authorizeUrl(clientId: String, verifier: String, state: String) =
            "https://myanimelist.net/v1/oauth2/authorize?response_type=code&client_id=${enc(clientId)}" +
                "&code_challenge=${enc(verifier)}&code_challenge_method=plain&state=${enc(state)}&redirect_uri=${enc(REDIRECT)}"

        data class Tokens(val access: String, val refresh: String?, val expiresAt: Long)

        private fun tokens(text: String): Tokens {
            val j = JSONObject(text)
            val access = j.optString("access_token").takeIf { it.isNotEmpty() } ?: throw said(R.string.why_unexpected)
            return Tokens(access, j.optString("refresh_token").takeIf { it.isNotEmpty() }, System.currentTimeMillis() + j.optLong("expires_in", 2_000_000L) * 1000)
        }

        fun exchange(clientId: String, code: String, verifier: String): Tokens = tokens(
            ok(
                call(
                    "POST", TOKEN,
                    form = mapOf(
                        "client_id" to clientId, "grant_type" to "authorization_code", "code" to code,
                        "code_verifier" to verifier, "redirect_uri" to REDIRECT,
                    ),
                ),
                "sign-in",
            ),
        )

        fun refresh(clientId: String, refresh: String): Tokens {
            val r = try {
                call("POST", TOKEN, form = mapOf("client_id" to clientId, "grant_type" to "refresh_token", "refresh_token" to refresh))
            } catch (e: SignedOutException) {
                throw e
            }
            if (r.first in 400..499) throw SignedOutException(ui(R.string.why_expired))
            return tokens(ok(r, "refresh"))
        }

        fun me(token: String): String = JSONObject(ok(call("GET", "$API/users/@me", token), "account")).optString("name")

        fun search(term: String, token: String): List<Work> {
            val q = term.take(64).let { if (it.length < 3) "$it   ".take(3) else it }
            val text = ok(call("GET", "$API/manga?q=${enc(q)}&limit=8&fields=$FIELDS", token), "search")
            val data = JSONObject(text).optJSONArray("data") ?: return emptyList()
            return (0 until data.length()).mapNotNull { data.optJSONObject(it)?.optJSONObject("node") }
                .map { TrackLogic.parseMalManga(it.toString()).first }
        }

        fun entry(id: Long, token: String): Pair<Work, Entry?> =
            TrackLogic.parseMalManga(ok(call("GET", "$API/manga/$id?fields=$FIELDS,my_list_status", token), "manga $id"))

        /** MyAnimeList documents PATCH; it takes PUT too (HttpURLConnection has no PATCH). */
        fun save(id: Long, e: Entry, token: String) {
            val form = mapOf(
                "status" to TrackLogic.malStatusName(e.status ?: ListStatus.READING),
                "num_chapters_read" to e.chapters.toString(),
                "num_volumes_read" to e.volumes.toString(),
            ) + (if (e.status == ListStatus.REREADING) mapOf("is_rereading" to "true") else emptyMap())
            ok(call("PUT", "$API/manga/$id/my_list_status", token, form = form), "update")
        }
    }

    // ---- Hardcover -------------------------------------------------------------------------------

    object Hardcover {
        private const val URL = "https://api.hardcover.app/v1/graphql"
        const val TOKEN_PAGE = "https://hardcover.app/account/api"

        /** Status ids on Hardcover. */
        const val WANT = 1
        const val READING = 2
        const val READ = 3

        /** The token as pasted ("Bearer eyJ…" or just "eyJ…"). */
        fun clean(token: String) = token.trim().removePrefix("Bearer ").removePrefix("bearer ").trim()

        /** (user id, username). */
        fun me(token: String): Pair<Long, String> {
            val me = graphql(URL, token, "{ me { id username } }").opt("me")
            val o = when (me) {
                is org.json.JSONArray -> me.optJSONObject(0)
                is JSONObject -> me
                else -> null
            } ?: throw SignedOutException(ui(R.string.why_token))
            return o.optLong("id") to o.optString("username")
        }

        fun search(term: String, token: String): List<Work> {
            val q = "query (\$q: String!) { search(query: \$q, query_type: \"Book\", per_page: 8, page: 1) { results } }"
            val data = graphql(URL, token, q, JSONObject().put("q", term))
            return TrackLogic.parseHardcoverSearch(JSONObject().put("data", data).toString())
        }

        data class UserBook(val id: Long, val status: Int, val readId: Long?, val pages: Int?, val startedAt: String?, val finishedAt: String?, val editionId: Long?)

        fun userBook(bookId: Long, userId: Long, token: String): UserBook? {
            val q = "{ user_books(where: {book_id: {_eq: $bookId}, user_id: {_eq: $userId}}) { id status_id " +
                "user_book_reads(order_by: {id: desc}, limit: 1) { id progress_pages started_at finished_at edition_id } } }"
            val list = graphql(URL, token, q).optJSONArray("user_books") ?: return null
            val ub = list.optJSONObject(0) ?: return null
            val read = ub.optJSONArray("user_book_reads")?.optJSONObject(0)
            fun JSONObject.s(k: String) = if (isNull(k)) null else optString(k).takeIf { it.isNotEmpty() }
            return UserBook(
                ub.optLong("id"), ub.optInt("status_id"), read?.optLong("id"),
                read?.takeIf { !it.isNull("progress_pages") }?.optInt("progress_pages"),
                read?.s("started_at"), read?.s("finished_at"), read?.takeIf { !it.isNull("edition_id") }?.optLong("edition_id"),
            )
        }

        private fun lit(s: String?) = if (s == null) "null" else JSONObject.quote(s)

        private fun check(data: JSONObject, field: String): JSONObject {
            val r = data.optJSONObject(field) ?: throw IOException("no answer to $field")
            r.optString("error").takeIf { it.isNotEmpty() && it != "null" }?.let { throw IOException(it.take(120)) }
            return r
        }

        fun addBook(bookId: Long, status: Int, token: String): Long =
            check(graphql(URL, token, "mutation { insert_user_book(object: {book_id: $bookId, status_id: $status}) { id error } }"), "insert_user_book")
                .optLong("id").takeIf { it > 0 } ?: throw said(R.string.why_not_added)

        fun setStatus(userBookId: Long, status: Int, token: String) {
            check(graphql(URL, token, "mutation { update_user_book(id: $userBookId, object: {status_id: $status}) { id error } }"), "update_user_book")
        }

        /** Every field is sent: Hardcover clears the ones left out of an update. */
        fun saveRead(userBookId: Long, readId: Long?, pages: Int, startedAt: String?, finishedAt: String?, editionId: Long?, token: String) {
            val fields = "progress_pages: $pages, started_at: ${lit(startedAt)}, finished_at: ${lit(finishedAt)}" +
                (editionId?.let { ", edition_id: $it" } ?: "")
            if (readId == null) {
                check(graphql(URL, token, "mutation { insert_user_book_read(user_book_id: $userBookId, user_book_read: {$fields}) { id error } }"), "insert_user_book_read")
            } else {
                check(graphql(URL, token, "mutation { update_user_book_read(id: $readId, object: {$fields}) { id error } }"), "update_user_book_read")
            }
        }
    }
}

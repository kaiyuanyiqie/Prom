package org.freeway.share.core

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** Announcement section of the remote configuration. */
data class Notice(
    val title: String,
    val body: String,
    val buttonText: String = "",
    val buttonUrl: String = ""
)

/** One link row in the About page's remote area. */
data class RemoteLink(val text: String, val url: String)

/** Extra About-page content delivered remotely (paragraphs + link rows). */
data class AboutExtra(
    val paragraphs: List<String> = emptyList(),
    val links: List<RemoteLink> = emptyList()
) {
    fun isEmpty(): Boolean = paragraphs.isEmpty() && links.isEmpty()
}

/** One sponsor entry. */
data class Sponsor(
    val name: String,
    val note: String = "",
    val url: String = ""
)

/**
 * Remote configuration: announcement + About-page extras + sponsor list.
 *
 * Hosted on an independent host (GitHub), never on our own servers. Every
 * section has its own switch and is OFF by default; any fetch/parse failure
 * is treated as "everything off" and the UI shows no trace of the sections.
 *
 * Expected JSON schema:
 * {
 *   "announcement": {"enabled": false, "title": "", "body": "",
 *                    "button_text": "", "button_url": ""},
 *   "about_extra":  {"enabled": false, "paragraphs": ["..."],
 *                    "links": [{"text": "...", "url": "https://..."}]},
 *   "sponsors":     {"enabled": false,
 *                    "items": [{"name": "...", "note": "", "url": ""}]}
 * }
 */
object RemoteConfig {

    /**
     * TODO(user): replace with the final repository address once specified.
     */
    const val CONFIG_URL =
        "https://raw.githubusercontent.com/freeway-client/hotshare-config/main/config.json"

    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    @Volatile
    var notice: Notice? = null
        private set

    @Volatile
    var aboutExtra: AboutExtra? = null
        private set

    @Volatile
    var sponsors: List<Sponsor> = emptyList()
        private set

    /** Fetch in the background; silently keeps the previous state on any error. */
    suspend fun refresh() {
        fetch()?.let { parsed ->
            notice = parsed.first
            aboutExtra = parsed.second
            sponsors = parsed.third
        }
    }

    private suspend fun fetch(): Triple<Notice?, AboutExtra?, List<Sponsor>>? =
        withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder().url(CONFIG_URL).build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@withContext null
                    val text = response.body?.string() ?: return@withContext null
                    parse(text)
                }
            } catch (e: Exception) {
                null
            }
        }

    private fun parse(text: String): Triple<Notice?, AboutExtra?, List<Sponsor>>? = try {
        val root = JsonParser.parseString(text).asJsonObject
        Triple(parseNotice(root), parseAboutExtra(root), parseSponsors(root))
    } catch (e: Exception) {
        null
    }

    private fun JsonObject.section(name: String): JsonObject? =
        get(name)?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.str(name: String): String =
        get(name)?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()

    private fun JsonObject.on(name: String): Boolean =
        section(name)?.get("enabled")?.takeIf { it.isJsonPrimitive }?.asBoolean == true

    private fun parseNotice(root: JsonObject): Notice? {
        if (!root.on("announcement")) return null
        val section = root.section("announcement") ?: return null
        val title = section.str("title")
        val body = section.str("body")
        if (title.isEmpty() && body.isEmpty()) return null
        return Notice(
            title = title,
            body = body,
            buttonText = section.str("button_text"),
            buttonUrl = section.str("button_url")
        )
    }

    private fun parseAboutExtra(root: JsonObject): AboutExtra? {
        if (!root.on("about_extra")) return null
        val section = root.section("about_extra") ?: return null
        val paragraphs = mutableListOf<String>()
        section.get("paragraphs")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { el ->
            if (el.isJsonPrimitive) el.asString.trim().takeIf { it.isNotEmpty() }?.let(paragraphs::add)
        }
        val links = mutableListOf<RemoteLink>()
        section.get("links")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { el ->
            if (el.isJsonObject) {
                val obj = el.asJsonObject
                val text = obj.str("text")
                val url = obj.str("url")
                if (text.isNotEmpty() && url.isNotEmpty()) links += RemoteLink(text, url)
            }
        }
        return AboutExtra(paragraphs, links).takeUnless { it.isEmpty() }
    }

    private fun parseSponsors(root: JsonObject): List<Sponsor> {
        if (!root.on("sponsors")) return emptyList()
        val section = root.section("sponsors") ?: return emptyList()
        val items = mutableListOf<Sponsor>()
        section.get("items")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { el ->
            if (el.isJsonObject) {
                val obj = el.asJsonObject
                val name = obj.str("name")
                if (name.isNotEmpty()) {
                    items += Sponsor(name = name, note = obj.str("note"), url = obj.str("url"))
                }
            }
        }
        return items
    }
}

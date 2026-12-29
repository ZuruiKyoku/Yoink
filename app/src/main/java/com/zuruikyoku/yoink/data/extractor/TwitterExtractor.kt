package com.zuruikyoku.yoink.data.extractor

import com.zuruikyoku.yoink.data.platform.Platform
import com.zuruikyoku.yoink.util.NetworkClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Resolve public X attachments before queuing any gallery writes. */
class TwitterExtractor(client: OkHttpClient = NetworkClient.client) : MediaExtractor {
    override val platform = Platform.TWITTER

    private val statusIdRegex = Regex("""/status(?:es)?/([0-9]{2,20})(?:/|$)""", RegexOption.IGNORE_CASE)
    private val lookupClient = client.newBuilder().followRedirects(false).build()

    override suspend fun extract(url: String): ExtractionResult = withContext(Dispatchers.IO) {
        val post = url.toHttpUrlOrNull()
        val id = post?.takeIf {
            it.host == "x.com" || it.host.endsWith(".x.com") ||
                it.host == "twitter.com" || it.host.endsWith(".twitter.com")
        }?.let { statusIdRegex.find(it.encodedPath)?.groupValues?.get(1) }
            ?: return@withContext ExtractionResult.Error(ExtractionError.INVALID_URL)

        val embed = Request.Builder()
            .url("https://cdn.syndication.twimg.com/tweet-result?id=$id&token=${syndicationToken(id)}&lang=en")
            .build()
        val primary = lookup(embed, timeoutSeconds = 6) { parseEmbed(it, id, url) }
        // The embed service can reject a client (403) even when the post is public.
        // Respect explicit removals, private posts, rate limits and genuine text-only posts.
        when ((primary as? ExtractionResult.Error)?.reason) {
            ExtractionError.X_LOOKUP_FAILED, ExtractionError.NETWORK_ERROR -> Unit
            else -> return@withContext primary
        }

        ensureActive()
        // FxTwitter v2 takes an ID. Never forward the shared URL, its parameters or account data.
        val fallback = Request.Builder()
            .url("https://api.fxtwitter.com/2/status/$id")
            .header("Accept", "application/json")
            .header("User-Agent", "Yoink/1.0 (Android)")
            .build()
        lookup(fallback, timeoutSeconds = 15) { parseFxTwitter(it, id, url) }
    }

    private fun lookup(
        request: Request,
        timeoutSeconds: Long,
        parse: (JSONObject) -> ExtractionResult
    ): ExtractionResult {
        val call = lookupClient.newCall(request)
        call.timeout().timeout(timeoutSeconds, TimeUnit.SECONDS)
        return try {
            call.execute().use { response ->
                if (!response.isSuccessful) return lookupError(response.code)
                val body = response.body?.string()
                if (body.isNullOrBlank()) return ExtractionResult.Error(ExtractionError.X_LOOKUP_FAILED)
                parse(JSONObject(body))
            }
        } catch (e: IOException) {
            ExtractionResult.Error(ExtractionError.NETWORK_ERROR, e)
        } catch (e: JSONException) {
            ExtractionResult.Error(ExtractionError.X_LOOKUP_FAILED, e)
        }
    }

    private fun lookupError(code: Int) = ExtractionResult.Error(
        when (code) {
            401 -> ExtractionError.X_SIGN_IN_REQUIRED
            404, 410 -> ExtractionError.NOT_FOUND_OR_PRIVATE
            429 -> ExtractionError.RATE_LIMITED
            else -> ExtractionError.X_LOOKUP_FAILED
        }
    )

    private fun parseEmbed(json: JSONObject, id: String, source: String): ExtractionResult {
        val type = json.optString("__typename")
        if (type == "TweetTombstone" || type == "TweetUnavailable") {
            return ExtractionResult.Error(ExtractionError.NOT_FOUND_OR_PRIVATE)
        }
        if (json.has("id_str") && json.optString("id_str") != id) {
            return ExtractionResult.Error(ExtractionError.X_LOOKUP_FAILED)
        }
        val details = json.optJSONArray("mediaDetails")
        if (details == null && type != "Tweet" && !json.has("id_str")) {
            return ExtractionResult.Error(ExtractionError.X_LOOKUP_FAILED)
        }
        // An attachment with no playable variant is different from a text-only post.
        if (details == null || details.length() == 0) return ExtractionResult.Error(ExtractionError.NO_MEDIA_FOUND)
        return attachments(details.objects(), source, ExtractionError.X_LOOKUP_FAILED)
    }

    private fun parseFxTwitter(json: JSONObject, id: String, source: String): ExtractionResult {
        // FxTwitter may also report an upstream error inside an HTTP 200 response.
        val code = json.optInt("code", -1)
        if (code != 200) return lookupError(code)
        val status = json.optJSONObject("status")
            ?: return ExtractionResult.Error(ExtractionError.X_LOOKUP_FAILED)
        if (status.optString("type") == "tombstone") {
            return ExtractionResult.Error(ExtractionError.NOT_FOUND_OR_PRIVATE)
        }
        if (status.optString("id") != id || status.optString("provider", "twitter") != "twitter") {
            return ExtractionResult.Error(ExtractionError.X_LOOKUP_FAILED)
        }
        val media = status.optJSONObject("media")
        val items = media?.optJSONArray("all").objects().ifEmpty {
            media?.optJSONArray("photos").objects() + media?.optJSONArray("videos").objects()
        }
        return attachments(items, source, ExtractionError.NO_MEDIA_FOUND)
    }

    private fun attachments(
        items: List<JSONObject>,
        source: String,
        emptyReason: ExtractionError
    ): ExtractionResult {
        val result = items.mapNotNull { item ->
            val type = item.optString("type")
            when (type) {
                "photo" -> {
                    val photo = imageUrl(item.optString("media_url_https")) ?: imageUrl(item.optString("url"))
                        ?: return@mapNotNull null
                    val original = photo.newBuilder().setQueryParameter("name", "orig").build()
                    ExtractedMedia(original.toString(), MediaType.IMAGE, platform, source)
                }
                "video", "animated_gif", "gif" -> {
                    val variants = item.optJSONObject("video_info")?.optJSONArray("variants")
                        ?: item.optJSONArray("formats")
                    val mp4 = bestMp4Variant(variants) ?: mp4Url(item.optString("url"))
                        ?: return@mapNotNull null
                    val thumbnail = imageUrl(item.optString("media_url_https")) ?: imageUrl(item.optString("thumbnail_url"))
                    ExtractedMedia(
                        mediaUrl = mp4,
                        mediaType = if (type == "video") MediaType.VIDEO else MediaType.GIF,
                        platform = platform,
                        sourceUrl = source,
                        thumbnailUrl = thumbnail?.toString()
                    )
                }
                else -> null
            }
        }
        return if (result.isEmpty()) ExtractionResult.Error(emptyReason)
        else ExtractionResult.Success(result)
    }

    private fun JSONArray?.objects(): List<JSONObject> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { optJSONObject(it) }
    }

    private fun bestMp4Variant(variants: JSONArray?): String? {
        var best: String? = null
        var bestBitrate = -1L
        for (variant in variants.objects()) {
            if (variant.has("content_type") && variant.optString("content_type") != "video/mp4") continue
            if (variant.has("container") && variant.optString("container") != "mp4") continue
            val url = mp4Url(variant.optString("url")) ?: continue
            // A looping GIF can have just one MP4 and no bitrate at all.
            val bitrate = variant.optLong("bitrate", 0)
            if (best == null || bitrate > bestBitrate) {
                bestBitrate = bitrate
                best = url
            }
        }
        return best
    }

    // Provider responses are untrusted. Only enqueue X's HTTPS media hosts, including for previews.
    private fun cdnUrl(raw: String, host: String): HttpUrl? = raw.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.host == host && it.port == 443 && it.username.isEmpty() && it.password.isEmpty()
    }

    private fun imageUrl(raw: String) = cdnUrl(raw, "pbs.twimg.com")

    private fun mp4Url(raw: String) = cdnUrl(raw, "video.twimg.com")
        ?.takeIf { it.encodedPath.endsWith(".mp4", ignoreCase = true) }?.toString()

    // Keep compatibility with the existing X embed request.
    private fun syndicationToken(tweetId: String): String {
        val value = (tweetId.toDouble() / 1e15) * Math.PI
        return doubleToBase36(value).replace(Regex("[0.]"), "")
    }

    private fun doubleToBase36(value: Double): String {
        val intPart = value.toLong()
        var frac = value - intPart
        val intStr = intPart.toString(36)
        val fracBuilder = StringBuilder()
        repeat(16) {
            frac *= 36
            val digit = frac.toInt().coerceIn(0, 35)
            fracBuilder.append(digit.toString(36))
            frac -= digit
        }
        val fracStr = fracBuilder.toString().trimEnd('0')
        return if (fracStr.isEmpty()) intStr else "$intStr.$fracStr"
    }
}

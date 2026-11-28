package com.example.data.network

import com.example.domain.models.WebSearchResult
import com.example.utils.TelemetryBus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.jsoup.Jsoup

class WebSearchEngine(
    private val networkModule: NetworkModule
) {
    suspend fun search(query: String, maxResults: Int = 5): String = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return@withContext "Search error: empty query provided."
        }

        try {
            val results = searchStructured(cleanQuery, maxResults)
            if (results.isEmpty()) {
                return@withContext "No search results found for \"$cleanQuery\"."
            }

            buildString {
                appendLine("Search results for \"$cleanQuery\":")
                results.forEachIndexed { index, item ->
                    appendLine("${index + 1}. ${item.title}")
                    if (item.url.isNotBlank()) appendLine("   URL: ${item.url}")
                    if (item.snippet.isNotBlank()) appendLine("   Snippet: ${item.snippet}")
                }
            }.trim()
        } catch (e: Exception) {
            val err = "Web search exception: ${e.message ?: e::class.java.simpleName}"
            TelemetryBus.logError("SEARCH", err)
            err
        }
    }

    suspend fun searchStructured(query: String, maxResults: Int = 5): List<WebSearchResult> =
        withContext(Dispatchers.IO) {
            val cleanQuery = query.trim()
            if (cleanQuery.isEmpty()) return@withContext emptyList()

            TelemetryBus.logAction("SEARCH", "Querying DuckDuckGo: \"$cleanQuery\"")
            val url = "https://html.duckduckgo.com/html/".toHttpUrl()
                .newBuilder()
                .addQueryParameter("q", cleanQuery)
                .build()

            val request = Request.Builder()
                .url(url)
                .get()
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
                )
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9")
                .build()

            val client = networkModule.getOkHttpClient()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val err = "Web search HTTP failure (${response.code}): ${response.message}"
                    TelemetryBus.logError("SEARCH", err)
                    return@withContext emptyList()
                }

                val html = response.body?.string().orEmpty()
                if (html.isBlank()) return@withContext emptyList()

                val results = parseDuckDuckGoHtml(html, maxResults)
                TelemetryBus.logInfo("SEARCH", "Parsed ${results.size} web results for \"$cleanQuery\"")
                results
            }
        }

    suspend fun scrapeUrlText(rawUrl: String, maxChars: Int = 1800): String = withContext(Dispatchers.IO) {
        val targetUrl = unwrapDuckDuckGoRedirect(rawUrl)
        if (!targetUrl.startsWith("http://") && !targetUrl.startsWith("https://")) {
            return@withContext "Skipped invalid URL: $targetUrl"
        }

        try {
            val request = Request.Builder()
                .url(targetUrl)
                .get()
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
                )
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .build()

            networkModule.getOkHttpClient().newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext "HTTP ${response.code} fetching $targetUrl"
                }
                val html = response.body?.string().orEmpty()
                if (html.isBlank()) {
                    return@withContext "Empty HTML returned from $targetUrl"
                }

                val doc = Jsoup.parse(html, targetUrl)
                doc.select("script, style, nav, footer, header, aside, noscript").remove()
                val title = doc.title().trim()
                val bodyText = doc.body()?.text()?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
                val summaryBody = bodyText.take(maxChars)
                if (title.isNotEmpty()) {
                    "[$title]\n$summaryBody"
                } else {
                    summaryBody
                }
            }
        } catch (e: Exception) {
            "Scrape error for $targetUrl: ${e.message ?: e::class.java.simpleName}"
        }
    }

    private fun parseDuckDuckGoHtml(html: String, maxResults: Int): List<WebSearchResult> {
        val doc = Jsoup.parse(html)
        val elements = doc.select("div.result, div.results_links")
        val parsed = mutableListOf<WebSearchResult>()

        for (element in elements) {
            if (parsed.size >= maxResults) break
            val titleLink = element.selectFirst("a.result__a") ?: continue
            val title = titleLink.text().trim()
            val href = unwrapDuckDuckGoRedirect(titleLink.attr("href").trim())
            val snippet = element.selectFirst(".result__snippet")?.text()?.trim().orEmpty()
            if (title.isNotEmpty()) {
                parsed.add(
                    WebSearchResult(
                        title = title,
                        url = href,
                        snippet = snippet
                    )
                )
            }
        }
        return parsed
    }

    private fun unwrapDuckDuckGoRedirect(rawHref: String): String {
        val clean = rawHref.trim()
        val normalized = if (clean.startsWith("//")) "https:$clean" else clean
        return try {
            if (normalized.contains("duckduckgo.com/l/?") && normalized.contains("uddg=")) {
                val parsed = normalized.toHttpUrl()
                parsed.queryParameter("uddg") ?: normalized
            } else {
                normalized
            }
        } catch (_: Exception) {
            normalized
        }
    }
}

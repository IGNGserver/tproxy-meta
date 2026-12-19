package io.github.igngserver.tproxymeta.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class MihomoApi {

    private val localClient = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .build()

    private val subDirectClient = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .followRedirects(true)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private fun encodePath(segment: String): String =
        URLEncoder.encode(segment, "UTF-8").replace("+", "%20")

    private fun baseUrl(port: Int) = "http://127.0.0.1:$port"

    private fun reqBuilder(port: Int, secret: String, path: String): Request.Builder {
        val b = Request.Builder().url("${baseUrl(port)}$path")
        if (secret.isNotEmpty()) {
            b.header("Authorization", "Bearer $secret")
        }
        return b
    }

    suspend fun getProxies(port: Int, secret: String): Pair<List<ProxyGroupInfo>, Map<String, ProxyNodeInfo>> =
        withContext(Dispatchers.IO) {
            val req = reqBuilder(port, secret, "/proxies").get().build()
            localClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Mihomo API /proxies HTTP ${resp.code}")
                }
                val body = resp.body?.string() ?: "{}"
                val root = JSONObject(body).optJSONObject("proxies") ?: JSONObject()

                val nodesMap = LinkedHashMap<String, ProxyNodeInfo>()
                val groupsMap = LinkedHashMap<String, ProxyGroupInfo>()
                val groupTypes = setOf("Selector", "URLTest", "Fallback", "LoadBalance", "Relay")

                val keys = root.keys()
                while (keys.hasNext()) {
                    val name = keys.next()
                    val obj = root.optJSONObject(name) ?: continue
                    val type = obj.optString("type", "Unknown")
                    val now = obj.optString("now", "")
                    val allArr = obj.optJSONArray("all")
                    val allList = mutableListOf<String>()
                    if (allArr != null) {
                        for (i in 0 until allArr.length()) {
                            allList.add(allArr.optString(i))
                        }
                    }

                    // Extract latest delay from history
                    var delay: Int? = null
                    val hist = obj.optJSONArray("history")
                    if (hist != null && hist.length() > 0) {
                        val last = hist.optJSONObject(hist.length() - 1)
                        val d = last?.optInt("delay", 0) ?: 0
                        delay = if (d > 0) d else -1
                    }

                    val isGroup = allList.isNotEmpty() || type in groupTypes
                    nodesMap[name] = ProxyNodeInfo(
                        name = name,
                        type = type,
                        delay = delay,
                        isGroup = isGroup,
                        now = now.ifEmpty { null },
                        all = allList
                    )

                    if (isGroup && name != "GLOBAL") {
                        groupsMap[name] = ProxyGroupInfo(
                            name = name,
                            type = type,
                            now = now,
                            all = allList
                        )
                    }
                }

                // Order groups using GLOBAL.all order (same as Clash Meta)
                val orderedGroups = mutableListOf<ProxyGroupInfo>()
                val seen = HashSet<String>()
                val globalAll = nodesMap["GLOBAL"]?.all ?: emptyList()
                for (item in globalAll) {
                    val g = groupsMap[item]
                    if (g != null && seen.add(item)) {
                        orderedGroups.add(g)
                    }
                }
                for ((k, g) in groupsMap) {
                    if (seen.add(k)) {
                        orderedGroups.add(g)
                    }
                }

                orderedGroups to nodesMap
            }
        }

    suspend fun selectProxy(port: Int, secret: String, groupName: String, nodeName: String): Boolean =
        withContext(Dispatchers.IO) {
            val payload = JSONObject().put("name", nodeName).toString()
            val body = payload.toRequestBody("application/json; charset=utf-8".toMediaType())
            val req = reqBuilder(port, secret, "/proxies/${encodePath(groupName)}")
                .put(body)
                .build()
            localClient.newCall(req).execute().use { resp ->
                resp.isSuccessful
            }
        }

    suspend fun testNodeDelay(
        port: Int,
        secret: String,
        nodeName: String,
        testUrl: String,
        timeoutMs: Int = 5000
    ): Int = withContext(Dispatchers.IO) {
        val urlEnc = URLEncoder.encode(testUrl, "UTF-8")
        val path = "/proxies/${encodePath(nodeName)}/delay?url=$urlEnc&timeout=$timeoutMs"
        val req = reqBuilder(port, secret, path).get().build()
        try {
            localClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext -1
                val json = JSONObject(resp.body?.string() ?: "{}")
                val delay = json.optInt("delay", 0)
                if (delay > 0) delay else -1
            }
        } catch (_: Throwable) {
            -1
        }
    }

    suspend fun testGroupDelay(
        port: Int,
        secret: String,
        groupName: String,
        testUrl: String,
        timeoutMs: Int = 5000
    ): Map<String, Int> = withContext(Dispatchers.IO) {
        val urlEnc = URLEncoder.encode(testUrl, "UTF-8")
        val path = "/group/${encodePath(groupName)}/delay?url=$urlEnc&timeout=$timeoutMs"
        val client = localClient.newBuilder()
            .readTimeout((timeoutMs + 5000).toLong(), TimeUnit.MILLISECONDS)
            .build()
        val req = reqBuilder(port, secret, path).get().build()
        val result = LinkedHashMap<String, Int>()
        try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext emptyMap()
                val json = JSONObject(resp.body?.string() ?: "{}")
                val keys = json.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = json.optInt(k, -1)
                    result[k] = if (v > 0) v else -1
                }
            }
        } catch (_: Throwable) {
        }
        result
    }

    suspend fun setMode(port: Int, secret: String, mode: String): Boolean =
        withContext(Dispatchers.IO) {
            val payload = JSONObject().put("mode", mode).toString()
            val body = payload.toRequestBody("application/json; charset=utf-8".toMediaType())
            val req = reqBuilder(port, secret, "/configs").patch(body).build()
            try {
                localClient.newCall(req).execute().use { it.isSuccessful }
            } catch (_: Throwable) {
                false
            }
        }

    suspend fun getConnectionsSummary(port: Int, secret: String): TrafficStats =
        withContext(Dispatchers.IO) {
            val req = reqBuilder(port, secret, "/connections").get().build()
            localClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext TrafficStats()
                val json = JSONObject(resp.body?.string() ?: "{}")
                val conns = json.optJSONArray("connections")
                TrafficStats(
                    upTotal = json.optLong("uploadTotal", 0L),
                    downTotal = json.optLong("downloadTotal", 0L),
                    connectionsCount = conns?.length() ?: 0
                )
            }
        }

    suspend fun downloadSubscription(
        url: String,
        localMixedPort: Int,
        proxyRunning: Boolean
    ): SubDownloadResult = withContext(Dispatchers.IO) {
        val clients = mutableListOf(subDirectClient)
        if (proxyRunning && localMixedPort > 0) {
            val proxied = subDirectClient.newBuilder()
                .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", localMixedPort)))
                .build()
            clients.add(proxied)
        }

        var lastError: Throwable? = null
        for (client in clients) {
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "clash-verge/v2.2.3 ClashMetaForAndroid/2.11")
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("HTTP ${resp.code}")
                    }
                    val body = resp.body?.string() ?: ""
                    if (body.isBlank()) {
                        throw IllegalStateException("订阅返回内容为空")
                    }

                    // Parse Subscription-Userinfo header
                    var upload = 0L
                    var download = 0L
                    var total = 0L
                    var expire = 0L
                    val userInfo = resp.header("subscription-userinfo")
                        ?: resp.header("Subscription-Userinfo")
                    if (!userInfo.isNullOrBlank()) {
                        userInfo.split(";").forEach { part ->
                            val kv = part.trim().split("=", limit = 2)
                            if (kv.size == 2) {
                                val v = kv[1].trim().toLongOrNull() ?: 0L
                                when (kv[0].trim().lowercase()) {
                                    "upload" -> upload = v
                                    "download" -> download = v
                                    "total" -> total = v
                                    "expire" -> expire = if (v in 1..9_999_999_999L) v * 1000L else v
                                }
                            }
                        }
                    }

                    // Parse Content-Disposition filename
                    var suggested: String? = null
                    val cd = resp.header("content-disposition")
                    if (!cd.isNullOrBlank()) {
                        val utf8Match = Regex("filename\\*=UTF-8''([^;]+)", RegexOption.IGNORE_CASE).find(cd)
                        val plainMatch = Regex("filename=\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(cd)
                        val rawName = utf8Match?.groupValues?.get(1) ?: plainMatch?.groupValues?.get(1)
                        if (!rawName.isNullOrBlank()) {
                            suggested = try {
                                URLDecoder.decode(rawName, "UTF-8")
                            } catch (_: Throwable) {
                                rawName
                            }.removeSuffix(".yaml").removeSuffix(".yml").trim()
                        }
                    }

                    return@withContext SubDownloadResult(
                        yaml = body,
                        suggestedName = suggested,
                        upload = upload,
                        download = download,
                        total = total,
                        expire = expire
                    )
                }
            } catch (t: Throwable) {
                lastError = t
            }
        }
        throw IllegalStateException("下载订阅失败: ${lastError?.message ?: "网络异常"}")
    }
}

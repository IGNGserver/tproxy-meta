package io.github.igngserver.tproxymeta.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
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
        .followRedirects(false)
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

    // Null means the core cannot identify any live connection for this UID.
    // Avoid exporting destinations, URLs, credentials or per-connection metadata.
    suspend fun observedPaths(status: DaemonStatus, uid: Int): CorePaths? = withContext(Dispatchers.IO) {
        if (!status.mihomoRunning || uid < 0) return@withContext null
        val req = reqBuilder(status.apiPort, status.secret, "/connections").get().build()
        localClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@withContext null
            val list = JSONObject(resp.body?.string() ?: "{}").optJSONArray("connections")
                ?: return@withContext null
            var direct = 0
            var forwarded = 0
            var unknown = 0
            for (index in 0 until list.length()) {
                val row = list.optJSONObject(index) ?: continue
                if (row.optJSONObject("metadata")?.optInt("uid", -1) != uid) continue
                val outbound = row.optJSONArray("chains")?.optString(0).orEmpty()
                when (outbound) {
                    "DIRECT" -> direct++
                    "", "REJECT", "REJECT-DROP", "PASS" -> unknown++
                    else -> forwarded++
                }
            }
            if (direct + forwarded + unknown == 0) null else CorePaths(direct, forwarded, unknown)
        }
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
    ): Int = suspendCancellableCoroutine { result ->
        val urlEnc = URLEncoder.encode(testUrl, "UTF-8")
        val path = "/proxies/${encodePath(nodeName)}/delay?url=$urlEnc&timeout=$timeoutMs"
        val call = localClient.newCall(reqBuilder(port, secret, path).get().build())
        result.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                result.resume(if (e is java.net.SocketTimeoutException) -2 else -1)
            }

            override fun onResponse(call: Call, response: Response) {
                val delay = try {
                    response.use {
                        when {
                            it.code == 504 || it.code == 408 -> -2
                            !it.isSuccessful -> -1
                            else -> JSONObject(it.body?.string() ?: "{}").optInt("delay").takeIf { ms -> ms > 0 } ?: -1
                        }
                    }
                } catch (_: Exception) {
                    -1
                }
                result.resume(delay)
            }
        })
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

    suspend fun connections(port: Int, secret: String, details: Boolean): ConnectionsSnapshot =
        withContext(Dispatchers.IO) {
            val req = reqBuilder(port, secret, "/connections").get().build()
            localClient.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { "连接查询失败 (HTTP ${resp.code})" }
                val json = JSONObject(resp.body?.string() ?: error("连接响应为空"))
                val conns = json.optJSONArray("connections")
                val totals = TrafficStats(
                    upTotal = json.getLong("uploadTotal"),
                    downTotal = json.getLong("downloadTotal"),
                    connectionsCount = conns?.length() ?: 0
                )
                val items = if (!details || conns == null) emptyList() else buildList {
                    for (i in 0 until conns.length()) {
                        val item = conns.optJSONObject(i) ?: continue
                        val meta = item.optJSONObject("metadata") ?: continue
                        val chains = item.optJSONArray("chains")
                        val id = item.optString("id")
                        if (id.isBlank()) continue
                        add(ConnectionInfo(
                            id = id, host = meta.optString("host"),
                            source = meta.optString("sourceIP"), destination = meta.optString("destinationIP"),
                            port = meta.optString("destinationPort"), network = meta.optString("network"),
                            chains = if (chains == null) emptyList() else List(chains.length()) { chains.optString(it) },
                            rule = item.optString("rule"), payload = item.optString("rulePayload"),
                            upload = item.optLong("upload"), download = item.optLong("download")
                        ))
                    }
                }
                ConnectionsSnapshot(totals, items.distinctBy { it.id })
            }
        }

    suspend fun closeConnection(port: Int, secret: String, id: String) = withContext(Dispatchers.IO) {
        require(id.matches(Regex("[a-zA-Z0-9_-]+"))) { "无法识别连接 ID" }
        val req = reqBuilder(port, secret, "/connections/${encodePath(id)}").delete().build()
        localClient.newCall(req).execute().use { resp ->
            check(resp.isSuccessful) { "无法关闭连接 (HTTP ${resp.code})" }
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

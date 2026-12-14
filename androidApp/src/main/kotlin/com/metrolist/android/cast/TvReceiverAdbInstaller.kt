package com.metrolist.android.cast

import android.content.Context
import com.metrolist.shared.cast.CastDevice
import com.metrolist.shared.cast.CastProtocol
import com.metrolist.shared.cast.TV_RECEIVER_DEVICE_ID_PREFIX
import com.metrolist.shared.cast.TV_RECEIVER_ENDPOINT_PREFIX
import com.metrolist.shared.settings.Settings
import dadb.AdbKeyPair
import dadb.Dadb
import dadb.InstallResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import timber.log.Timber
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

data class TvReceiverInstallOutcome(
    val host: String,
    val adbPort: Int,
    val tvModel: String,
    val overlayGranted: Boolean,
)

object TvReceiverAdbInstaller {
    const val RECEIVER_PACKAGE = "com.metrolist.tvreceiver"
    const val RECEIVER_ACTIVITY = "com.metrolist.tvreceiver/.ReceiverActivity"
    const val RECEIVER_ASSET_PATH = "tv-receiver/metrolist-tv-receiver.apk"
    const val DEFAULT_ADB_PORT = 5555
    const val RECEIVER_CONTROL_PORT = 57644

    private const val TAG = "TvReceiverAdb"
    private val SAFE_URL_REGEX = Regex("""^https?://[A-Za-z0-9._:/?#\[\]@!$&'()*+,;=%-]+$""")

    fun hasSavedAdbKeys(context: Context): Boolean {
        val dir = File(context.filesDir, "adb")
        return File(dir, "adbkey").isFile && File(dir, "adbkey.pub").isFile
    }

    fun getOrCreateKeyPair(context: Context): AdbKeyPair {
        val dir = File(context.filesDir, "adb")
        if (!dir.exists()) dir.mkdirs()
        val privateKeyFile = File(dir, "adbkey")
        val publicKeyFile = File(dir, "adbkey.pub")
        if (!privateKeyFile.isFile || !publicKeyFile.isFile) {
            AdbKeyPair.generate(privateKeyFile, publicKeyFile)
        }
        return AdbKeyPair.read(privateKeyFile, publicKeyFile)
    }

    fun savedTvReceiverDevice(context: Context): List<CastDevice> {
        val host = Settings.shared.castTvReceiverHost.trim()
        if (host.isEmpty()) return emptyList()
        val pingName = pingReceiverSync(host, RECEIVER_CONTROL_PORT)
        if (pingName == null && !hasSavedAdbKeys(context)) return emptyList()
        val displayName =
            pingName
                ?: Settings.shared.castTvReceiverName.trim().ifBlank { "Android TV ($host)" }
        return listOf(
            CastDevice(
                id = "$TV_RECEIVER_DEVICE_ID_PREFIX$host",
                name = displayName,
                protocol = CastProtocol.LOCAL_WEB,
                host = host,
                port = RECEIVER_CONTROL_PORT,
                endpoint = "$TV_RECEIVER_ENDPOINT_PREFIX$host:$RECEIVER_CONTROL_PORT",
            ),
        )
    }

    suspend fun testConnection(
        context: Context,
        host: String,
        adbPort: Int,
        onStatus: (String) -> Unit = {},
    ): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cleanHost = requireValidHost(host)
                val cleanPort = requireValidPort(adbPort)
                onStatus("Preparing ADB keys...")
                val keyPair = getOrCreateKeyPair(context.applicationContext)
                onStatus("Connecting to $cleanHost:$cleanPort (Accept Allow USB debugging on TV if shown)...")
                Dadb.create(
                    host = cleanHost,
                    port = cleanPort,
                    keyPair = keyPair,
                    connectTimeout = 8_000,
                    socketTimeout = 45_000,
                ).use { dadb ->
                    val model =
                        dadb
                            .shell("getprop ro.product.model")
                            .allOutput
                            .trim()
                            .ifBlank { "Android TV" }
                    Settings.shared.castTvReceiverHost = cleanHost
                    Settings.shared.castTvReceiverPort = cleanPort
                    if (Settings.shared.castTvReceiverName.isBlank()) {
                        Settings.shared.castTvReceiverName = model
                    }
                    model
                }
            }
        }

    suspend fun installBundledReceiver(
        context: Context,
        host: String,
        adbPort: Int,
        onStatus: (String) -> Unit = {},
    ): Result<TvReceiverInstallOutcome> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cleanHost = requireValidHost(host)
                val cleanPort = requireValidPort(adbPort)
                val appContext = context.applicationContext

                onStatus("Extracting bundled TV Receiver APK...")
                val apkFile = extractBundledApk(appContext)

                onStatus("Preparing ADB authentication key...")
                val keyPair = getOrCreateKeyPair(appContext)

                onStatus("Connecting to $cleanHost:$cleanPort (Accept Allow USB debugging on TV if shown)...")
                Dadb.create(
                    host = cleanHost,
                    port = cleanPort,
                    keyPair = keyPair,
                    connectTimeout = 8_000,
                    socketTimeout = 45_000,
                ).use { dadb ->
                    val model =
                        runCatching { dadb.shell("getprop ro.product.model").allOutput.trim() }
                            .getOrNull()
                            ?.ifBlank { null }
                            ?: "Android TV"

                    onStatus("Installing TV Receiver on $model...")
                    when (val result = dadb.install(apkFile, "-r", "-t")) {
                        is InstallResult.Success -> Unit
                        is InstallResult.Failure -> error("Install failed: ${result.reason.trim()}")
                    }

                    onStatus("Granting overlay and background permissions...")
                    val overlayResult =
                        runCatching {
                            dadb.shell("appops set $RECEIVER_PACKAGE SYSTEM_ALERT_WINDOW allow")
                        }.getOrNull()
                    val overlayGranted = overlayResult?.exitCode == 0
                    runCatching { dadb.shell("dumpsys deviceidle whitelist +$RECEIVER_PACKAGE") }

                    onStatus("Starting TV Receiver background service...")
                    runCatching {
                        dadb.shell("am start -n $RECEIVER_ACTIVITY --ez initOnly true")
                    }

                    Settings.shared.castTvReceiverHost = cleanHost
                    Settings.shared.castTvReceiverPort = cleanPort
                    Settings.shared.castTvReceiverName = model

                    TvReceiverInstallOutcome(
                        host = cleanHost,
                        adbPort = cleanPort,
                        tvModel = model,
                        overlayGranted = overlayGranted,
                    )
                }
            }
        }

    suspend fun uninstallReceiver(
        context: Context,
        host: String,
        adbPort: Int,
        onStatus: (String) -> Unit = {},
    ): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cleanHost = requireValidHost(host)
                val cleanPort = requireValidPort(adbPort)
                onStatus("Connecting to $cleanHost:$cleanPort...")
                val keyPair = getOrCreateKeyPair(context.applicationContext)
                Dadb.create(
                    host = cleanHost,
                    port = cleanPort,
                    keyPair = keyPair,
                    connectTimeout = 8_000,
                    socketTimeout = 30_000,
                ).use { dadb ->
                    onStatus("Uninstalling TV Receiver...")
                    dadb.uninstall(RECEIVER_PACKAGE)
                    if (Settings.shared.castTvReceiverHost.trim() == cleanHost) {
                        Settings.shared.castTvReceiverHost = ""
                        Settings.shared.castTvReceiverName = ""
                    }
                }
            }
        }

    suspend fun openUrl(
        context: Context,
        host: String,
        controlPort: Int,
        adbPort: Int,
        url: String,
    ): Boolean =
        withContext(Dispatchers.IO) {
            val cleanHost = host.trim()
            if (cleanHost.isEmpty()) return@withContext false
            val encoded = URLEncoder.encode(url, StandardCharsets.UTF_8.name())
            val httpOpened = sendLanControlRequest(cleanHost, controlPort, "/open?url=$encoded")
            if (httpOpened) return@withContext true

            if (!hasSavedAdbKeys(context) || adbPort !in 1..65_535 || !SAFE_URL_REGEX.matches(url)) {
                return@withContext false
            }
            runCatching {
                val keyPair = getOrCreateKeyPair(context.applicationContext)
                Dadb.create(
                    host = cleanHost,
                    port = adbPort,
                    keyPair = keyPair,
                    connectTimeout = 3_000,
                    socketTimeout = 6_000,
                ).use { dadb ->
                    val response = dadb.shell("am start -n $RECEIVER_ACTIVITY --es url '$url'")
                    response.exitCode == 0
                }
            }.onFailure { error ->
                Timber.tag(TAG).w(error, "ADB fallback open failed for %s", cleanHost)
            }.getOrDefault(false)
        }

    suspend fun closeReceiver(
        context: Context,
        host: String,
        controlPort: Int,
        adbPort: Int,
    ) {
        withContext(Dispatchers.IO) {
            val cleanHost = host.trim()
            if (cleanHost.isEmpty()) return@withContext
            val closedOverHttp = sendLanControlRequest(cleanHost, controlPort, "/close")
            if (closedOverHttp || !hasSavedAdbKeys(context) || adbPort !in 1..65_535) return@withContext
            runCatching {
                val keyPair = getOrCreateKeyPair(context.applicationContext)
                Dadb.create(
                    host = cleanHost,
                    port = adbPort,
                    keyPair = keyPair,
                    connectTimeout = 2_500,
                    socketTimeout = 4_000,
                ).use { dadb ->
                    dadb.shell("am start -n $RECEIVER_ACTIVITY --es action close")
                }
            }
        }
    }

    suspend fun getVolume(
        host: String,
        controlPort: Int,
    ): Float? =
        withContext(Dispatchers.IO) {
            val cleanHost = host.trim()
            if (cleanHost.isEmpty()) return@withContext null
            val response =
                sendLanControlRaw(cleanHost, controlPort, "/ping", connectTimeoutMs = 900, readTimeoutMs = 1_200)
                    ?: return@withContext null
            val statusLine = response.lineSequence().firstOrNull().orEmpty()
            if (!statusLine.contains(" 200")) return@withContext null
            val jsonBody = response.substringAfter("\r\n\r\n", "")
            if (jsonBody.isBlank()) return@withContext null
            runCatching {
                val obj = Json.parseToJsonElement(jsonBody).jsonObject
                if (obj["volumeControl"]?.jsonPrimitive?.booleanOrNull != true) return@runCatching null
                obj["volume"]?.jsonPrimitive?.floatOrNull?.coerceIn(0f, 1f)
            }.getOrNull()
        }

    suspend fun setVolume(
        host: String,
        controlPort: Int,
        volume: Float,
    ): Boolean =
        withContext(Dispatchers.IO) {
            val cleanHost = host.trim()
            if (cleanHost.isEmpty()) return@withContext false
            val formatted = String.format(Locale.US, "%.4f", volume.coerceIn(0f, 1f))
            sendLanControlRequest(cleanHost, controlPort, "/volume?level=$formatted")
        }

    private fun pingReceiverSync(
        host: String,
        port: Int,
    ): String? {
        val response = sendLanControlRaw(host, port, "/ping", connectTimeoutMs = 900, readTimeoutMs = 1_200) ?: return null
        val jsonBody = response.substringAfter("\r\n\r\n", "")
        if (jsonBody.isBlank()) return null
        return runCatching {
            Json
                .parseToJsonElement(jsonBody)
                .jsonObject["name"]
                ?.jsonPrimitive
                ?.contentOrNull
                ?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private fun sendLanControlRequest(
        host: String,
        port: Int,
        path: String,
    ): Boolean {
        val response = sendLanControlRaw(host, port, path, connectTimeoutMs = 1_500, readTimeoutMs = 2_500) ?: return false
        val statusLine = response.lineSequence().firstOrNull().orEmpty()
        return statusLine.contains(" 200")
    }

    // Raw socket avoids cleartext-HTTP rejection from network_security_config on local LAN IPs.
    private fun sendLanControlRaw(
        host: String,
        port: Int,
        path: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
    ): String? =
        runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
                socket.soTimeout = readTimeoutMs
                val req =
                    "GET $path HTTP/1.1\r\n" +
                        "Host: $host:$port\r\n" +
                        "Connection: close\r\n\r\n"
                socket.getOutputStream().apply {
                    write(req.toByteArray(StandardCharsets.US_ASCII))
                    flush()
                }
                socket.getInputStream().readBytes().toString(StandardCharsets.UTF_8)
            }
        }.getOrNull()

    private fun extractBundledApk(context: Context): File {
        val outFile = File(context.cacheDir, "metrolist-tv-receiver.apk")
        context.assets.open(RECEIVER_ASSET_PATH).use { input ->
            outFile.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        require(outFile.isFile && outFile.length() > 0L) {
            "Bundled TV Receiver APK is missing from assets"
        }
        return outFile
    }

    private fun requireValidHost(host: String): String {
        val clean = host.trim()
        require(clean.isNotEmpty()) { "Enter the TV IP address" }
        require(!clean.any { it.isWhitespace() }) { "TV IP address must not contain spaces" }
        return clean
    }

    private fun requireValidPort(port: Int): Int {
        require(port in 1..65_535) { "Port must be between 1 and 65535" }
        return port
    }
}

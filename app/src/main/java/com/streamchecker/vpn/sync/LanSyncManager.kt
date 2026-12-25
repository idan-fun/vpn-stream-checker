package com.streamchecker.vpn.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.security.GeneralSecurityException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class DiscoveredSyncPeer(
    val ip: String,
    val port: Int,
    val deviceName: String,
    val saltBase64: String,
    val lastSeenMs: Long
) {
    fun addressLabel(): String = "$ip:$port"
}

data class TargetEndpoint(
    val host: String,
    val port: Int
)

class LanSyncReceiverSession internal constructor(
    val localIp: String?,
    val port: Int,
    val pin: String,
    val saltBase64: String,
    private val serverSocket: ServerSocket,
    private val jobs: List<Job>
) : Closeable {
    private val closed = AtomicBoolean(false)

    fun addressDisplay(): String {
        val ip = localIp ?: "Same Wi-Fi"
        return "$ip:$port"
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        jobs.forEach { it.cancel() }
        try {
            serverSocket.close()
        } catch (_: Exception) {
        }
    }
}

/**
 * Zero-cloud, LAN-only Phone <-> Google TV sync over local Wi-Fi/Ethernet.
 * - Receiver starts an ephemeral HTTP server with a random 4-digit PIN + 16-byte salt
 *   and advertises its presence (no secrets) via UDP LAN broadcast.
 * - Sender auto-discovers receivers on the same network (or accepts direct IP:Port),
 *   encrypts the SyncPayload with PBKDF2 + AES-256-GCM using the 4-digit PIN, and POSTs it.
 */
object LanSyncManager {

    const val DEFAULT_PORT = 8765
    const val UDP_DISCOVERY_PORT = 45876
    const val MAX_FAILED_PIN_ATTEMPTS = 5
    private const val MAX_BODY_BYTES = 512 * 1024
    private const val BEACON_MAGIC = "VPNSC_SYNC_V1"

    fun getLocalIpv4Address(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            val candidates = mutableListOf<Pair<Int, String>>()
            for (ni in interfaces) {
                if (!ni.isUp || ni.isLoopback || ni.isVirtual) continue
                val name = ni.name.lowercase()
                // Skip VPN tunnels and cellular interfaces
                if (name.startsWith("tun") || name.startsWith("wg") ||
                    name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("ppp")
                ) continue
                val priority = when {
                    name.startsWith("wlan") || name.startsWith("wifi") -> 0
                    name.startsWith("eth") || name.startsWith("en") -> 1
                    else -> 2
                }
                for (addr in ni.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        val host = addr.hostAddress
                        if (!host.isNullOrBlank()) {
                            candidates.add(priority to host)
                        }
                    }
                }
            }
            candidates.minByOrNull { it.first }?.second
        } catch (_: Exception) {
            null
        }
    }

    fun parseTargetAddress(rawInput: String, localIpv4: String?): TargetEndpoint? {
        val cleaned = rawInput.trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .substringBefore("/")
            .trim()
        if (cleaned.isEmpty()) return null

        val hostPart: String
        val portPart: Int
        val colonIdx = cleaned.lastIndexOf(':')
        if (colonIdx > 0 && colonIdx < cleaned.lastIndex) {
            hostPart = cleaned.substring(0, colonIdx).trim()
            portPart = cleaned.substring(colonIdx + 1).trim().toIntOrNull() ?: return null
            if (portPart !in 1..65535) return null
        } else {
            hostPart = cleaned
            portPart = DEFAULT_PORT
        }

        // Allow shorthand last-octet entry like "42" or ".42" when on a /24 LAN
        val trimmedHost = hostPart.removePrefix(".")
        val lastOctet = trimmedHost.toIntOrNull()
        val resolvedHost = if (lastOctet != null && lastOctet in 1..254 && !localIpv4.isNullOrBlank()) {
            val prefix = localIpv4.substringBeforeLast('.', "")
            if (prefix.count { it == '.' } == 2) "$prefix.$lastOctet" else return null
        } else {
            hostPart
        }

        if (resolvedHost.isBlank() || resolvedHost.contains(' ')) return null
        return TargetEndpoint(resolvedHost, portPart)
    }

    fun startReceiver(
        scope: CoroutineScope,
        deviceName: String,
        bindPort: Int = DEFAULT_PORT,
        broadcastUdp: Boolean = true,
        onReceived: (SyncPayload) -> Unit,
        onStatusError: (String) -> Unit
    ): LanSyncReceiverSession {
        val serverSocket = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(bindPort))
            }
        } catch (_: Exception) {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(0))
            }
        }
        val actualPort = serverSocket.localPort
        val pin = SyncCrypto.generatePin()
        val salt = SyncCrypto.generateSalt()
        val saltBase64 = SyncCrypto.encodeBase64(salt)
        val localIp = getLocalIpv4Address()
        val failedAttempts = AtomicInteger(0)
        val completed = AtomicBoolean(false)

        val jobs = mutableListOf<Job>()

        if (broadcastUdp) {
            jobs += scope.launch(Dispatchers.IO) {
                runUdpBeaconLoop(deviceName = deviceName, port = actualPort, saltBase64 = saltBase64)
            }
        }

        jobs += scope.launch(Dispatchers.IO) {
            try {
                while (isActive && !serverSocket.isClosed && !completed.get()) {
                    val client = try {
                        serverSocket.accept()
                    } catch (_: Exception) {
                        break
                    }
                    try {
                        handleHttpClient(
                            socket = client,
                            deviceName = deviceName,
                            pin = pin,
                            salt = salt,
                            saltBase64 = saltBase64,
                            failedAttempts = failedAttempts,
                            onValidPayload = { payload ->
                                completed.set(true)
                                onReceived(payload)
                            },
                            onLocked = { msg ->
                                completed.set(true)
                                onStatusError(msg)
                            }
                        )
                    } catch (_: Exception) {
                    } finally {
                        try {
                            client.close()
                        } catch (_: Exception) {
                        }
                    }
                    if (completed.get()) {
                        try {
                            serverSocket.close()
                        } catch (_: Exception) {
                        }
                        break
                    }
                }
            } finally {
                try {
                    serverSocket.close()
                } catch (_: Exception) {
                }
            }
        }

        return LanSyncReceiverSession(
            localIp = localIp,
            port = actualPort,
            pin = pin,
            saltBase64 = saltBase64,
            serverSocket = serverSocket,
            jobs = jobs
        )
    }

    fun startDiscovery(
        scope: CoroutineScope,
        ignoreLocalIp: String? = getLocalIpv4Address(),
        onPeersChanged: (List<DiscoveredSyncPeer>) -> Unit
    ): Closeable {
        val active = AtomicBoolean(true)
        var udpSocket: DatagramSocket? = null
        val peers = LinkedHashMap<String, DiscoveredSyncPeer>()
        val peersLock = Any()

        fun upsertPeer(peer: DiscoveredSyncPeer) {
            val snapshot: List<DiscoveredSyncPeer>? = synchronized(peersLock) {
                val key = "${peer.ip}:${peer.port}"
                val prev = peers[key]
                peers[key] = peer
                if (prev == null || prev.deviceName != peer.deviceName || prev.saltBase64 != peer.saltBase64) {
                    peers.values.toList()
                } else {
                    null
                }
            }
            if (snapshot != null) onPeersChanged(snapshot)
        }

        fun expireStalePeers() {
            val snapshot: List<DiscoveredSyncPeer>? = synchronized(peersLock) {
                val now = System.currentTimeMillis()
                val expiredKeys = peers.filterValues { now - it.lastSeenMs > 9_000L }.keys.toList()
                if (expiredKeys.isNotEmpty()) {
                    expiredKeys.forEach { peers.remove(it) }
                    peers.values.toList()
                } else {
                    null
                }
            }
            if (snapshot != null) onPeersChanged(snapshot)
        }

        val udpJob = scope.launch(Dispatchers.IO) {
            try {
                val sock = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 1000
                    bind(InetSocketAddress(UDP_DISCOVERY_PORT))
                }
                udpSocket = sock
                val buf = ByteArray(1024)
                while (isActive && active.get() && !sock.isClosed) {
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        sock.receive(packet)
                        val senderIp = packet.address?.hostAddress.orEmpty()
                        if (senderIp.isNotBlank() && senderIp != ignoreLocalIp) {
                            val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                            val obj = JSONObject(text)
                            if (obj.optString("magic") == BEACON_MAGIC) {
                                val port = obj.optInt("port", DEFAULT_PORT)
                                val name = obj.optString("deviceName", "Android Device").take(40)
                                val salt = obj.optString("salt", "")
                                if (port in 1..65535 && salt.isNotBlank()) {
                                    upsertPeer(
                                        DiscoveredSyncPeer(
                                            ip = senderIp,
                                            port = port,
                                            deviceName = name,
                                            saltBase64 = salt,
                                            lastSeenMs = System.currentTimeMillis()
                                        )
                                    )
                                }
                            }
                        }
                    } catch (_: SocketTimeoutException) {
                        // periodic expiry check
                    } catch (_: Exception) {
                        if (!active.get()) break
                    }
                    expireStalePeers()
                }
            } catch (_: Exception) {
                // UDP discovery unavailable; TCP subnet scan & manual IP still work.
            } finally {
                try {
                    udpSocket?.close()
                } catch (_: Exception) {
                }
            }
        }

        // Parallel TCP /24 subnet probe on DEFAULT_PORT for routers/phones that drop UDP broadcasts
        val subnetJob = scope.launch(Dispatchers.IO) {
            val localIp = ignoreLocalIp ?: return@launch
            val prefix = localIp.substringBeforeLast('.', "")
            if (prefix.count { it == '.' } != 2) return@launch

            while (isActive && active.get()) {
                val targets = (1..254).map { "$prefix.$it" }.filter { it != localIp }
                val workerCount = 32
                val cursor = AtomicInteger(0)
                val workers = List(workerCount) {
                    launch(Dispatchers.IO) {
                        while (isActive && active.get()) {
                            val idx = cursor.getAndIncrement()
                            if (idx >= targets.size) break
                            val candidateIp = targets[idx]
                            val peer = probeReceiverInfo(candidateIp, DEFAULT_PORT, connectTimeoutMs = 300)
                            if (peer != null) {
                                upsertPeer(peer)
                            }
                        }
                    }
                }
                workers.forEach { it.join() }
                expireStalePeers()
                delay(4_500L)
            }
        }

        return Closeable {
            active.set(false)
            udpJob.cancel()
            subnetJob.cancel()
            try {
                udpSocket?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun probeReceiverInfo(host: String, port: Int, connectTimeoutMs: Int): DiscoveredSyncPeer? {
        return try {
            val probeSock = Socket()
            probeSock.connect(InetSocketAddress(host, port), connectTimeoutMs)
            probeSock.close()

            val infoConn = (URL("http://$host:$port/info").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 1_500
                readTimeout = 1_500
                useCaches = false
            }
            try {
                if (infoConn.responseCode != 200) return null
                val body = infoConn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val obj = JSONObject(body)
                if (obj.optString("app") != "vpn_stream_checker") return null
                val salt = obj.optString("salt", "")
                if (salt.isBlank()) return null
                DiscoveredSyncPeer(
                    ip = host,
                    port = port,
                    deviceName = obj.optString("deviceName", "Android Device").take(40),
                    saltBase64 = salt,
                    lastSeenMs = System.currentTimeMillis()
                )
            } finally {
                infoConn.disconnect()
            }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun sendToReceiver(
        host: String,
        port: Int,
        pin: String,
        payload: SyncPayload,
        knownSaltBase64: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        val cleanPin = pin.trim()
        if (cleanPin.length != 4 || !cleanPin.all { it.isDigit() }) {
            return@withContext Result.failure(IllegalArgumentException("Enter the 4-digit PIN shown on the receiving device."))
        }

        try {
            var targetDeviceName = "$host:$port"
            val saltBase64 = if (!knownSaltBase64.isNullOrBlank()) {
                knownSaltBase64
            } else {
                val infoConn = (URL("http://$host:$port/info").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 5_000
                    readTimeout = 5_000
                    useCaches = false
                }
                try {
                    val code = infoConn.responseCode
                    if (code != 200) {
                        return@withContext Result.failure(
                            IllegalStateException("Device at $host:$port rejected handshake (HTTP $code).")
                        )
                    }
                    val body = infoConn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val obj = JSONObject(body)
                    targetDeviceName = obj.optString("deviceName", targetDeviceName)
                    val s = obj.optString("salt", "")
                    if (s.isBlank()) {
                        return@withContext Result.failure(IllegalStateException("Invalid sync device at $host:$port."))
                    }
                    s
                } finally {
                    infoConn.disconnect()
                }
            }

            val salt = SyncCrypto.decodeBase64(saltBase64)
            val encrypted = SyncCrypto.encrypt(payload.toJson(), cleanPin, salt)
            val requestBody = JSONObject().apply {
                put("iv", encrypted.ivBase64)
                put("ciphertext", encrypted.ciphertextBase64)
            }.toString().toByteArray(Charsets.UTF_8)

            val postConn = (URL("http://$host:$port/sync").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8_000
                readTimeout = 10_000
                doOutput = true
                useCaches = false
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Content-Length", requestBody.size.toString())
            }
            try {
                postConn.outputStream.use { it.write(requestBody) }
                val code = postConn.responseCode
                val respStream = if (code in 200..299) postConn.inputStream else postConn.errorStream
                val respText = respStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                val respObj = try {
                    if (respText.isNotBlank()) JSONObject(respText) else null
                } catch (_: Exception) {
                    null
                }
                if (code == 200 && respObj?.optBoolean("ok", false) == true) {
                    val deviceLabel = respObj.optString("deviceName", targetDeviceName)
                    Result.success("Synced to $deviceLabel!")
                } else {
                    val errMsg = respObj?.optString("error").takeIf { !it.isNullOrBlank() }
                        ?: when (code) {
                            403 -> "Wrong PIN — double-check the 4 digits on the other screen."
                            429 -> "Too many wrong PIN attempts. Reopen Sync → Receive on the other device."
                            else -> "Sync failed (HTTP $code)."
                        }
                    Result.failure(IllegalStateException(errMsg))
                }
            } finally {
                postConn.disconnect()
            }
        } catch (e: Exception) {
            val friendly = when {
                e is java.net.ConnectException || e is SocketTimeoutException ->
                    "Could not reach $host:$port. Make sure both devices are on the same Wi-Fi and VPN is disconnected."
                else -> e.message ?: "Sync failed"
            }
            Result.failure(IllegalStateException(friendly, e))
        }
    }

    private suspend fun runUdpBeaconLoop(deviceName: String, port: Int, saltBase64: String) {
        val payloadBytes = JSONObject().apply {
            put("magic", BEACON_MAGIC)
            put("deviceName", deviceName.take(40))
            put("port", port)
            put("salt", saltBase64)
        }.toString().toByteArray(Charsets.UTF_8)

        var sock: DatagramSocket? = null
        try {
            sock = DatagramSocket().apply { broadcast = true }
            while (true) {
                val targets = collectBroadcastAddresses()
                for (dest in targets) {
                    try {
                        sock.send(DatagramPacket(payloadBytes, payloadBytes.size, dest, UDP_DISCOVERY_PORT))
                    } catch (_: Exception) {
                    }
                }
                delay(1_200L)
            }
        } finally {
            try {
                sock?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun collectBroadcastAddresses(): List<InetAddress> {
        val result = LinkedHashSet<InetAddress>()
        try {
            result.add(InetAddress.getByName("255.255.255.255"))
        } catch (_: Exception) {
        }
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (ni in interfaces) {
                if (!ni.isUp || ni.isLoopback || ni.isVirtual) continue
                val name = ni.name.lowercase()
                if (name.startsWith("tun") || name.startsWith("wg")) continue
                for (ia in ni.interfaceAddresses) {
                    val bcast = ia.broadcast
                    if (bcast is Inet4Address) {
                        result.add(bcast)
                    }
                }
            }
        } catch (_: Exception) {
        }
        return result.toList()
    }

    private fun handleHttpClient(
        socket: Socket,
        deviceName: String,
        pin: String,
        salt: ByteArray,
        saltBase64: String,
        failedAttempts: AtomicInteger,
        onValidPayload: (SyncPayload) -> Unit,
        onLocked: (String) -> Unit
    ) {
        socket.soTimeout = 10_000
        val input = BufferedInputStream(socket.getInputStream())
        val output = socket.getOutputStream()

        val requestLine = readAsciiLine(input) ?: return
        val tokens = requestLine.split(" ")
        if (tokens.size < 2) {
            writeJsonResponse(output, 400, """{"ok":false,"error":"Malformed request"}""")
            return
        }
        val method = tokens[0].uppercase()
        val path = tokens[1].substringBefore('?')

        var contentLength = 0
        while (true) {
            val headerLine = readAsciiLine(input) ?: break
            if (headerLine.isEmpty()) break
            val colon = headerLine.indexOf(':')
            if (colon > 0) {
                val key = headerLine.substring(0, colon).trim()
                val value = headerLine.substring(colon + 1).trim()
                if (key.equals("Content-Length", ignoreCase = true)) {
                    contentLength = value.toIntOrNull() ?: 0
                }
            }
        }

        when {
            method == "GET" && path == "/info" -> {
                val json = JSONObject().apply {
                    put("app", "vpn_stream_checker")
                    put("deviceName", deviceName)
                    put("salt", saltBase64)
                }.toString()
                writeJsonResponse(output, 200, json)
            }

            method == "POST" && path == "/sync" -> {
                if (contentLength <= 0 || contentLength > MAX_BODY_BYTES) {
                    writeJsonResponse(output, 413, """{"ok":false,"error":"Payload too large or empty"}""")
                    return
                }
                val bodyBytes = readExactBytes(input, contentLength)
                val bodyObj = try {
                    JSONObject(String(bodyBytes, Charsets.UTF_8))
                } catch (_: Exception) {
                    writeJsonResponse(output, 400, """{"ok":false,"error":"Invalid JSON envelope"}""")
                    return
                }
                val iv = bodyObj.optString("iv", "")
                val ct = bodyObj.optString("ciphertext", "")
                if (iv.isBlank() || ct.isBlank()) {
                    writeJsonResponse(output, 400, """{"ok":false,"error":"Missing encrypted fields"}""")
                    return
                }

                val plainJson = try {
                    SyncCrypto.decrypt(EncryptedEnvelope(iv, ct), pin, salt)
                } catch (_: GeneralSecurityException) {
                    val tries = failedAttempts.incrementAndGet()
                    if (tries >= MAX_FAILED_PIN_ATTEMPTS) {
                        val lockMsg = "Too many wrong PIN attempts. Reopen Sync to generate a new PIN."
                        writeJsonResponse(output, 429, JSONObject().put("ok", false).put("error", lockMsg).toString())
                        onLocked(lockMsg)
                    } else {
                        val msg = "Wrong PIN (attempt $tries of $MAX_FAILED_PIN_ATTEMPTS)."
                        writeJsonResponse(output, 403, JSONObject().put("ok", false).put("error", msg).toString())
                    }
                    return
                }

                val payload = try {
                    SyncPayload.fromJson(plainJson)
                } catch (_: Exception) {
                    writeJsonResponse(output, 400, """{"ok":false,"error":"Corrupted sync payload"}""")
                    return
                }

                val respJson = JSONObject().apply {
                    put("ok", true)
                    put("deviceName", deviceName)
                    put("summary", payload.summaryLine())
                }.toString()
                writeJsonResponse(output, 200, respJson)
                onValidPayload(payload)
            }

            else -> {
                writeJsonResponse(output, 404, """{"ok":false,"error":"Not found"}""")
            }
        }
    }

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream()
        var prevCr = false
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (baos.size() == 0) null else baos.toString("UTF-8")
            }
            if (b == '\n'.code) {
                val bytes = baos.toByteArray()
                val len = if (prevCr && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, Charsets.UTF_8)
            }
            prevCr = (b == '\r'.code)
            if (baos.size() < 4096) baos.write(b)
        }
    }

    private fun readExactBytes(input: BufferedInputStream, length: Int): ByteArray {
        val out = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val n = input.read(out, offset, length - offset)
            if (n <= 0) break
            offset += n
        }
        return if (offset == length) out else out.copyOf(offset)
    }

    private fun writeJsonResponse(output: OutputStream, statusCode: Int, jsonBody: String) {
        val statusText = when (statusCode) {
            200 -> "OK"
            400 -> "Bad Request"
            403 -> "Forbidden"
            404 -> "Not Found"
            413 -> "Payload Too Large"
            429 -> "Too Many Requests"
            else -> "Error"
        }
        val bodyBytes = jsonBody.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $statusCode $statusText\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        output.write(headers.toByteArray(Charsets.US_ASCII))
        output.write(bodyBytes)
        output.flush()
    }
}

package com.localagent.app.core.bridges

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import com.localagent.app.core.model.ToolCategory
import com.localagent.app.core.model.ToolRiskLevel
import com.localagent.app.core.tools.AgentTool
import com.localagent.app.core.tools.ToolDefinition
import com.localagent.app.core.tools.ToolExecutionContext
import com.localagent.app.core.tools.ToolResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

@Serializable
data class UsbOtgDeviceInfo(
    val deviceName: String,
    val vendorId: Int,
    val productId: Int,
    val deviceClass: Int,
    val manufacturerName: String = "",
    val productName: String = "",
    val protocolHint: String = "USB",
    val hasPermission: Boolean = false,
    val interfaceCount: Int = 0
)

@Serializable
data class UsbOtgBridgeStatus(
    val running: Boolean = false,
    val host: String = "127.0.0.1",
    val port: Int = 0,
    val tokenPreview: String = "",
    val attachedDevices: List<UsbOtgDeviceInfo> = emptyList(),
    val lastError: String? = null
)

/**
 * Loopback-only (`127.0.0.1`) USB-C OTG Bridge Server wrapping Android's [UsbManager].
 * - Binds strictly to `127.0.0.1` (default port `45159` with automatic ephemeral fallback)
 * - Enforces a per-session cryptographically random Bearer token on every HTTP request
 * - Exposes `GET /health`, `GET /devices`, `POST /devices/permission`, and Bulk IN/OUT transfer
 *   so local CLI tools and agents can inspect and talk to rootless USB-C OTG ADB, Fastboot,
 *   and USB-Serial UART devices.
 */
class UsbOtgBridgeServer(
    private val context: Context?,
    private val preferredPort: Int = DEFAULT_PORT
) {
    private val json = Json { prettyPrint = false; encodeDefaults = true }
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()

    @Volatile
    var bearerToken: String = generateSessionToken()
        private set

    private val _status = MutableStateFlow(UsbOtgBridgeStatus())
    val status: StateFlow<UsbOtgBridgeStatus> = _status.asStateFlow()

    fun listAttachedDevices(): List<UsbOtgDeviceInfo> {
        val ctx = context ?: return emptyList()
        val usbManager = runCatching { ctx.getSystemService(Context.USB_SERVICE) as? UsbManager }.getOrNull()
            ?: return emptyList()
        val list = usbManager.deviceList?.values.orEmpty().map { dev ->
            UsbOtgDeviceInfo(
                deviceName = dev.deviceName,
                vendorId = dev.vendorId,
                productId = dev.productId,
                deviceClass = dev.deviceClass,
                manufacturerName = runCatching { dev.manufacturerName.orEmpty() }.getOrDefault(""),
                productName = runCatching { dev.productName.orEmpty() }.getOrDefault(""),
                protocolHint = classifyProtocol(dev),
                hasPermission = runCatching { usbManager.hasPermission(dev) }.getOrDefault(false),
                interfaceCount = dev.interfaceCount
            )
        }.sortedBy { it.deviceName }
        _status.value = _status.value.copy(attachedDevices = list)
        return list
    }

    fun requestPermissionForDevice(deviceName: String): Boolean {
        val ctx = context ?: return false
        val usbManager = runCatching { ctx.getSystemService(Context.USB_SERVICE) as? UsbManager }.getOrNull()
            ?: return false
        val device = usbManager.deviceList?.values?.firstOrNull { it.deviceName == deviceName } ?: return false
        if (usbManager.hasPermission(device)) return true
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        val pi = PendingIntent.getBroadcast(
            ctx,
            device.deviceId,
            Intent(ACTION_USB_PERMISSION).setPackage(ctx.packageName),
            flags
        )
        usbManager.requestPermission(device, pi)
        return true
    }

    fun start(): Result<UsbOtgBridgeStatus> = runCatching {
        if (running.get()) {
            return@runCatching _status.value.copy(attachedDevices = listAttachedDevices())
        }
        bearerToken = generateSessionToken()
        val loopback = InetAddress.getByName("127.0.0.1")
        val socket = runCatching { ServerSocket(preferredPort, 16, loopback) }
            .getOrElse { ServerSocket(0, 16, loopback) }
        serverSocket = socket
        running.set(true)
        val st = UsbOtgBridgeStatus(
            running = true,
            host = "127.0.0.1",
            port = socket.localPort,
            tokenPreview = "${bearerToken.take(6)}...${bearerToken.takeLast(4)}",
            attachedDevices = listAttachedDevices(),
            lastError = null
        )
        _status.value = st

        executor.execute {
            while (running.get()) {
                val client = try {
                    socket.accept()
                } catch (_: Exception) {
                    break
                }
                executor.execute { handleClient(client) }
            }
        }
        st
    }.onFailure { err ->
        _status.value = _status.value.copy(running = false, lastError = err.message)
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        _status.value = _status.value.copy(
            running = false,
            port = 0,
            attachedDevices = listAttachedDevices()
        )
    }

    private fun handleClient(socket: Socket) {
        socket.use { client ->
            client.soTimeout = 5_000
            val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.UTF_8))
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) {
                writeResponse(client, 400, """{"error":"malformed_request"}""")
                return
            }
            val method = parts[0].uppercase()
            val path = parts[1].substringBefore('?')
            var authHeader: String? = null
            var contentLength = 0
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val key = line.substring(0, colon).trim().lowercase()
                    val value = line.substring(colon + 1).trim()
                    if (key == "authorization") authHeader = value
                    if (key == "content-length") contentLength = value.toIntOrNull()?.coerceIn(0, 65_536) ?: 0
                }
            }
            if (authHeader != "Bearer $bearerToken") {
                writeResponse(client, 401, """{"error":"unauthorized"}""")
                return
            }
            val body = if (contentLength > 0) {
                val buf = CharArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val n = reader.read(buf, read, contentLength - read)
                    if (n <= 0) break
                    read += n
                }
                String(buf, 0, read)
            } else ""

            when {
                method == "GET" && path == "/health" -> {
                    val payload = buildJsonObject {
                        put("ok", true)
                        put("host", "127.0.0.1")
                        put("port", serverSocket?.localPort ?: 0)
                        put("deviceCount", listAttachedDevices().size)
                    }
                    writeResponse(client, 200, payload.toString())
                }
                method == "GET" && path == "/devices" -> {
                    val devices = listAttachedDevices()
                    writeResponse(client, 200, json.encodeToString(devices))
                }
                method == "POST" && path == "/devices/permission" -> {
                    val name = body.trim().removeSurrounding("\"")
                    val ok = if (name.isNotBlank()) requestPermissionForDevice(name) else false
                    writeResponse(client, if (ok) 200 else 404, """{"requested":$ok}""")
                }
                method == "POST" && path == "/devices/transfer" -> {
                    val reply = handleBulkTransfer(body)
                    writeResponse(client, reply.first, reply.second)
                }
                else -> writeResponse(client, 404, """{"error":"not_found"}""")
            }
        }
    }

    private fun handleBulkTransfer(rawBody: String): Pair<Int, String> {
        val ctx = context ?: return 503 to """{"error":"usb_unavailable"}"""
        val usbManager = runCatching { ctx.getSystemService(Context.USB_SERVICE) as? UsbManager }.getOrNull()
            ?: return 503 to """{"error":"usb_unavailable"}"""
        val obj = runCatching { json.parseToJsonElement(rawBody) as? JsonObject }.getOrNull()
            ?: return 400 to """{"error":"invalid_json"}"""
        val deviceName = obj["deviceName"]?.toString()?.trim('"').orEmpty()
        val payloadB64 = obj["payloadBase64"]?.toString()?.trim('"').orEmpty()
        val dev = usbManager.deviceList?.values?.firstOrNull { it.deviceName == deviceName }
            ?: return 404 to """{"error":"device_not_found"}"""
        if (!usbManager.hasPermission(dev)) {
            return 403 to """{"error":"permission_required"}"""
        }
        if (dev.interfaceCount <= 0) return 400 to """{"error":"no_usb_interface"}"""
        val intf = dev.getInterface(0)
        var outEp = (0 until intf.endpointCount).map { intf.getEndpoint(it) }
            .firstOrNull { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_OUT }
        var inEp = (0 until intf.endpointCount).map { intf.getEndpoint(it) }
            .firstOrNull { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_IN }
        val conn = usbManager.openDevice(dev) ?: return 500 to """{"error":"open_failed"}"""
        return try {
            conn.claimInterface(intf, true)
            var sent = 0
            if (payloadB64.isNotEmpty() && outEp != null) {
                val outBytes = Base64.getDecoder().decode(payloadB64)
                sent = conn.bulkTransfer(outEp, outBytes, outBytes.size, 2_000)
            }
            var recvB64 = ""
            if (inEp != null) {
                val buf = ByteArray(4096)
                val n = conn.bulkTransfer(inEp, buf, buf.size, 1_500)
                if (n > 0) recvB64 = Base64.getEncoder().encodeToString(buf.copyOf(n))
            }
            200 to """{"sentBytes":$sent,"receivedBase64":"$recvB64"}"""
        } finally {
            runCatching { conn.releaseInterface(intf) }
            runCatching { conn.close() }
        }
    }

    private fun writeResponse(client: Socket, statusCode: Int, jsonBody: String) {
        val reason = when (statusCode) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            503 -> "Service Unavailable"
            else -> "Error"
        }
        val bodyBytes = jsonBody.toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 $statusCode $reason\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bodyBytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        runCatching {
            val out = client.getOutputStream()
            out.write(header.toByteArray(Charsets.US_ASCII))
            out.write(bodyBytes)
            out.flush()
        }
    }

    companion object {
        const val DEFAULT_PORT = 45159
        const val ACTION_USB_PERMISSION = "com.localagent.app.USB_OTG_PERMISSION"

        private val UART_VENDOR_IDS = setOf(
            0x0403, // FTDI
            0x10C4, // Silicon Labs CP210x
            0x1A86, // QinHeng CH340/CH341
            0x067B, // Prolific PL2303
            0x2341  // Arduino
        )

        fun generateSessionToken(): String {
            val bytes = ByteArray(24)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        fun classifyProtocol(device: UsbDevice): String {
            for (i in 0 until device.interfaceCount) {
                val intf = device.getInterface(i)
                if (intf.interfaceClass == 0xFF && intf.interfaceSubclass == 0x42 && intf.interfaceProtocol == 0x01) {
                    return "ADB"
                }
                if (intf.interfaceClass == 0xFF && intf.interfaceSubclass == 0x42 && intf.interfaceProtocol == 0x03) {
                    return "Fastboot"
                }
                if (intf.interfaceClass == UsbConstants.USB_CLASS_COMM || intf.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA) {
                    return "USB-Serial (CDC)"
                }
            }
            if (device.vendorId in UART_VENDOR_IDS) return "USB-Serial (UART)"
            return "USB (class 0x${device.deviceClass.toString(16)})"
        }
    }
}

fun createUsbOtgTools(bridge: UsbOtgBridgeServer): List<AgentTool> = listOf(
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "usb_otg_list_devices",
            description = "List attached USB-C OTG devices (ADB, Fastboot, UART/Serial) and inspect the local loopback bridge server status.",
            category = ToolCategory.ANDROID,
            riskLevel = ToolRiskLevel.READ_ONLY,
            parametersSchemaJson = """{"type":"object","properties":{}}"""
        )

        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val devices = bridge.listAttachedDevices()
            val st = bridge.status.value
            val summary = buildString {
                appendLine("bridgeRunning=${st.running} endpoint=http://${st.host}:${st.port}")
                if (devices.isEmpty()) {
                    appendLine("No USB-C OTG devices currently attached.")
                } else {
                    devices.forEach { d ->
                        appendLine(
                            "- ${d.deviceName}: ${d.protocolHint} " +
                                "(VID=0x${d.vendorId.toString(16)} PID=0x${d.productId.toString(16)}) " +
                                "${d.manufacturerName} ${d.productName} permission=${d.hasPermission}"
                        )
                    }
                }
            }.trim()
            return ToolResult(success = true, output = summary)
        }
    }
)

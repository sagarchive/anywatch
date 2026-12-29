package com.openaudiohub.app.apple

import android.content.Context
import android.net.Uri
import android.nfc.cardemulation.HostApduService
import android.os.Bundle
import android.provider.OpenableColumns
import com.openaudiohub.app.drivers.NativeProtocolBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Shared in-process state bridging `LocalAirDropServer` and `NdefHostApduService`
 * so the NFC Type 4 NDEF Tag immediately serves the active local Wi-Fi Drop URL
 * when an iPhone taps the back of the Android phone.
 */
object NfcTapDropBus {
    @Volatile var enabled: Boolean = false
    @Volatile var activeUrl: String = ""
    @Volatile var ndefFileBytes: ByteArray = ByteArray(0)
    val tapCount = AtomicInteger(0)
    var onTapRead: ((Int) -> Unit)? = null

    fun setActiveSessionUrl(url: String, enableNfc: Boolean) {
        activeUrl = url
        enabled = enableNfc && url.isNotBlank()
        ndefFileBytes = if (url.isNotBlank()) {
            NativeProtocolBridge.buildNdefUriFileBytes(url) ?: ByteArray(0)
        } else {
            ByteArray(0)
        }
    }
}

/**
 * Stock Android unprivileged `HostApduService` (`category="other"`, AID `D2760000850101`).
 * Runs the pure-Rust NFC Forum Type 4 Tag ISO-DEP APDU state machine (`crates/audio-driver-core/src/nfc_ndef.rs`).
 *
 * Stock iPhone XS+ natively background-reads Type 4 NDEF URI tags and pops an iOS banner
 * that opens Safari straight into `LocalAirDropServer` — zero app needed on iPhone!
 */
class NdefHostApduService : HostApduService() {
    private var selectedFile: Int = 0

    override fun processCommandApdu(commandApdu: ByteArray?, extras: Bundle?): ByteArray {
        if (commandApdu == null || !NfcTapDropBus.enabled || NfcTapDropBus.ndefFileBytes.isEmpty()) {
            return byteArrayOf(0x6A, 0x82.toByte()) // File not found when Tap-Drop is off
        }
        val (nextFile, response) = NativeProtocolBridge.processNfcType4Apdu(
            selectedFile,
            NfcTapDropBus.ndefFileBytes,
            commandApdu
        )
        // Count completed NDEF body reads (INS=0xB0 on selected file 2)
        if (selectedFile == 2 && commandApdu.size >= 2 && commandApdu[1] == 0xB0.toByte() && commandApdu.getOrNull(3) != 0x00.toByte()) {
            val count = NfcTapDropBus.tapCount.incrementAndGet()
            NfcTapDropBus.onTapRead?.invoke(count)
        }
        selectedFile = nextFile
        return response
    }

    override fun onDeactivated(reason: Int) {
        selectedFile = 0
    }
}

/**
 * Pure-Kotlin, zero-dependency local Wi-Fi / Hotspot HTTP/1.1 "AirDrop / NameDrop" server.
 * Serves a mobile-optimized Safari web app on the local LAN/Hotspot IP with an ephemeral
 * 64-bit random token so an iPhone / iPad / Mac can:
 * - Download shared files from Android at full Wi-Fi speed
 * - Upload photos/videos/files from iPhone Safari directly into Android
 * - Sync clipboard text bidirectionally
 * - Download an Android vCard ("NameDrop" contact card)
 * with ZERO app installed on the Apple device, ZERO root, ZERO ADB, and ZERO cables.
 */
class LocalAirDropServer(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val running = AtomicBoolean(false)

    private val dropDir = File(context.cacheDir, "airdrop_local").apply { mkdirs() }
    private val sharedFiles = CopyOnWriteArrayList<DroppedFileEntry>()

    @Volatile var sessionToken: String = ""
        private set
    @Volatile var sessionUrl: String = ""
        private set
    @Volatile var sharedClipboardText: String = ""
        private set

    private var onFilesUpdated: ((List<DroppedFileEntry>) -> Unit)? = null
    private var onClipboardReceived: ((String) -> Unit)? = null
    private var onLog: ((String, String, String, String) -> Unit)? = null

    fun setListeners(
        onFiles: (List<DroppedFileEntry>) -> Unit,
        onClip: (String) -> Unit,
        onPacketLog: (String, String, String, String) -> Unit
    ) {
        onFilesUpdated = onFiles
        onClipboardReceived = onClip
        onLog = onPacketLog
    }

    fun start(enableNfc: Boolean = true): Pair<Boolean, String> {
        if (running.get()) return true to sessionUrl
        val ip = detectLocalLanIpv4()
        val tokenBytes = ByteArray(8).also { SecureRandom().nextBytes(it) }
        val token = tokenBytes.joinToString("") { "%02x".format(it) }

        return try {
            val ss = ServerSocket(0) // Ephemeral free port (no root needed)
            serverSocket = ss
            sessionToken = token
            val port = ss.localPort
            sessionUrl = "http://$ip:$port/d/$token"
            running.set(true)

            NfcTapDropBus.setActiveSessionUrl(sessionUrl, enableNfc)
            onLog?.invoke("INFO", "TAP_DROP", "Local AirDrop HTTP live at $sessionUrl (NFC HCE=$enableNfc)", "")

            acceptJob = scope.launch {
                while (isActive && running.get()) {
                    val client = try {
                        ss.accept()
                    } catch (_: Exception) {
                        break
                    }
                    launch { handleClient(client) }
                }
            }
            true to sessionUrl
        } catch (e: Exception) {
            false to "Failed to start local Drop server: ${e.message}"
        }
    }

    fun stop() {
        running.set(false)
        NfcTapDropBus.setActiveSessionUrl("", false)
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        onLog?.invoke("INFO", "TAP_DROP", "Local AirDrop server stopped", "")
    }

    fun setNfcEnabled(enabled: Boolean) {
        NfcTapDropBus.setActiveSessionUrl(sessionUrl, enabled && running.get())
    }

    fun updateSharedClipboard(text: String) {
        sharedClipboardText = text
    }

    fun addOutboundFileFromUri(uri: Uri): DroppedFileEntry? {
        return try {
            val cr = context.contentResolver
            var displayName = "shared_${System.currentTimeMillis()}.bin"
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getString(0)
                    if (!n.isNullOrBlank()) displayName = n
                }
            }
            val safeName = displayName.replace(Regex("""[^A-Za-z0-9._ -]"""), "_")
            val id = "%08x".format(SecureRandom().nextInt())
            val outFile = File(dropDir, "${id}_$safeName")
            cr.openInputStream(uri)?.use { input ->
                outFile.outputStream().use { output -> input.copyTo(output) }
            } ?: return null

            val entry = DroppedFileEntry(
                id = id,
                name = safeName,
                sizeBytes = outFile.length(),
                direction = "OUTBOUND",
                localPath = outFile.absolutePath,
                timestampMs = System.currentTimeMillis()
            )
            sharedFiles.add(0, entry)
            onFilesUpdated?.invoke(sharedFiles.toList())
            onLog?.invoke("INFO", "TAP_DROP", "Staged '$safeName' (${outFile.length()} B) for iPhone Safari download", "")
            entry
        } catch (e: Exception) {
            onLog?.invoke("WARN", "TAP_DROP", "Failed to stage file: ${e.message}", "")
            null
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 15_000
            val input = BufferedInputStream(s.getInputStream())
            val output = s.getOutputStream()

            val headerBytes = readUntilHeaderEnd(input) ?: return
            val headerStr = String(headerBytes, Charsets.UTF_8)
            val lines = headerStr.split("\r\n")
            if (lines.isEmpty()) return
            val reqParts = lines[0].split(" ")
            if (reqParts.size < 2) return
            val method = reqParts[0].uppercase()
            val fullPath = reqParts[1]
            val pathOnly = fullPath.substringBefore("?")
            val query = fullPath.substringAfter("?", "")

            val headers = mutableMapOf<String, String>()
            for (i in 1 until lines.size) {
                val idx = lines[i].indexOf(':')
                if (idx > 0) {
                    headers[lines[i].substring(0, idx).trim().lowercase()] = lines[i].substring(idx + 1).trim()
                }
            }
            val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 64 * 1024 * 1024) ?: 0

            val prefix = "/d/$sessionToken"
            if (!pathOnly.startsWith(prefix)) {
                sendText(output, 403, "text/plain", "OpenAudioHub Drop: Invalid or expired session token.")
                return
            }
            val subPath = pathOnly.removePrefix(prefix)

            when {
                method == "GET" && (subPath.isEmpty() || subPath == "/") -> {
                    sendText(output, 200, "text/html; charset=utf-8", renderSafariDropHtml(prefix))
                }
                method == "GET" && subPath == "/vcard" -> {
                    val vcard = "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:OpenAudioHub Android\r\nNOTE:Shared via OpenAudioHub Zero-App Tap Drop\r\nEND:VCARD\r\n"
                    sendBytes(
                        output,
                        200,
                        "text/vcard; charset=utf-8",
                        vcard.toByteArray(Charsets.UTF_8),
                        "attachment; filename=\"OpenAudioHub_Contact.vcf\""
                    )
                }
                method == "GET" && subPath.startsWith("/file/") -> {
                    val id = subPath.removePrefix("/file/")
                    val entry = sharedFiles.firstOrNull { it.id == id }
                    val f = entry?.let { File(it.localPath) }
                    if (entry == null || f == null || !f.exists()) {
                        sendText(output, 404, "text/plain", "File not found")
                    } else {
                        sendFile(output, f, entry.name)
                    }
                }
                method == "POST" && subPath == "/clip" -> {
                    val body = readExact(input, contentLength)
                    val text = String(body, Charsets.UTF_8)
                    sharedClipboardText = text
                    onClipboardReceived?.invoke(text)
                    onLog?.invoke("RX", "TAP_DROP", "Received clipboard from Apple Safari (${text.length} chars)", "")
                    sendText(output, 200, "text/plain", "OK")
                }
                method == "POST" && subPath == "/upload" -> {
                    val rawName = query.substringAfter("name=", "iphone_drop_${System.currentTimeMillis()}.bin")
                        .substringBefore("&")
                    val decodedName = runCatching { URLDecoder.decode(rawName, "UTF-8") }.getOrDefault(rawName)
                    val safeName = decodedName.replace(Regex("""[^A-Za-z0-9._ -]"""), "_").ifBlank { "drop.bin" }
                    val id = "%08x".format(SecureRandom().nextInt())
                    val dest = File(dropDir, "${id}_$safeName")
                    dest.outputStream().use { fos ->
                        var remaining = contentLength
                        val buf = ByteArray(16384)
                        while (remaining > 0) {
                            val r = input.read(buf, 0, minOf(buf.size, remaining))
                            if (r <= 0) break
                            fos.write(buf, 0, r)
                            remaining -= r
                        }
                    }
                    val entry = DroppedFileEntry(
                        id = id,
                        name = safeName,
                        sizeBytes = dest.length(),
                        direction = "INBOUND",
                        localPath = dest.absolutePath,
                        timestampMs = System.currentTimeMillis()
                    )
                    sharedFiles.add(0, entry)
                    onFilesUpdated?.invoke(sharedFiles.toList())
                    onLog?.invoke("RX", "TAP_DROP", "Received '$safeName' (${dest.length()} B) from Apple Safari", "")
                    sendText(output, 200, "text/plain", "Uploaded $safeName")
                }
                else -> sendText(output, 404, "text/plain", "Not Found")
            }
        }
    }

    private fun renderSafariDropHtml(prefix: String): String {
        val escClip = sharedClipboardText
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
        val fileRows = sharedFiles.joinToString("") { f ->
            val kb = (f.sizeBytes / 1024).coerceAtLeast(1)
            val badge = if (f.direction == "OUTBOUND") "Android" else "iPhone"
            "<div class='row'><div><b>${f.name}</b><br><small>$badge • ${kb} KB</small></div>" +
                "<a class='btn' href='$prefix/file/${f.id}'>Save</a></div>"
        }.ifBlank { "<p class='muted'>No files staged yet. Drop a photo/file below or pick files on Android.</p>" }

        return """
<!doctype html>
<html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>OpenAudioHub Local Drop</title>
<style>
body{background:#0F1419;color:#E6EDF3;font-family:-apple-system,system-ui,sans-serif;margin:0;padding:16px}
.card{background:#1A212B;border-radius:14px;padding:16px;margin-bottom:14px;border:1px solid #2A3441}
h1{font-size:20px;margin:0 0 4px;color:#38BDF8}h2{font-size:15px;margin:0 0 10px}
textarea{width:100%;box-sizing:border-box;background:#0F1419;color:#E6EDF3;border:1px solid #334155;border-radius:10px;padding:10px;font-size:14px}
.btn{display:inline-block;background:#38BDF8;color:#081018;font-weight:700;padding:10px 14px;border-radius:10px;text-decoration:none;border:0;font-size:14px;cursor:pointer}
.btn2{background:#818CF8;color:#0B0F1A}
.row{display:flex;justify-content:space-between;align-items:center;padding:8px 0;border-bottom:1px solid #26303D;gap:10px}
.muted{color:#94A3B8;font-size:13px}
</style></head><body>
<div class="card"><h1>OpenAudioHub Local Drop</h1>
<div class="muted">Zero-App Local Wi-Fi Transfer • Android ↔ iPhone Safari • Offline LAN Only</div></div>
<div class="card"><h2>1. Send File / Photo from iPhone → Android</h2>
<input id="f" type="file" multiple style="margin-bottom:10px;width:100%"><br>
<button class="btn" onclick="uploadFiles()">Send to Android</button>
<span id="ust" class="muted" style="margin-left:8px"></span></div>
<div class="card"><h2>2. Shared Clipboard (Instant Sync)</h2>
<textarea id="clip" rows="3">$escClip</textarea><br><br>
<button class="btn" onclick="copyClip()">Copy to iPhone</button>
<button class="btn btn2" onclick="sendClip()">Push to Android</button>
<span id="cst" class="muted" style="margin-left:8px"></span></div>
<div class="card"><h2>3. Download Files & Contact Card</h2>
$fileRows
<div style="margin-top:12px"><a class="btn btn2" href="$prefix/vcard">Save Android Contact (NameDrop vCard)</a></div></div>
<script>
async function uploadFiles(){
  const inp=document.getElementById('f'), st=document.getElementById('ust');
  if(!inp.files.length){st.textContent='Pick a file first';return;}
  for(const file of inp.files){
    st.textContent='Sending '+file.name+'...';
    await fetch('$prefix/upload?name='+encodeURIComponent(file.name),{method:'POST',body:file});
  }
  st.textContent='Done!'; location.reload();
}
function copyClip(){
  navigator.clipboard?.writeText(document.getElementById('clip').value);
  document.getElementById('cst').textContent='Copied!';
}
async function sendClip(){
  await fetch('$prefix/clip',{method:'POST',body:document.getElementById('clip').value});
  document.getElementById('cst').textContent='Sent to Android!';
}
</script></body></html>
        """.trimIndent()
    }

    private fun readUntilHeaderEnd(input: BufferedInputStream): ByteArray? {
        val baos = ByteArrayOutputStream()
        var state = 0
        while (baos.size() < 16384) {
            val b = input.read()
            if (b == -1) return null
            baos.write(b)
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> return baos.toByteArray()
                else -> 0
            }
        }
        return null
    }

    private fun readExact(input: BufferedInputStream, len: Int): ByteArray {
        val buf = ByteArray(len)
        var off = 0
        while (off < len) {
            val r = input.read(buf, off, len - off)
            if (r <= 0) break
            off += r
        }
        return if (off == len) buf else buf.copyOf(off)
    }

    private fun sendText(out: OutputStream, status: Int, mime: String, body: String) {
        sendBytes(out, status, mime, body.toByteArray(Charsets.UTF_8), null)
    }

    private fun sendBytes(out: OutputStream, status: Int, mime: String, data: ByteArray, disposition: String?) {
        val statusText = when (status) {
            200 -> "OK"
            403 -> "Forbidden"
            else -> "Not Found"
        }
        val hdr = buildString {
            append("HTTP/1.1 $status $statusText\r\n")
            append("Content-Type: $mime\r\n")
            append("Content-Length: ${data.size}\r\n")
            if (disposition != null) append("Content-Disposition: $disposition\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(hdr.toByteArray(Charsets.US_ASCII))
        out.write(data)
        out.flush()
    }

    private fun sendFile(out: OutputStream, file: File, downloadName: String) {
        val hdr = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: application/octet-stream\r\n")
            append("Content-Length: ${file.length()}\r\n")
            append("Content-Disposition: attachment; filename=\"$downloadName\"\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(hdr.toByteArray(Charsets.US_ASCII))
        file.inputStream().use { it.copyTo(out) }
        out.flush()
    }

    private fun detectLocalLanIpv4(): String {
        return runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            // Prefer wlan / ap / tether interfaces over cellular rmnet
            val sorted = ifaces.sortedByDescending {
                val n = it.name.lowercase()
                when {
                    n.startsWith("wlan") || n.startsWith("ap") -> 3
                    n.startsWith("swlan") || n.startsWith("rndis") -> 2
                    else -> 1
                }
            }
            for (ni in sorted) {
                if (!ni.isUp || ni.isLoopback) continue
                for (addr in ni.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        return@runCatching addr.hostAddress ?: continue
                    }
                }
            }
            "192.168.43.1"
        }.getOrDefault("192.168.43.1")
    }
}

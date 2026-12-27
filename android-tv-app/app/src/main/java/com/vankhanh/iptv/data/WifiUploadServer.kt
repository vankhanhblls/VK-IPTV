package com.vankhanh.iptv.data

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * May chu HTTP sieu nhe chay ngay tren Android TV (cong 8765) de gui tep .txt/.m3u
 * hoac dan danh sach kenh tu dien thoai sang TV qua cung Wi-Fi.
 */
class WifiUploadServer(
    private val onPlaylistReceived: (rawText: String) -> Unit
) {
    private var serverSocket: ServerSocket? = null
    private val running = AtomicBoolean(false)
    private val executor = Executors.newCachedThreadPool()

    fun start(): String? {
        if (running.get()) return buildAddress()
        return runCatching {
            val ss = try {
                ServerSocket(8765)
            } catch (_: Exception) {
                ServerSocket(0)
            }
            serverSocket = ss
            running.set(true)
            executor.execute { acceptLoop(ss) }
            buildAddress()
        }.getOrNull()
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private fun buildAddress(): String {
        val port = serverSocket?.localPort ?: 8765
        val ip = findLocalIpv4() ?: "127.0.0.1"
        return "http://$ip:$port"
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running.get() && !ss.isClosed) {
            val client = runCatching { ss.accept() }.getOrNull() ?: break
            executor.execute { handleClient(client) }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 10_000
            val input = BufferedInputStream(s.getInputStream())
            val headerBytes = ByteArrayOutputStream()
            var prev3 = 0
            var prev2 = 0
            var prev1 = 0
            while (headerBytes.size() < 16384) {
                val b = input.read()
                if (b == -1) break
                headerBytes.write(b)
                if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) {
                    break
                }
                prev3 = prev2
                prev2 = prev1
                prev1 = b
            }

            val headerText = headerBytes.toString("UTF-8")
            val firstLine = headerText.lineSequence().firstOrNull().orEmpty()
            val parts = firstLine.split(" ")
            val method = parts.getOrNull(0).orEmpty()
            val path = parts.getOrNull(1).orEmpty()

            if (method == "POST" && path.startsWith("/upload")) {
                var contentLength = 0
                headerText.lineSequence().forEach { line ->
                    if (line.lowercase().startsWith("content-length:")) {
                        contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                    }
                }
                val safeLen = contentLength.coerceIn(0, 5 * 1024 * 1024)
                val bodyBuf = ByteArray(safeLen)
                var readTotal = 0
                while (readTotal < safeLen) {
                    val n = input.read(bodyBuf, readTotal, safeLen - readTotal)
                    if (n <= 0) break
                    readTotal += n
                }
                val rawBody = String(bodyBuf, 0, readTotal, Charsets.UTF_8)
                val extracted = if (rawBody.startsWith("content=")) {
                    runCatching { URLDecoder.decode(rawBody.removePrefix("content="), "UTF-8") }
                        .getOrDefault(rawBody)
                } else {
                    rawBody
                }.trim()

                if (extracted.isNotEmpty()) {
                    onPlaylistReceived(extracted)
                    sendResponse(s, 200, "text/plain; charset=utf-8", "OK")
                } else {
                    sendResponse(s, 400, "text/plain; charset=utf-8", "Nội dung trống")
                }
            } else {
                sendResponse(s, 200, "text/html; charset=utf-8", UPLOAD_PAGE_HTML)
            }
        }
    }

    private fun sendResponse(socket: Socket, code: Int, contentType: String, body: String) {
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val statusText = if (code == 200) "OK" else "Bad Request"
        val headers = buildString {
            append("HTTP/1.1 $code $statusText\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        val out = socket.getOutputStream()
        out.write(headers.toByteArray(Charsets.UTF_8))
        out.write(bodyBytes)
        out.flush()
    }

    private fun findLocalIpv4(): String? {
        return runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return addr.hostAddress
                    }
                }
            }
            null
        }.getOrNull()
    }

    companion object {
        private val UPLOAD_PAGE_HTML = """
            <!DOCTYPE html>
            <html lang="vi">
            <head>
              <meta charset="UTF-8">
              <meta name="viewport" content="width=device-width,initial-scale=1">
              <title>Gửi danh sách kênh lên Xem TV</title>
              <style>
                body{margin:0;padding:20px;background:#11141B;color:#F4F6FA;font-family:system-ui,sans-serif}
                .card{max-width:520px;margin:0 auto;background:#181C24;border:1px solid #31394A;border-radius:12px;padding:18px}
                h2{margin:0 0 6px;font-size:18px}
                p{margin:0 0 14px;color:#A3AFC2;font-size:13px}
                input[type=file],textarea{width:100%;box-sizing:border-box;background:#232936;color:#F4F6FA;border:1px solid #31394A;border-radius:8px;padding:10px;font-size:13px}
                textarea{min-height:180px;margin-top:10px;font-family:monospace}
                button{margin-top:12px;width:100%;height:44px;border:none;border-radius:8px;background:#0EA5E9;color:#fff;font-size:15px;font-weight:600;cursor:pointer}
                #msg{margin-top:10px;font-size:13px;color:#34A853}
              </style>
            </head>
            <body>
              <div class="card">
                <h2>Xem TV — Gửi danh sách lên TV</h2>
                <p>Chọn tệp <b>.txt / .m3u / .m3u8</b> trên điện thoại hoặc dán trực tiếp danh sách kênh rồi bấm Gửi.</p>
                <input type="file" id="fileInput" accept=".txt,.m3u,.m3u8">
                <textarea id="txt" placeholder="Dán danh sách M3U, file TXT (Tên,URL) hoặc link + key..."></textarea>
                <button id="sendBtn" type="button">Gửi danh sách sang TV ngay</button>
                <div id="msg"></div>
              </div>
              <script>
                const fileInput=document.getElementById('fileInput');
                const txt=document.getElementById('txt');
                const msg=document.getElementById('msg');
                fileInput.addEventListener('change',async()=>{
                  const f=fileInput.files[0];
                  if(f){txt.value=await f.text();msg.textContent='Đã đọc tệp: '+f.name;}
                });
                document.getElementById('sendBtn').addEventListener('click',async()=>{
                  const val=txt.value.trim();
                  if(!val){msg.style.color='#E5484D';msg.textContent='Vui lòng chọn tệp hoặc dán danh sách.';return;}
                  msg.style.color='#A3AFC2';msg.textContent='Đang gửi lên TV...';
                  const r=await fetch('/upload',{method:'POST',headers:{'Content-Type':'text/plain;charset=utf-8'},body:val});
                  if(r.ok){msg.style.color='#34A853';msg.textContent='Đã gửi thành công! Hãy xem trên màn hình TV.';}
                  else{msg.style.color='#E5484D';msg.textContent='Gửi thất bại, vui lòng thử lại.';}
                });
              </script>
            </body>
            </html>
        """.trimIndent()
    }
}

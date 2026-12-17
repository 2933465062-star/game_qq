package com.ballbattle.game

import android.util.Base64
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 轻量 WebSocket 客户端：只用 Android 内置 API，不引入 OkHttp。
 * 支持 ws:// 文本帧、客户端掩码、服务器 ping/pong、关闭帧。
 */
class NetworkClient(
    private val url: String,
    private val onOpen: () -> Unit,
    private val onMessage: (String) -> Unit,
    private val onStatus: (String) -> Unit
) {
    @Volatile
    var connected: Boolean = false
        private set

    private val running = AtomicBoolean(true)
    private val epoch = AtomicInteger(0)
    private val sendLock = Any()
    private var socket: Socket? = null
    private var host = "localhost"
    private var port = 8787
    private var path = "/"

    fun connect() {
        running.set(true)
        val myEpoch = epoch.incrementAndGet()
        Thread {
            try {
                parseUrl()
                val s = Socket()
                socket = s
                s.tcpNoDelay = true
                s.connect(InetSocketAddress(host, port), 5000)
                handshake(s)
                connected = true
                if (epoch.get() == myEpoch) onStatus("已连接")
                onOpen()

                val input = s.getInputStream()
                val pending = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (running.get() && epoch.get() == myEpoch) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    pending.write(buffer, 0, n)
                    drainFrames(pending)
                }
            } catch (e: Exception) {
                if (epoch.get() == myEpoch) onStatus("连接失败: ${e.message ?: "未知错误"}")
            } finally {
                connected = false
                try { socket?.close() } catch (_: Exception) {}
                if (epoch.get() == myEpoch) onStatus("已断开")
            }
        }.start()
    }

    fun send(text: String) {
        if (!connected) return
        sendFrame(0x1, text.toByteArray(Charsets.UTF_8))
    }

    fun close() {
        epoch.incrementAndGet()
        running.set(false)
        connected = false
        try { socket?.close() } catch (_: Exception) {}
    }

    private fun parseUrl() {
        var s = url.trim()
        if (s.startsWith("ws://")) s = s.removePrefix("ws://")
        else if (s.startsWith("wss://")) throw IllegalArgumentException("暂不支持 wss，请使用 ws://")
        if (s.isEmpty()) throw IllegalArgumentException("地址不能为空")

        val slash = s.indexOf('/')
        val authority = if (slash >= 0) s.substring(0, slash) else s
        path = if (slash >= 0) s.substring(slash) else "/"
        if (authority.isEmpty()) throw IllegalArgumentException("缺少主机地址")

        val at = authority.lastIndexOf('@')
        val clean = if (at >= 0) authority.substring(at + 1) else authority
        val colon = clean.lastIndexOf(':')
        if (colon > 0) {
            host = clean.substring(0, colon)
            port = clean.substring(colon + 1).toIntOrNull()
                ?: throw IllegalArgumentException("端口无效")
        } else {
            host = clean
            port = 80
        }
    }

    private fun handshake(socket: Socket) {
        val keyBytes = ByteArray(16)
        SecureRandom().nextBytes(keyBytes)
        val key = Base64.encodeToString(keyBytes, Base64.NO_WRAP)
        val request =
            "GET $path HTTP/1.1\r\n" +
            "Host: $host:$port\r\n" +
            "Upgrade: websocket\r\n" +
            "Connection: Upgrade\r\n" +
            "Sec-WebSocket-Key: $key\r\n" +
            "Sec-WebSocket-Version: 13\r\n" +
            "\r\n"
        val out = socket.getOutputStream()
        out.write(request.toByteArray(Charsets.UTF_8))
        out.flush()

        val input = socket.getInputStream()
        val header = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b < 0) throw IllegalStateException("握手被中断")
            header.write(b)
            if (prev == '\r'.code && b == '\n'.code && header.size() >= 4) {
                val arr = header.toByteArray()
                val tail = String(arr, arr.size - 4, 4, Charsets.ISO_8859_1)
                if (tail == "\r\n\r\n") break
            }
            prev = b
        }
        val text = String(header.toByteArray(), Charsets.ISO_8859_1)
        val first = text.lineSequence().firstOrNull() ?: ""
        val code = first.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
        if (code != 101) throw IllegalStateException("握手失败 HTTP $code")
    }

    private fun drainFrames(pending: ByteArrayOutputStream) {
        var bytes = pending.toByteArray()
        var cursor = 0
        while (bytes.size - cursor >= 2) {
            val b0 = bytes[cursor].toInt() and 0xff
            val b1 = bytes[cursor + 1].toInt() and 0xff
            val fin = (b0 and 0x80) != 0
            val opcode = b0 and 0x0f
            var len = b1 and 0x7f
            var off = cursor + 2

            if (len == 126) {
                if (bytes.size - off < 2) return
                len = ((bytes[off].toInt() and 0xff) shl 8) or (bytes[off + 1].toInt() and 0xff)
                off += 2
            } else if (len == 127) {
                if (bytes.size - off < 8) return
                len = ByteBuffer.wrap(bytes, off, 8).long.toInt()
                off += 8
            }
            if (len > 2_000_000) { close(); return }

            val masked = (b1 and 0x80) != 0
            if (masked) {
                if (bytes.size - off < 4) return
                off += 4
            }
            if (bytes.size - off < len) return

            val payload = bytes.copyOfRange(off, off + len)
            cursor = off + len

            when (opcode) {
                0x1 -> if (fin) onMessage(String(payload, Charsets.UTF_8))
                0x8 -> { close(); return }
                0x9 -> sendFrame(0xA, payload)
            }
        }
        if (cursor > 0) {
            val rest = bytes.copyOfRange(cursor, bytes.size)
            pending.reset()
            pending.write(rest, 0, rest.size)
        }
    }

    private fun sendFrame(opcode: Int, payload: ByteArray) {
        val s = socket ?: return
        synchronized(sendLock) {
            try {
                val size = payload.size
                val header: ByteArray = when {
                    size < 126 -> byteArrayOf((0x80 or opcode).toByte(), (0x80 or size).toByte())
                    size < 65536 -> byteArrayOf(
                        (0x80 or opcode).toByte(), (0x80 or 126).toByte(),
                        (size shr 8).toByte(), size.toByte()
                    )
                    else -> {
                        val h = ByteArray(10)
                        h[0] = (0x80 or opcode).toByte()
                        h[1] = (0x80 or 127).toByte()
                        val lenBytes = ByteBuffer.allocate(8).putLong(size.toLong()).array()
                        System.arraycopy(lenBytes, 0, h, 2, 8)
                        h
                    }
                }
                val mask = ByteArray(4)
                SecureRandom().nextBytes(mask)
                val masked = ByteArray(size)
                for (i in 0 until size) {
                    masked[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
                }
                val out = s.getOutputStream()
                out.write(header)
                out.write(mask)
                out.write(masked)
                out.flush()
            } catch (_: Exception) {
                connected = false
            }
        }
    }
}

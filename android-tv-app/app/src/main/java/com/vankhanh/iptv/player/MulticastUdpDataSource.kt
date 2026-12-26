package com.vankhanh.iptv.player

import android.content.Context
import android.net.Uri
import android.net.wifi.WifiManager
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import kotlin.math.min

/**
 * DataSource ho tro UDP/RTP multicast (vd udp://@239.1.1.1:5000) va unicast
 * cho Android TV & dien thoai, tu dong giu MulticastLock va boc header RTP.
 */
@OptIn(UnstableApi::class)
class MulticastUdpDataSource(
    private val appContext: Context,
    private val socketTimeoutMs: Int = 8000
) : BaseDataSource(/* isNetwork = */ true) {

    class Factory(private val context: Context) : DataSource.Factory {
        override fun createDataSource(): DataSource = MulticastUdpDataSource(context.applicationContext)
    }

    private val packetBuffer = ByteArray(65535)
    private val packet = DatagramPacket(packetBuffer, packetBuffer.size)

    private var uri: Uri? = null
    private var socket: DatagramSocket? = null
    private var multicastSocket: MulticastSocket? = null
    private var address: InetAddress? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var isRtp = false
    private var opened = false
    private var packetRemaining = 0
    private var packetOffset = 0

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        val raw = dataSpec.uri.toString()
        isRtp = raw.lowercase().startsWith("rtp://")

        val authority = raw.substringAfter("://").trimStart('@').substringBefore("/")
        val colon = authority.lastIndexOf(':')
        if (colon <= 0) {
            throw IOException("Địa chỉ UDP/RTP thiếu cổng (port): $raw")
        }
        val host = authority.substring(0, colon)
        val port = authority.substring(colon + 1).toIntOrNull()
            ?: throw IOException("Cổng UDP/RTP không hợp lệ: $raw")

        transferInitializing(dataSpec)
        try {
            val inetAddr = InetAddress.getByName(host)
            address = inetAddr
            if (inetAddr.isMulticastAddress) {
                val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                multicastLock = wifi?.createMulticastLock("vk_iptv_udp")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
                val mSock = MulticastSocket(port)
                mSock.reuseAddress = true
                mSock.soTimeout = socketTimeoutMs
                @Suppress("DEPRECATION")
                mSock.joinGroup(inetAddr)
                multicastSocket = mSock
                socket = mSock
            } else {
                val dSock = DatagramSocket(null)
                dSock.reuseAddress = true
                dSock.soTimeout = socketTimeoutMs
                dSock.bind(InetSocketAddress(port))
                socket = dSock
            }
        } catch (e: Exception) {
            close()
            throw IOException("Không mở được luồng UDP/RTP ($host:$port): ${e.message}", e)
        }

        opened = true
        transferStarted(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0

        if (packetRemaining == 0) {
            try {
                socket?.receive(packet) ?: return C.RESULT_END_OF_INPUT
            } catch (e: IOException) {
                throw IOException("Mất tín hiệu UDP/RTP: ${e.message}", e)
            }
            val receivedLen = packet.length
            var startOffset = 0
            // Boc header RTP 12 byte neu goi tin la RTP de ExoPlayer doc thang MPEG-TS (0x47)
            if (isRtp || (receivedLen > 12 && packetBuffer[0].toInt() != 0x47 && (packetBuffer[0].toInt() and 0xC0) == 0x80)) {
                startOffset = 12
                for (i in 12 until receivedLen) {
                    if (packetBuffer[i].toInt() == 0x47) {
                        startOffset = i
                        break
                    }
                }
            }
            packetOffset = startOffset
            packetRemaining = (receivedLen - startOffset).coerceAtLeast(0)
            bytesTransferred(packetRemaining)
        }

        val bytesToRead = min(packetRemaining, length)
        System.arraycopy(packetBuffer, packetOffset, buffer, offset, bytesToRead)
        packetOffset += bytesToRead
        packetRemaining -= bytesToRead
        return bytesToRead
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        multicastSocket?.let { ms ->
            address?.let { addr ->
                @Suppress("DEPRECATION")
                runCatching { ms.leaveGroup(addr) }
            }
            runCatching { ms.close() }
        }
        multicastSocket = null
        socket?.let { runCatching { it.close() } }
        socket = null
        multicastLock?.let { lock ->
            if (lock.isHeld) runCatching { lock.release() }
        }
        multicastLock = null
        packetRemaining = 0
        packetOffset = 0
        if (opened) {
            opened = false
            transferEnded()
        }
    }
}

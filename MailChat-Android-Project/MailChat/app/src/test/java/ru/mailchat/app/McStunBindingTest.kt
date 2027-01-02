package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder

class McStunBindingTest {
    @Test
    fun createsValidBindingRequestWithTransactionId() {
        val tx = ByteArray(12) { it.toByte() }
        val request = McStunBinding.createBindingRequest(tx)
        val buffer = ByteBuffer.wrap(request).order(ByteOrder.BIG_ENDIAN)
        assertEquals(20, request.size)
        assertEquals(0x0001, buffer.short.toInt() and 0xffff)
        assertEquals(0, buffer.short.toInt() and 0xffff)
        assertEquals(0x2112A442, buffer.int)
        val actual = ByteArray(12).also(buffer::get)
        assertTrue(tx.contentEquals(actual))
    }

    @Test
    fun parsesXorMappedIpv4AddressAndPort() {
        val tx = ByteArray(12) { (it + 1).toByte() }
        val packet = ipv4Response(tx, "203.0.113.9", 54321, xor = true)
        val mapping = McStunBinding.parseBindingSuccess(packet, 0, packet.size, tx)
        assertEquals("203.0.113.9", mapping?.address)
        assertEquals(54321, mapping?.port)
    }

    @Test
    fun parsesPlainMappedIpv4AddressWhenXorAttributeIsAbsent() {
        val tx = ByteArray(12) { (it + 3).toByte() }
        val packet = ipv4Response(tx, "198.51.100.22", 41000, xor = false)
        val mapping = McStunBinding.parseBindingSuccess(packet, 0, packet.size, tx)
        assertEquals("198.51.100.22", mapping?.address)
        assertEquals(41000, mapping?.port)
    }

    @Test
    fun rejectsWrongTransactionIdMalformedLengthAndNonSuccessResponse() {
        val tx = ByteArray(12) { it.toByte() }
        val good = ipv4Response(tx, "203.0.113.9", 54321, xor = true)
        val wrongTx = ByteArray(12) { (it + 1).toByte() }
        assertNull(McStunBinding.parseBindingSuccess(good, 0, good.size, wrongTx))
        assertNull(McStunBinding.parseBindingSuccess(good, 0, good.size - 1, tx))
        val badType = good.copyOf().also { it[1] = 0x02 }
        assertNull(McStunBinding.parseBindingSuccess(badType, 0, badType.size, tx))
        val badLength = good.copyOf().also { it[3] = 16 }
        assertNull(McStunBinding.parseBindingSuccess(badLength, 0, badLength.size, tx))
    }

    @Test
    fun parsesXorMappedIpv6Address() {
        val tx = ByteArray(12) { (it * 7).toByte() }
        val expected = InetAddress.getByName("2001:4860:4860::8888").address
        val mask = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
            .putInt(0x2112A442).put(tx).array()
        val encoded = expected.copyOf()
        for (i in encoded.indices) encoded[i] = (encoded[i].toInt() xor (mask[i].toInt() and 0xff)).toByte()
        val port = 62000
        val packet = ByteBuffer.allocate(44).order(ByteOrder.BIG_ENDIAN)
            .putShort(0x0101.toShort()).putShort(24).putInt(0x2112A442).put(tx)
            .putShort(0x0020).putShort(20).put(0).put(2)
            .putShort((port xor 0x2112).toShort()).put(encoded).array()
        val mapping = McStunBinding.parseBindingSuccess(packet, 0, packet.size, tx)
        assertTrue(expected.contentEquals(InetAddress.getByName(mapping?.address).address))
        assertEquals(port, mapping?.port)
    }

    private fun ipv4Response(tx: ByteArray, address: String, port: Int, xor: Boolean): ByteArray {
        val bytes = InetAddress.getByName(address).address
        val encoded = bytes.copyOf()
        val encodedPort = if (xor) port xor 0x2112 else port
        if (xor) {
            val mask = byteArrayOf(0x21, 0x12, 0xA4.toByte(), 0x42)
            for (i in encoded.indices) encoded[i] =
                (encoded[i].toInt() xor (mask[i].toInt() and 0xff)).toByte()
        }
        return ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN)
            .putShort(0x0101.toShort()).putShort(12).putInt(0x2112A442).put(tx)
            .putShort((if (xor) 0x0020 else 0x0001).toShort()).putShort(8)
            .put(0).put(1).putShort(encodedPort.toShort()).put(encoded).array()
    }
    @Test
    fun twoSilentStunEndpointsShareOneTimeoutWindow() {
        val loopback = InetAddress.getByName("127.0.0.1")
        java.net.DatagramSocket(0, loopback).use { silentGoogle ->
            java.net.DatagramSocket(0, loopback).use { silentCloudflare ->
                java.net.DatagramSocket(0, loopback).use { p2pListener ->
                    val endpoints = listOf(
                        McStunBinding.Endpoint("127.0.0.1", silentGoogle.localPort),
                        McStunBinding.Endpoint("127.0.0.1", silentCloudflare.localPort)
                    )
                    val started = System.nanoTime()
                    val probes = McStunBinding.probe(p2pListener, null, 4, endpoints)
                    val elapsedMs = (System.nanoTime() - started) / 1_000_000L

                    assertEquals(2, probes.size)
                    assertTrue(probes.all { it.status == "timeout" })
                    // Two silent servers must consume one shared 1800 ms deadline,
                    // not two consecutive 1800 ms windows.
                    assertTrue("STUN took ${elapsedMs}ms", elapsedMs < 3_000L)
                }
            }
        }
    }

    @Test
    fun acceptsFastResponseFromSecondStunEndpointWhileFirstIsSilent() {
        val loopback = InetAddress.getByName("127.0.0.1")
        java.net.DatagramSocket(0, loopback).use { silentGoogle ->
            java.net.DatagramSocket(0, loopback).use { respondingCloudflare ->
                java.net.DatagramSocket(0, loopback).use { p2pListener ->
                    val responder = Thread {
                        val request = java.net.DatagramPacket(ByteArray(128), 128)
                        respondingCloudflare.receive(request)
                        val tx = request.data.copyOfRange(request.offset + 8, request.offset + 20)
                        val response = ipv4Response(tx, "203.0.113.9", 54321, xor = true)
                        respondingCloudflare.send(
                            java.net.DatagramPacket(response, response.size, request.address, request.port)
                        )
                    }.apply { isDaemon = true; start() }
                    val probes = McStunBinding.probe(
                        p2pListener, null, 4,
                        listOf(
                            McStunBinding.Endpoint("127.0.0.1", silentGoogle.localPort),
                            McStunBinding.Endpoint("127.0.0.1", respondingCloudflare.localPort)
                        )
                    )
                    responder.join(500L)

                    assertEquals("timeout", probes[0].status)
                    assertEquals("success", probes[1].status)
                    assertEquals(McStunBinding.Mapping("203.0.113.9", 54321), probes[1].mapping)
                }
            }
        }
    }

}

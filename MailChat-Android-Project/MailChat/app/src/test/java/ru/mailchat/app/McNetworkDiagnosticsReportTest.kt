package ru.mailchat.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McNetworkDiagnosticsReportTest {
    @Test
    fun reportContainsNetworkAndP2pFields() {
        val report = McNetworkSnapshot(
            deviceModel = "Test device",
            networkType = "Wi-Fi",
            localIpv4 = "192.168.1.20",
            publicIpv4 = "203.0.113.10",
            udp = "Доступен",
            nat = "Не определён"
        ).toReport()

        assertTrue(report.contains("MC — Сетевой отчёт"))
        assertTrue(report.contains("Устройство: Test device"))
        assertTrue(report.contains("Сеть: Wi-Fi"))
        assertTrue(report.contains("Локальный IPv4: 192.168.1.20"))
        assertTrue(report.contains("Публичный IPv4: 203.0.113.10"))
        assertTrue(report.contains("Диагностический UDP/STUN (временный сокет, не P2P listener): Доступен"))
        assertTrue(report.contains("Диагностический STUN попытки:"))
        assertTrue(report.contains("Предварительные адресные признаки (не P2P candidates):"))
        assertTrue(report.contains("NAT: Не определён"))
        assertTrue(report.contains("ID отчёта:"))
    }

    @Test
    fun reportDoesNotContainCredentialFields() {
        val report = McNetworkSnapshot().toReport().lowercase()
        assertFalse(report.contains("password"))
        assertFalse(report.contains("token"))
        assertFalse(report.contains("cookie"))
        assertFalse(report.contains("private key"))
    }
}

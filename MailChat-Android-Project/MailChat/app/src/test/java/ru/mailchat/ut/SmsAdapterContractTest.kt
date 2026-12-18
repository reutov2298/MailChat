package ru.mailchat.ut

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.mailchat.ut.api.AdapterAcknowledgementLevel
import ru.mailchat.ut.api.AdapterAvailability
import ru.mailchat.ut.api.AdapterContext
import ru.mailchat.ut.api.AdapterDescriptor
import ru.mailchat.ut.api.AdapterEndpoint
import ru.mailchat.ut.api.AdapterEvent
import ru.mailchat.ut.api.AdapterSendProgressStage
import ru.mailchat.ut.api.AdapterSendResult
import ru.mailchat.ut.api.AdapterStatus
import ru.mailchat.ut.api.DiscoveryRequest
import ru.mailchat.ut.api.DiscoveryResult
import ru.mailchat.ut.api.SmsTextEncoding
import ru.mailchat.ut.api.SmsTransportAdapter
import ru.mailchat.ut.api.SmsTransportCapabilities
import ru.mailchat.ut.api.TransportCapabilities
import ru.mailchat.ut.api.TransportError
import ru.mailchat.ut.api.TransportErrorCode
import ru.mailchat.ut.api.TransportFamily
import ru.mailchat.ut.api.TransferId
import ru.mailchat.ut.api.UtFrame
import ru.mailchat.ut.core.UtAdapterRegistry

/**
 * Deterministic contract fake. It does not call SmsManager, request permissions,
 * access a SIM, contact a carrier or send a real SMS.
 */
class SmsAdapterContractTest {

    private class FakeSmsAdapter(
        private val result: AdapterSendResult = AdapterSendResult.Accepted("fake-local-receipt")
    ) : SmsTransportAdapter {
        override val descriptor = AdapterDescriptor(
            adapterId = "sms.fake",
            adapterVersion = 1,
            family = TransportFamily.SMS,
            capabilities = TransportCapabilities(
                canSend = true,
                canReceive = true,
                supportsDiscovery = false,
                supportsPersistentSession = false,
                requiresInternet = false,
                requiresAccount = false,
                maxFrameBytes = 1024,
                maxTransferBytes = 1024,
                requiredPermissions = listOf(
                    "android.permission.SEND_SMS",
                    "android.permission.RECEIVE_SMS"
                ),
                acknowledgementLevel = AdapterAcknowledgementLevel.SERVICE_ACCEPTED
            )
        )

        override val smsCapabilities = SmsTransportCapabilities(
            supportedEncodings = setOf(SmsTextEncoding.GSM_7, SmsTextEncoding.UCS_2),
            supportsMultipartText = true,
            supportsDeliveryReports = true,
            supportsSubscriptionSelection = true,
            requiresSim = true,
            requiresExplicitUserConsent = true,
            maxPartsPerMessage = 6
        )

        private val events = MutableSharedFlow<AdapterEvent>(extraBufferCapacity = 8)
        var sendCalls: Int = 0
            private set

        override suspend fun initialize(context: AdapterContext) = Unit

        override suspend fun getStatus() = AdapterStatus(
            availability = AdapterAvailability.AVAILABLE,
            checkedAtMs = 1_800_000_000_000L
        )

        override suspend fun discover(request: DiscoveryRequest): DiscoveryResult =
            DiscoveryResult.Unsupported

        override suspend fun startReceiving() = Unit
        override suspend fun stopReceiving() = Unit

        override suspend fun send(
            endpoint: AdapterEndpoint,
            frame: UtFrame
        ): AdapterSendResult {
            sendCalls++
            return result
        }

        override suspend fun cancel(frameId: String): Boolean = false

        override fun observeEvents(): Flow<AdapterEvent> = events

        suspend fun emit(event: AdapterEvent) {
            events.emit(event)
        }

        override suspend fun shutdown() = Unit
    }

    private class UnprofiledSmsFamilyAdapter : ru.mailchat.ut.api.UtTransportAdapter {
        override val descriptor = FakeSmsAdapter().descriptor

        override suspend fun initialize(context: AdapterContext) = Unit
        override suspend fun getStatus() = AdapterStatus(AdapterAvailability.AVAILABLE, 1_800_000_000_000L)
        override suspend fun discover(request: DiscoveryRequest): DiscoveryResult = DiscoveryResult.Unsupported
        override suspend fun startReceiving() = Unit
        override suspend fun stopReceiving() = Unit
        override suspend fun send(endpoint: AdapterEndpoint, frame: UtFrame): AdapterSendResult =
            AdapterSendResult.Accepted()
        override suspend fun cancel(frameId: String): Boolean = false
        override fun observeEvents(): Flow<AdapterEvent> = emptyFlow()
        override suspend fun shutdown() = Unit
    }

    private fun sampleFrame() = UtFrame(
        protocolVersion = 1,
        transferId = TransferId("sms-test-transfer-01"),
        frameId = "sms-test-transfer-01-0000",
        senderNodeId = "node-test-sender",
        recipientNodeId = "node-test-recipient",
        createdAtMs = 1_800_000_000_000L,
        expiresAtMs = 1_800_000_060_000L,
        chunkIndex = 0,
        chunkCount = 1,
        payload = byteArrayOf(1, 2, 3)
    )

    @Test
    fun registryDiscoversSmsProfileWithoutSendingAnything() = runBlocking {
        val registry = UtAdapterRegistry()
        val adapter = FakeSmsAdapter()

        registry.register(adapter)

        val registered = registry.get("sms.fake")
        assertNotNull(registered)
        assertTrue(registered is SmsTransportAdapter)
        assertEquals(TransportFamily.SMS, registered!!.descriptor.family)
        assertEquals(
            setOf(SmsTextEncoding.GSM_7, SmsTextEncoding.UCS_2),
            (registered as SmsTransportAdapter).smsCapabilities.supportedEncodings
        )
        assertTrue(registered.smsCapabilities.supportsMultipartText)
        assertTrue(registered.smsCapabilities.supportsDeliveryReports)
        assertTrue(registered.smsCapabilities.requiresExplicitUserConsent)
        assertEquals(
            AdapterAcknowledgementLevel.SERVICE_ACCEPTED,
            registered.descriptor.capabilities.acknowledgementLevel
        )
        assertEquals(AdapterAvailability.AVAILABLE, registered.getStatus().availability)
        assertEquals(0, adapter.sendCalls)
    }

    @Test
    fun registryRejectsSmsFamilyAdapterWithoutSmsSpecialization() {
        val registry = UtAdapterRegistry()
        var rejected = false
        try {
            registry.register(UnprofiledSmsFamilyAdapter())
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue(rejected)
    }

    @Test
    fun adapterCanReturnPermissionRequiredWithoutPretendingItWasSent() = runBlocking {
        val adapter = FakeSmsAdapter(
            AdapterSendResult.Rejected(
                TransportError(
                    TransportErrorCode.PERMISSION_REQUIRED,
                    "SEND_SMS permission is not granted"
                )
            )
        )

        val result = adapter.send(
            AdapterEndpoint("sms.fake", "peer-phone", "opaque-test-number"),
            sampleFrame()
        )

        assertTrue(result is AdapterSendResult.Rejected)
        assertEquals(
            TransportErrorCode.PERMISSION_REQUIRED,
            (result as AdapterSendResult.Rejected).error.code
        )
        assertEquals(1, adapter.sendCalls)
    }

    @Test
    fun networkDeliveryReportIsDistinctFromPeerUtReceipt() = runBlocking {
        val adapter = FakeSmsAdapter()
        val observed = async(start = CoroutineStart.UNDISPATCHED) {
            adapter.observeEvents().first()
        }

        adapter.emit(
            AdapterEvent.SendProgress(
                frameId = sampleFrame().frameId,
                stage = AdapterSendProgressStage.NETWORK_DELIVERY_REPORTED,
                timestampMs = 1_800_000_000_100L
            )
        )

        val event = observed.await()
        assertTrue(event is AdapterEvent.SendProgress)
        assertEquals(
            AdapterSendProgressStage.NETWORK_DELIVERY_REPORTED,
            (event as AdapterEvent.SendProgress).stage
        )
    }

    @Test
    fun asynchronousSubmissionFailureCarriesNormalizedError() = runBlocking {
        val adapter = FakeSmsAdapter()
        val observed = async(start = CoroutineStart.UNDISPATCHED) {
            adapter.observeEvents().first()
        }
        val error = TransportError(TransportErrorCode.TEMPORARY, "radio unavailable")

        adapter.emit(
            AdapterEvent.SendProgress(
                frameId = sampleFrame().frameId,
                stage = AdapterSendProgressStage.FAILED,
                timestampMs = 1_800_000_000_100L,
                error = error
            )
        )

        val event = observed.await() as AdapterEvent.SendProgress
        assertEquals(AdapterSendProgressStage.FAILED, event.stage)
        assertEquals(TransportErrorCode.TEMPORARY, event.error?.code)
    }

    @Test
    fun smsCapabilitiesRejectEmptyEncodingSetAndInvalidPartLimit() {
        var emptyEncodingRejected = false
        try {
            SmsTransportCapabilities(
                supportedEncodings = emptySet(),
                supportsMultipartText = false,
                supportsDeliveryReports = false,
                supportsSubscriptionSelection = false
            )
        } catch (_: IllegalArgumentException) {
            emptyEncodingRejected = true
        }
        assertTrue(emptyEncodingRejected)

        var multipartLimitRejected = false
        try {
            SmsTransportCapabilities(
                supportedEncodings = setOf(SmsTextEncoding.GSM_7),
                supportsMultipartText = false,
                supportsDeliveryReports = false,
                supportsSubscriptionSelection = false,
                maxPartsPerMessage = 2
            )
        } catch (_: IllegalArgumentException) {
            multipartLimitRejected = true
        }
        assertTrue(multipartLimitRejected)
    }
}

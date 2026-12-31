package ru.mailchat.ut.api

/**
 * Text alphabet selected by the SMS adapter for an individual message.
 *
 * The final alphabet may depend on the exact text. GSM-7 capacity must be
 * calculated in septets (extension-table characters consume two septets);
 * UCS-2 capacity is calculated in UTF-16 code units, not Kotlin Char count
 * assumptions made by callers.
 */
enum class SmsTextEncoding {
    GSM_7,
    UCS_2
}

/**
 * Device/adapter-level SMS capabilities.
 *
 * These are capabilities, not a promise about carrier delivery, tariff or
 * end-to-end message size. The adapter must report actual runtime availability
 * through AdapterStatus and must not invent carrier pricing.
 */
data class SmsTransportCapabilities(
    val supportedEncodings: Set<SmsTextEncoding>,
    val supportsMultipartText: Boolean,
    val supportsDeliveryReports: Boolean,
    val supportsSubscriptionSelection: Boolean,
    val requiresSim: Boolean = true,
    val requiresExplicitUserConsent: Boolean = true,
    val maxPartsPerMessage: Int? = null
) {
    init {
        require(supportedEncodings.isNotEmpty()) {
            "SMS adapter must declare at least one supported text encoding"
        }
        maxPartsPerMessage?.let { maxParts ->
            require(maxParts > 0) { "maxPartsPerMessage must be positive" }
            require(supportsMultipartText || maxParts == 1) {
                "An adapter without multipart support cannot advertise multiple parts"
            }
        }
    }
}

/**
 * Typed extension of the common UT adapter contract for Android SMS transports.
 *
 * The common descriptor still carries generic routing capabilities. This
 * profile carries SMS-only facts without polluting Bluetooth, mail or P2P
 * descriptors with irrelevant fields.
 */
interface SmsTransportAdapter : UtTransportAdapter {
    val smsCapabilities: SmsTransportCapabilities
}

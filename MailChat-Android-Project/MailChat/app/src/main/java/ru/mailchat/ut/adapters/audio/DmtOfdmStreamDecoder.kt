package ru.mailchat.ut.adapters.audio

/**
 * Incremental PCM capture front-end for the DMT codec.
 *
 * AudioRecord chunks are arbitrary and may split OFDM symbols. A 150 ms
 * pre-roll preserves the modem's leading guard. Receive gain is frozen for
 * each captured frame, then slowly adapted from its measured input level.
 */
class DmtOfdmStreamDecoder(
    private val sampleRate: Int = DmtOfdmCodec.SAMPLE_RATE,
    private val energyThreshold: Double = 180.0,
    private val trailingQuietMs: Int = 70,
    private val maxBufferedMs: Int = 12_500,
    private val autoGain: AcousticAutoGainController = AcousticAutoGainController(),
    private val profileCandidatesProvider: () -> List<DmtOfdmCodec.SubcarrierProfile> = {
        listOf(DmtOfdmCodec.DEFAULT_PROFILE)
    },
    private val frequencyFirstBinsProvider: () -> List<Int> = {
        listOf(DmtOfdmCodec.DEFAULT_FIRST_BIN)
    },
    private val energyThresholdProvider: () -> Double = { energyThreshold }
) {
    private var samples = ShortArray(16_384)
    private var size = 0
    private val preRoll = ShortArray(sampleRate * PRE_ROLL_MS / 1_000)
    private var preRollCursor = 0
    private var preRollCount = 0
    private var signalSeen = false
    private var quietSamples = 0
    private var frameGain = 1.0
    private var frameInputEnergy = 0.0
    private var frameInputSamples = 0L

    @Volatile var lastChannelEstimate: DmtOfdmCodec.ChannelEstimate? = null
        private set
    @Volatile var lastDecodedFirstBin: Int? = null
        private set
    /** Zero-based carrier indices actually used by the successful decode profile. */
    @Volatile var lastDiagnosticSubcarrierIndices: List<Int> = emptyList()
        private set
    /** Union of carrier indices tried across all profile candidates for this frame. */
    @Volatile var lastAttemptedSubcarrierIndices: List<Int> = emptyList()
        private set
    /** Per-carrier channel-gain quality, normalized to the frame median gain. */
    @Volatile var lastSubcarrierQuality: List<Double> = emptyList()
        private set
    @Volatile var lastSubcarrierDecodeSucceeded: Boolean = false
        private set
    /** Complete 32-carrier measurements for every decoded data symbol, including failed frames. */
    @Volatile var lastSymbolMetrics: List<DmtOfdmCodec.SymbolMetrics> = emptyList()
        private set
    @Volatile var lastFrameRmsDbfs: Double? = null
        private set
    @Volatile var lastFrameReceiveGain: Double = 1.0
        private set
    @Volatile var completedFrames: Long = 0L
        private set
    /** Start time of the most recently completed PCM frame, before trailing-quiet decode latency. */
    @Volatile var lastCompletedFrameStartedAtMs: Long = 0L
        private set
    private var frameStartedAtMs = 0L
    @Volatile var lastDecodeFailureReason: String? = null
        private set
    @Volatile var lastFrameSampleCount: Int = 0
        private set
    @Volatile var lastDecodeProfileCount: Int = 0
        private set
    @Volatile var lastDecodedPayloadBytes: Int? = null
        private set
    @Volatile var lastDecodePayloadLength: Int? = null
        private set
    @Volatile var lastDecodeAvailableSymbols: Int = 0
        private set
    @Volatile var lastDecodeRequiredSymbols: Int? = null
        private set
    @Volatile var lastPreambleOffsetSamples: Int? = null
        private set
    @Volatile var lastPreambleCorrelation: Double? = null
        private set
    @Volatile var lastEstimatedCfoHz: Double? = null
        private set
    @Volatile var lastPilotPhaseDeltaRadians: Double? = null
        private set
    @Volatile var lastPilotPhaseSpreadRadians: Double? = null
        private set
    @Volatile var lastPilotGainDeltaDb: Double? = null
        private set
    @Volatile var lastFirstDataPhaseErrorRadians: Double? = null
        private set
    @Volatile var lastLastDataPhaseErrorRadians: Double? = null
        private set
    @Volatile var lastMaxDataPhaseErrorRadians: Double? = null
        private set
    @Volatile var lastFrameClippedSamples: Int = 0
        private set
    private var frameClippedSamples = 0
    @Volatile var bufferOverflowCount: Long = 0L
        private set
    @Volatile var lastBufferOverflowSamples: Int = 0
        private set

    val currentReceiveGain: Double get() = autoGain.receiveGain

    init {
        require(sampleRate == DmtOfdmCodec.SAMPLE_RATE)
        require(energyThreshold > 0.0 && trailingQuietMs in 30..500)
        require(maxBufferedMs in 1_000..30_000)
    }

    /** Returns a decoded payload only after a complete frame and quiet guard. */
    @Synchronized
    fun push(chunk: ShortArray, length: Int = chunk.size): ByteArray? {
        require(length in 0..chunk.size)
        if (length == 0) return null
        val level = rms(chunk, length)
        val activeEnergyThreshold = energyThresholdProvider().coerceAtLeast(1.0)
        if (!signalSeen) {
            if (level < activeEnergyThreshold) {
                rememberQuiet(chunk, length)
                return null
            }
            signalSeen = true
            frameStartedAtMs = System.currentTimeMillis()
            quietSamples = 0
            frameGain = autoGain.receiveGain
            frameInputEnergy = 0.0
            frameInputSamples = 0L
            frameClippedSamples = 0
            appendPreRoll(frameGain)
            appendScaled(chunk, 0, length, frameGain)
            accumulateInputEnergy(chunk, length)
            return null
        }

        val maxSamples = sampleRate * maxBufferedMs / 1_000
        if (size + length >= maxSamples) {
            bufferOverflowCount++
            lastBufferOverflowSamples = size + length
            resetFrame()
            return null
        }
        appendScaled(chunk, 0, length, frameGain)
        accumulateInputEnergy(chunk, length)
        if (level >= activeEnergyThreshold) quietSamples = 0 else quietSamples += length
        if (quietSamples < sampleRate * trailingQuietMs / 1_000) return null

        val captured = samples.copyOf(size)
        lastFrameReceiveGain = frameGain
        lastDecodedFirstBin = null
        lastChannelEstimate = null
        val rawRms = if (frameInputSamples > 0L) {
            kotlin.math.sqrt(frameInputEnergy / frameInputSamples)
        } else 0.0
        val dbfs = if (rawRms > 0.0) {
            20.0 * kotlin.math.log10(rawRms / Short.MAX_VALUE)
        } else -120.0
        lastFrameRmsDbfs = dbfs.coerceIn(-120.0, 0.0)
        lastFrameClippedSamples = frameClippedSamples
        lastCompletedFrameStartedAtMs = frameStartedAtMs
        completedFrames++
        lastFrameSampleCount = captured.size
        val profiles = profileCandidatesProvider().distinct().ifEmpty {
            listOf(DmtOfdmCodec.DEFAULT_PROFILE)
        }
        val firstBins = frequencyFirstBinsProvider().distinct().ifEmpty {
            listOf(DmtOfdmCodec.DEFAULT_FIRST_BIN)
        }
        lastDecodeProfileCount = profiles.size * firstBins.size
        var decoded: ByteArray? = null
        var decodedFirstBin: Int? = null
        var lastFailure: DmtOfdmCodec.DemodulationResult? = null
        var selectedResult: DmtOfdmCodec.DemodulationResult? = null
        var diagnosticProfileIndices = emptyList<Int>()
        val attemptedProfileIndices = linkedSetOf<Int>()
        var diagnosticDecodeSucceeded = false
        decodeCandidates@ for (firstBin in firstBins) {
            for (profile in profiles) {
                attemptedProfileIndices.addAll(profile.indices)
                val result = DmtOfdmCodec.demodulateWithDiagnostics(captured, profile, firstBin)
                decoded = result.payload
                if (decoded != null) {
                    decodedFirstBin = firstBin
                    selectedResult = result
                    diagnosticProfileIndices = profile.indices
                    diagnosticDecodeSucceeded = true
                    break@decodeCandidates
                }
                if (result.failureReason != "preamble_not_found" || lastFailure == null) {
                    lastFailure = result
                }
            }
        }
        val measuredChannel = if (decodedFirstBin != null) {
            DmtOfdmCodec.analyzeChannel(captured, decodedFirstBin)?.let { decodedFirstBin to it }
        } else if (firstBins.size > 2) {
            firstBins.mapNotNull { firstBin ->
                DmtOfdmCodec.analyzeChannel(captured, firstBin)?.let { firstBin to it }
            }.maxByOrNull { it.second.estimatedSnrDb }
        } else {
            firstBins.firstNotNullOfOrNull { firstBin ->
                DmtOfdmCodec.analyzeChannel(captured, firstBin)?.let { firstBin to it }
            }
        }
        lastDecodedFirstBin = decodedFirstBin ?: measuredChannel?.first
        lastChannelEstimate = measuredChannel?.second
            ?: DmtOfdmCodec.analyzeChannel(captured, DmtOfdmCodec.BEACON_FIRST_BIN)
            ?: DmtOfdmCodec.analyzeChannel(captured, DmtOfdmCodec.DEFAULT_FIRST_BIN)
        lastDiagnosticSubcarrierIndices = if (diagnosticDecodeSucceeded) diagnosticProfileIndices else emptyList()
        lastAttemptedSubcarrierIndices = attemptedProfileIndices.toList().sorted()
        lastSubcarrierDecodeSucceeded = diagnosticDecodeSucceeded
        lastSubcarrierQuality = lastChannelEstimate?.let { channel ->
            channel.gains.map { gain ->
                (gain / channel.medianGain.coerceAtLeast(1e-12)).takeIf { it.isFinite() } ?: 0.0
            }
        } ?: emptyList()
        if (lastChannelEstimate != null) autoGain.observeReceiveLevel(lastFrameRmsDbfs!!)
        selectedResult = selectedResult ?: lastFailure
        lastSymbolMetrics = selectedResult?.symbolMetrics.orEmpty()
        lastDecodeFailureReason = if (decoded == null) selectedResult?.failureReason else null
        lastDecodedPayloadBytes = decoded?.size
        lastDecodePayloadLength = selectedResult?.payloadLength
        lastDecodeAvailableSymbols = selectedResult?.availableSymbols ?: 0
        lastDecodeRequiredSymbols = selectedResult?.requiredDataSymbols
        lastPreambleOffsetSamples = selectedResult?.preambleOffsetSamples
        lastPreambleCorrelation = selectedResult?.preambleCorrelation
        lastEstimatedCfoHz = selectedResult?.estimatedCfoHz
        lastPilotPhaseDeltaRadians = selectedResult?.pilotPhaseDeltaRadians
        lastPilotPhaseSpreadRadians = selectedResult?.pilotPhaseSpreadRadians
        lastPilotGainDeltaDb = selectedResult?.pilotGainDeltaDb
        lastFirstDataPhaseErrorRadians = selectedResult?.firstDataPhaseErrorRadians
        lastLastDataPhaseErrorRadians = selectedResult?.lastDataPhaseErrorRadians
        lastMaxDataPhaseErrorRadians = selectedResult?.maxDataPhaseErrorRadians
        resetFrame()
        return decoded
    }

    @Synchronized
    fun reset() {
        resetFrame()
        preRollCursor = 0
        preRollCount = 0
        lastChannelEstimate = null
        lastDecodedFirstBin = null
        lastDiagnosticSubcarrierIndices = emptyList()
        lastAttemptedSubcarrierIndices = emptyList()
        lastSubcarrierQuality = emptyList()
        lastSubcarrierDecodeSucceeded = false
        lastSymbolMetrics = emptyList()
        lastFrameRmsDbfs = null
        lastFrameReceiveGain = 1.0
        lastDecodeFailureReason = null
        lastFrameSampleCount = 0
        lastCompletedFrameStartedAtMs = 0L
        lastDecodeProfileCount = 0
        lastDecodedPayloadBytes = null
        lastDecodePayloadLength = null
        lastDecodeAvailableSymbols = 0
        lastDecodeRequiredSymbols = null
        lastPreambleOffsetSamples = null
        lastPreambleCorrelation = null
        lastEstimatedCfoHz = null
        lastPilotPhaseDeltaRadians = null
        lastPilotPhaseSpreadRadians = null
        lastPilotGainDeltaDb = null
        lastFirstDataPhaseErrorRadians = null
        lastLastDataPhaseErrorRadians = null
        lastMaxDataPhaseErrorRadians = null
        lastFrameClippedSamples = 0
        frameClippedSamples = 0
        lastBufferOverflowSamples = 0
    }

    private fun resetFrame() {
        size = 0
        signalSeen = false
        quietSamples = 0
        frameInputEnergy = 0.0
        frameInputSamples = 0L
        frameStartedAtMs = 0L
    }

    private fun rememberQuiet(chunk: ShortArray, length: Int) {
        for (i in 0 until length) {
            preRoll[preRollCursor] = chunk[i]
            preRollCursor = (preRollCursor + 1) % preRoll.size
            if (preRollCount < preRoll.size) preRollCount++
        }
    }

    private fun appendPreRoll(gain: Double) {
        val start = (preRollCursor - preRollCount + preRoll.size) % preRoll.size
        for (i in 0 until preRollCount) {
            val value = preRoll[(start + i) % preRoll.size] * gain
            appendSample(value.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
        }
    }

    private fun appendScaled(chunk: ShortArray, offset: Int, length: Int, gain: Double) {
        ensureCapacity(length)
        for (i in offset until offset + length) {
            val value = (chunk[i] * gain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            samples[size++] = value.toShort()
        }
    }

    private fun accumulateInputEnergy(chunk: ShortArray, length: Int) {
        for (i in 0 until length) {
            val value = chunk[i].toDouble()
            if (chunk[i] == Short.MIN_VALUE || chunk[i] == Short.MAX_VALUE) frameClippedSamples++
            frameInputEnergy += value * value
        }
        frameInputSamples += length
    }

    private fun appendSample(value: Short) {
        ensureCapacity(1)
        samples[size++] = value
    }

    private fun ensureCapacity(additional: Int) {
        val needed = size + additional
        if (needed <= samples.size) return
        var capacity = samples.size
        val maximum = sampleRate * maxBufferedMs / 1_000
        while (capacity < needed && capacity < maximum) {
            capacity = (capacity * 2).coerceAtMost(maximum)
        }
        require(capacity >= needed) { "DMT receive buffer limit exceeded" }
        samples = samples.copyOf(capacity)
    }

    private fun rms(values: ShortArray, length: Int): Double {
        var energy = 0.0
        for (i in 0 until length) {
            val value = values[i].toDouble()
            energy += value * value
        }
        return kotlin.math.sqrt(energy / length)
    }

    companion object { private const val PRE_ROLL_MS = 150 }
}

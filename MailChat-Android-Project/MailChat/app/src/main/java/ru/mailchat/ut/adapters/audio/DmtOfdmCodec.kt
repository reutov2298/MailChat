package ru.mailchat.ut.adapters.audio

import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * First DMT physical-layer prototype.
 *
 * 32 QPSK subcarriers are transmitted concurrently in each OFDM symbol.
 * The two known training symbols estimate the complex channel response;
 * payload bits use rate-1/3 soft-decision repetition coding for a deliberately robust
 * first physical experiment. This is a DSP core, not yet an Android audio
 * I/O adapter. All input/output samples are signed mono PCM16 at 48 kHz.
 */
object DmtOfdmCodec {
    const val SAMPLE_RATE = 48_000
    const val FFT_SIZE = 512
    const val CYCLIC_PREFIX_SAMPLES = 64
    const val SUBCARRIER_COUNT = 32
    const val MAX_PAYLOAD_BYTES = 2_048
    const val SYMBOL_SAMPLES = FFT_SIZE + CYCLIC_PREFIX_SAMPLES

    const val DEFAULT_FIRST_BIN = 16
    const val BEACON_FIRST_BIN = DEFAULT_FIRST_BIN
    private const val FIRST_BIN = DEFAULT_FIRST_BIN
    private const val BIN_STEP = 2
    private const val PREAMBLE_SILENCE_SAMPLES = SAMPLE_RATE / 10
    private const val TAIL_SILENCE_SAMPLES = SAMPLE_RATE / 20
    private const val FRAME_MAGIC_0 = 0xD3
    private const val FRAME_MAGIC_1 = 0x4D
    private const val QPSK_SCALE = 4.0
    private const val DEFAULT_AMPLITUDE = 0.78
    private const val SYNC_THRESHOLD = 0.22

    private val bins = carrierBins(FIRST_BIN)
    private val pilot = makePilot()

    fun frequencyHzForSubcarrier(index: Int, firstBin: Int = FIRST_BIN): Double {
        require(index in 0 until SUBCARRIER_COUNT)
        return (firstBin + index * BIN_STEP) * SAMPLE_RATE.toDouble() / FFT_SIZE
    }

    private fun carrierBins(firstBin: Int): IntArray {
        require(firstBin >= 1 && firstBin + (SUBCARRIER_COUNT - 1) * BIN_STEP < FFT_SIZE / 2) {
            "DMT carrier band must fit below Nyquist"
        }
        return IntArray(SUBCARRIER_COUNT) { firstBin + it * BIN_STEP }
    }

    data class ChannelEstimate(
        val activeSubcarriers: Int,
        val totalSubcarriers: Int,
        val gains: List<Double>,
        val medianGain: Double,
        val estimatedSnrDb: Double
    )

    data class SubcarrierProfile(val indices: List<Int>) {
        init {
            require(indices.size in 16..SUBCARRIER_COUNT)
            require(indices == indices.distinct().sorted())
            require(indices.all { it in 0 until SUBCARRIER_COUNT })
        }
    }

    val DEFAULT_PROFILE = SubcarrierProfile((0 until SUBCARRIER_COUNT).toList())

    data class CarrierSymbolMetric(
        val carrierIndex: Int,
        val fftBin: Int,
        val receivedMagnitude: Double,
        val channelGain: Double,
        val normalizedGain: Double,
        val phaseErrorRadians: Double?,
        val status: String
    )

    data class SymbolMetrics(
        val symbolIndex: Int,
        val offsetSamples: Int,
        val carriers: List<CarrierSymbolMetric>
    )

    data class DemodulationResult(
        val payload: ByteArray?,
        val failureReason: String?,
        val payloadLength: Int? = null,
        val availableSymbols: Int = 0,
        val requiredDataSymbols: Int? = null,
        val preambleOffsetSamples: Int? = null,
        val preambleCorrelation: Double? = null,
        val estimatedCfoHz: Double? = null,
        val pilotPhaseDeltaRadians: Double? = null,
        val pilotPhaseSpreadRadians: Double? = null,
        val pilotGainDeltaDb: Double? = null,
        val firstDataPhaseErrorRadians: Double? = null,
        val lastDataPhaseErrorRadians: Double? = null,
        val maxDataPhaseErrorRadians: Double? = null,
        val symbolMetrics: List<SymbolMetrics> = emptyList()
    )

    private data class PreambleDetection(val offsetSamples: Int, val correlation: Double, val accepted: Boolean)
    private data class PilotMetrics(
        val estimatedCfoHz: Double,
        val phaseDeltaRadians: Double,
        val phaseSpreadRadians: Double,
        val gainDeltaDb: Double
    )
    private data class SymbolDemodulation(
        val bits: BooleanArray,
        val reliabilities: DoubleArray,
        val commonPhaseErrorRadians: Double,
        val carriers: List<CarrierSymbolMetric>
    )

    /** Modulates an opaque byte payload into a framed DMT/OFDM PCM16 waveform. */
    fun modulate(
        payload: ByteArray,
        amplitude: Double = DEFAULT_AMPLITUDE,
        profile: SubcarrierProfile = DEFAULT_PROFILE,
        firstBin: Int = FIRST_BIN
    ): ShortArray {
        val carrierBins = carrierBins(firstBin)
        require(payload.size <= MAX_PAYLOAD_BYTES) { "DMT payload exceeds $MAX_PAYLOAD_BYTES bytes" }
        require(amplitude in 0.05..1.0) { "Amplitude must be in 0.05..1.0" }

        val crc = CRC32().apply { update(payload) }.value
        val frame = ByteArray(4 + payload.size + 4)
        frame[0] = FRAME_MAGIC_0.toByte()
        frame[1] = FRAME_MAGIC_1.toByte()
        frame[2] = (payload.size ushr 8).toByte()
        frame[3] = payload.size.toByte()
        payload.copyInto(frame, 4)
        for (i in 0 until 4) frame[4 + payload.size + i] = (crc ushr (24 - i * 8)).toByte()

        val encodedBits = repeatEachBit(bytesToBits(frame), 3)
        val dataBitsPerSymbol = profile.indices.size * 2
        val dataSymbolCount = ceil(encodedBits.size.toDouble() / dataBitsPerSymbol).toInt()
        val output = ShortArray(
            PREAMBLE_SILENCE_SAMPLES + SYMBOL_SAMPLES * (2 + dataSymbolCount) + TAIL_SILENCE_SAMPLES
        )
        var offset = PREAMBLE_SILENCE_SAMPLES
        val pilotSymbol = buildOfdmSymbol(pilot, amplitude, carrierBins)
        pilotSymbol.copyInto(output, offset)
        offset += SYMBOL_SAMPLES
        pilotSymbol.copyInto(output, offset)
        offset += SYMBOL_SAMPLES

        var bitOffset = 0
        repeat(dataSymbolCount) {
            val symbolBits = BooleanArray(dataBitsPerSymbol)
            for (i in symbolBits.indices) {
                symbolBits[i] = encodedBits.getOrElse(bitOffset++) { false }
            }
            buildOfdmSymbol(symbolBits, amplitude, profile, carrierBins).copyInto(output, offset)
            offset += SYMBOL_SAMPLES
        }
        return output
    }

    /**
     * Finds the known training sequence, estimates each subcarrier's complex
     * gain, decodes the repeated-bit payload and verifies CRC32.
     * Returns null for incomplete, unsynchronized or damaged frames.
     */
    fun demodulate(
        samples: ShortArray,
        profile: SubcarrierProfile = DEFAULT_PROFILE,
        firstBin: Int = FIRST_BIN
    ): ByteArray? = demodulateWithDiagnostics(samples, profile, firstBin).payload

    /**
     * Same decoder as [demodulate], but preserves the exact rejection stage.
     * This is used to distinguish acoustic capture/synchronization failures
     * from frame-header, FEC and PHY-CRC failures.
     */
    fun demodulateWithDiagnostics(
        samples: ShortArray,
        profile: SubcarrierProfile = DEFAULT_PROFILE,
        firstBin: Int = FIRST_BIN
    ): DemodulationResult {
        val carrierBins = carrierBins(firstBin)
        val preamble = findPreambleDetailed(samples, carrierBins)
            ?: return DemodulationResult(null, "preamble_not_found", preambleCorrelation = 0.0)
        if (!preamble.accepted) {
            return DemodulationResult(
                null, "preamble_not_found",
                preambleOffsetSamples = preamble.offsetSamples,
                preambleCorrelation = preamble.correlation
            )
        }
        val start = preamble.offsetSamples
        val firstPilot = readSymbol(samples, start)
            ?: return DemodulationResult(
                null, "first_pilot_incomplete",
                preambleOffsetSamples = start, preambleCorrelation = preamble.correlation
            )
        val secondPilot = readSymbol(samples, start + SYMBOL_SAMPLES)
            ?: return DemodulationResult(
                null, "second_pilot_incomplete",
                preambleOffsetSamples = start, preambleCorrelation = preamble.correlation
            )
        val pilotMetrics = estimatePilotMetrics(firstPilot, secondPilot, carrierBins)
        val channel = estimateComplexChannel(firstPilot, secondPilot, carrierBins)

        val dataStart = start + SYMBOL_SAMPLES * 2
        val availableSymbols = (samples.size - dataStart) / SYMBOL_SAMPLES
        var requiredDataSymbols: Int? = null
        var firstDataPhaseError: Double? = null
        var lastDataPhaseError: Double? = null
        var maxDataPhaseError = 0.0
        val symbolMetrics = ArrayList<SymbolMetrics>(availableSymbols)
        fun failure(reason: String, payloadLength: Int? = null): DemodulationResult =
            DemodulationResult(
                null, reason, payloadLength, availableSymbols, requiredDataSymbols,
                start, preamble.correlation, pilotMetrics.estimatedCfoHz,
                pilotMetrics.phaseDeltaRadians, pilotMetrics.phaseSpreadRadians,
                pilotMetrics.gainDeltaDb, firstDataPhaseError, lastDataPhaseError,
                maxDataPhaseError, symbolMetrics.toList()
            )
        if (availableSymbols <= 0) return failure("data_symbols_missing")

        val encodedBits = ArrayList<Boolean>(availableSymbols * SUBCARRIER_COUNT * 2)
        val encodedReliabilities = ArrayList<Double>(availableSymbols * SUBCARRIER_COUNT * 2)
        repeat(availableSymbols) { symbolIndex ->
            val symbolOffset = dataStart + symbolIndex * SYMBOL_SAMPLES
            val symbol = readSymbol(samples, symbolOffset)
                ?: return failure("data_symbol_incomplete")
            val demodulated = demodulateSymbol(symbol, channel, profile, carrierBins)
            symbolMetrics += SymbolMetrics(symbolIndex, symbolOffset, demodulated.carriers)
            encodedBits.addAll(demodulated.bits.asList())
            encodedReliabilities.addAll(demodulated.reliabilities.asList())
            if (firstDataPhaseError == null) firstDataPhaseError = demodulated.commonPhaseErrorRadians
            lastDataPhaseError = demodulated.commonPhaseErrorRadians
            maxDataPhaseError = max(maxDataPhaseError, abs(demodulated.commonPhaseErrorRadians))
        }

        val headerBits = decodeRepeatedSoftBits(encodedBits, encodedReliabilities, 32)
            ?: return failure("header_fec_incomplete")
        val header = bitsToBytes(headerBits)
        if ((header[0].toInt() and 0xFF) != FRAME_MAGIC_0 ||
            (header[1].toInt() and 0xFF) != FRAME_MAGIC_1
        ) return failure("header_magic_mismatch")
        val payloadLength = ((header[2].toInt() and 0xFF) shl 8) or (header[3].toInt() and 0xFF)
        if (payloadLength !in 0..MAX_PAYLOAD_BYTES) return failure("payload_length_invalid", payloadLength)

        val frameByteCount = 4 + payloadLength + 4
        requiredDataSymbols = ceil((frameByteCount * 8 * 3).toDouble() / (profile.indices.size * 2)).toInt()
        val decodedBits = decodeRepeatedSoftBits(encodedBits, encodedReliabilities, frameByteCount * 8)
            ?: return failure("payload_fec_incomplete", payloadLength)
        val frame = bitsToBytes(decodedBits)
        val payload = frame.copyOfRange(4, 4 + payloadLength)
        val expectedCrc = ((frame[4 + payloadLength].toLong() and 0xFF) shl 24) or
            ((frame[5 + payloadLength].toLong() and 0xFF) shl 16) or
            ((frame[6 + payloadLength].toLong() and 0xFF) shl 8) or
            (frame[7 + payloadLength].toLong() and 0xFF)
        val actualCrc = CRC32().apply { update(payload) }.value
        if (expectedCrc != actualCrc) return failure("phy_crc_mismatch", payloadLength)
        return DemodulationResult(
            payload, null, payloadLength, availableSymbols, requiredDataSymbols,
            start, preamble.correlation, pilotMetrics.estimatedCfoHz,
            pilotMetrics.phaseDeltaRadians, pilotMetrics.phaseSpreadRadians,
            pilotMetrics.gainDeltaDb, firstDataPhaseError, lastDataPhaseError,
            maxDataPhaseError, symbolMetrics.toList()
        )
    }

    /** Measures the channel from a captured DMT preamble for monitor/diagnostics. */
    fun analyzeChannel(samples: ShortArray, firstBin: Int = FIRST_BIN): ChannelEstimate? {
        val carrierBins = carrierBins(firstBin)
        val start = findPreambleDetailed(samples, carrierBins)
            ?.takeIf { it.accepted }?.offsetSamples ?: return null
        val a = readSymbol(samples, start) ?: return null
        val b = readSymbol(samples, start + SYMBOL_SAMPLES) ?: return null
        val channel = estimateComplexChannel(a, b, carrierBins)
        val gains = channel.map { hypot(it.first, it.second) }
        val sorted = gains.sorted()
        val median = sorted[sorted.size / 2]
        val active = gains.count { it >= median * 0.15 && it > 1e-7 }
        val inactiveBins = (1 until FFT_SIZE / 2).filter { bin -> carrierBins.none { it == bin } }
        val noise = (fftReal(a.copyOfRange(CYCLIC_PREFIX_SAMPLES, SYMBOL_SAMPLES)).let { spectrum ->
            inactiveBins.map { bin -> hypot(spectrum.first[bin], spectrum.second[bin]) }
        }).sorted().let { it.getOrElse(it.size / 2) { 1e-9 } }
        val signal = gains.average().coerceAtLeast(1e-9)
        val snr = 20.0 * log10((signal / noise).coerceAtLeast(1e-9))
        return ChannelEstimate(active, SUBCARRIER_COUNT, gains, median, snr)
    }

    internal fun decodeRepeatedBits(bits: List<Boolean>, outputBitCount: Int): List<Boolean>? {
        val required = outputBitCount * 3
        if (bits.size < required) return null
        return List(outputBitCount) { index ->
            val a = bits[index * 3]
            val b = bits[index * 3 + 1]
            val c = bits[index * 3 + 2]
            (if (a) 1 else 0) + (if (b) 1 else 0) + (if (c) 1 else 0) >= 2
        }
    }

    /** 
     * Combines each rate-1/3 repetition triplet using its post-equalization
     * distance from the QPSK decision boundary. A single high-confidence
     * observation can outweigh two weak observations; ties fall back to
     * ordinary majority voting for deterministic behavior.
     */
    internal fun decodeRepeatedSoftBits(
        bits: List<Boolean>,
        reliabilities: List<Double>,
        outputBitCount: Int
    ): List<Boolean>? {
        val required = outputBitCount * 3
        if (bits.size < required || reliabilities.size < required) return null
        return List(outputBitCount) { index ->
            val start = index * 3
            var weightedVote = 0.0
            var trueVotes = 0
            for (offset in 0 until 3) {
                val bit = bits[start + offset]
                val weight = reliabilities[start + offset].takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
                weightedVote += if (bit) weight else -weight
                if (bit) trueVotes++
            }
            when {
                weightedVote > 1e-9 -> true
                weightedVote < -1e-9 -> false
                else -> trueVotes >= 2
            }
        }
    }

    private fun findPreamble(samples: ShortArray): Int? =
        findPreambleDetailed(samples)?.takeIf { it.accepted }?.offsetSamples

    private fun findPreambleDetailed(samples: ShortArray, carrierBins: IntArray = bins): PreambleDetection? {
        // A valid preamble is a pair of adjacent, identical OFDM pilot symbols.
        // Requiring both symbols prevents a single accidental correlation peak
        // from being treated as frame synchronization.
        if (samples.size < SYMBOL_SAMPLES * 2) return null
        val reference = buildOfdmSymbol(pilot, 1.0, carrierBins)
        // A 90-degree rotation of every pilot carrier forms the quadrature
        // reference. Using both references makes the matched filter insensitive
        // to a common acoustic phase rotation.
        val quadraturePilot = pilot.map { (real, imaginary) -> Pair(-imaginary, real) }.toTypedArray()
        val quadratureReference = buildOfdmSymbol(quadraturePilot, 1.0, carrierBins)
        val referenceEnergy = reference.sumOf { it.toDouble() * it.toDouble() }
        val searchEnd = min(samples.size - SYMBOL_SAMPLES * 2, SAMPLE_RATE / 2)
        var bestOffset = -1
        var bestScore = 0.0
        var offset = 0
        while (offset <= searchEnd) {
            val firstScore = correlationScore(samples, offset, reference, quadratureReference, referenceEnergy)
            val secondScore = correlationScore(
                samples, offset + SYMBOL_SAMPLES, reference, quadratureReference, referenceEnergy
            )
            val score = min(firstScore, secondScore)
            if (score > bestScore) {
                bestScore = score
                bestOffset = offset
            }
            offset += 2
        }
        if (bestOffset < 0) return null

        // Refine the coarse two-sample scan to single-sample timing resolution.
        val from = max(0, bestOffset - 2)
        val to = min(searchEnd, bestOffset + 2)
        for (candidate in from..to) {
            val firstScore = correlationScore(samples, candidate, reference, quadratureReference, referenceEnergy)
            val secondScore = correlationScore(
                samples, candidate + SYMBOL_SAMPLES, reference, quadratureReference, referenceEnergy
            )
            val score = min(firstScore, secondScore)
            if (score > bestScore) {
                bestScore = score
                bestOffset = candidate
            }
        }
        // A genuine pilot occupies many of the known DMT carriers. This rejects
        // narrowband tones that happen to correlate with a few pilot components.
        val broadbandPilot = hasPreambleCarrierOccupancy(samples, bestOffset + SYMBOL_SAMPLES, carrierBins)
        // Preserve the best rejected candidate too: its score remains useful
        // evidence when diagnosing preamble_not_found on real devices.
        return PreambleDetection(
            bestOffset, bestScore, bestScore >= SYNC_THRESHOLD && broadbandPilot
        )
    }

    private fun hasPreambleCarrierOccupancy(
        samples: ShortArray,
        offset: Int,
        carrierBins: IntArray
    ): Boolean {
        val symbol = readSymbol(samples, offset) ?: return false
        val spectrum = fftReal(symbol.copyOfRange(CYCLIC_PREFIX_SAMPLES, SYMBOL_SAMPLES))
        val activeBins = carrierBins.toSet()
        val noisePowers = (1 until FFT_SIZE / 2)
            .filter { it !in activeBins }
            .map { bin -> spectrum.first[bin] * spectrum.first[bin] + spectrum.second[bin] * spectrum.second[bin] }
            .sorted()
        val noiseFloor = noisePowers.getOrElse(noisePowers.size / 2) { 0.0 }
        val carrierPowers = carrierBins.map { bin ->
            spectrum.first[bin] * spectrum.first[bin] + spectrum.second[bin] * spectrum.second[bin]
        }
        val peakPower = carrierPowers.maxOrNull() ?: return false
        val minimumPower = max(noiseFloor * 8.0, peakPower * 0.005)
        return carrierPowers.count { it > minimumPower } >= SUBCARRIER_COUNT / 2
    }

    private fun estimatePilotMetrics(first: DoubleArray, second: DoubleArray, carrierBins: IntArray = bins): PilotMetrics {
        val firstSpectrum = fftReal(first.copyOfRange(CYCLIC_PREFIX_SAMPLES, SYMBOL_SAMPLES))
        val secondSpectrum = fftReal(second.copyOfRange(CYCLIC_PREFIX_SAMPLES, SYMBOL_SAMPLES))
        var crossReal = 0.0
        var crossImaginary = 0.0
        val phaseDeltas = ArrayList<Double>(SUBCARRIER_COUNT)
        val gainDeltas = ArrayList<Double>(SUBCARRIER_COUNT)
        for (index in 0 until SUBCARRIER_COUNT) {
            val bin = carrierBins[index]
            val expected = pilot[index]
            val h1 = complexDivide(firstSpectrum.first[bin], firstSpectrum.second[bin], expected.first, expected.second)
            val h2 = complexDivide(secondSpectrum.first[bin], secondSpectrum.second[bin], expected.first, expected.second)
            val crossR = h2.first * h1.first + h2.second * h1.second
            val crossI = h2.second * h1.first - h2.first * h1.second
            crossReal += crossR
            crossImaginary += crossI
            phaseDeltas += atan2(crossI, crossR)
            val gain1 = hypot(h1.first, h1.second).coerceAtLeast(1e-12)
            val gain2 = hypot(h2.first, h2.second).coerceAtLeast(1e-12)
            gainDeltas += 20.0 * log10(gain2 / gain1)
        }
        val meanPhase = atan2(crossImaginary, crossReal)
        val phaseSpread = sqrt(phaseDeltas.map { delta ->
            val error = wrapPhase(delta - meanPhase)
            error * error
        }.average())
        val gainDelta = gainDeltas.sorted()[gainDeltas.size / 2]
        val cfoHz = meanPhase * SAMPLE_RATE / (2.0 * PI * SYMBOL_SAMPLES)
        return PilotMetrics(cfoHz, meanPhase, phaseSpread, gainDelta)
    }

    private fun wrapPhase(value: Double): Double {
        var angle = value
        while (angle > PI) angle -= 2.0 * PI
        while (angle < -PI) angle += 2.0 * PI
        return angle
    }

    private fun correlationScore(
        samples: ShortArray,
        offset: Int,
        reference: ShortArray,
        quadratureReference: ShortArray,
        referenceEnergy: Double
    ): Double {
        if (offset < 0 || offset + reference.size > samples.size) return 0.0
        // Accumulate four short matched-filter windows independently. Taking
        // each window's complex magnitude tolerates slow phase/CFO drift over
        // the complete OFDM symbol without discarding the known pilot pattern.
        val segmentCount = 2
        var numerator = 0.0
        var sampleEnergy = 0.0
        for (segment in 0 until segmentCount) {
            val start = segment * reference.size / segmentCount
            val end = (segment + 1) * reference.size / segmentCount
            var inPhase = 0.0
            var quadrature = 0.0
            for (i in start until end) {
                val value = samples[offset + i].toDouble() / Short.MAX_VALUE
                inPhase += value * reference[i]
                quadrature += value * quadratureReference[i]
                sampleEnergy += value * value
            }
            numerator += hypot(inPhase, quadrature)
        }
        return numerator / sqrt((sampleEnergy * referenceEnergy).coerceAtLeast(1e-18))
    }

    private fun estimateComplexChannel(first: DoubleArray, second: DoubleArray, carrierBins: IntArray = bins): Array<Pair<Double, Double>> {
        val f1 = fftReal(first.copyOfRange(CYCLIC_PREFIX_SAMPLES, SYMBOL_SAMPLES))
        val f2 = fftReal(second.copyOfRange(CYCLIC_PREFIX_SAMPLES, SYMBOL_SAMPLES))
        return Array(SUBCARRIER_COUNT) { index ->
            val bin = carrierBins[index]
            val expected = pilot[index]
            val h1 = complexDivide(f1.first[bin], f1.second[bin], expected.first, expected.second)
            val h2 = complexDivide(f2.first[bin], f2.second[bin], expected.first, expected.second)
            Pair((h1.first + h2.first) / 2.0, (h1.second + h2.second) / 2.0)
        }
    }

    private fun demodulateSymbol(
        samples: DoubleArray,
        channel: Array<Pair<Double, Double>>,
        profile: SubcarrierProfile,
        carrierBins: IntArray = bins
    ): SymbolDemodulation {
        val spectrum = fftReal(samples.copyOfRange(CYCLIC_PREFIX_SAMPLES, SYMBOL_SAMPLES))
        val bits = BooleanArray(profile.indices.size * 2)
        val reliabilities = DoubleArray(profile.indices.size * 2)
        var phaseCos = 0.0
        var phaseSin = 0.0
        val magnitudes = DoubleArray(SUBCARRIER_COUNT)
        val phaseErrors = arrayOfNulls<Double>(SUBCARRIER_COUNT)
        for (carrierIndex in 0 until SUBCARRIER_COUNT) {
            val bin = carrierBins[carrierIndex]
            magnitudes[carrierIndex] = hypot(spectrum.first[bin], spectrum.second[bin])
        }
        for (i in profile.indices.indices) {
            val carrierIndex = profile.indices[i]
            val bin = carrierBins[carrierIndex]
            val h = channel[carrierIndex]
            val equalized = complexDivide(spectrum.first[bin], spectrum.second[bin], h.first, h.second)
            val inPhase = equalized.first >= 0.0
            val quadrature = equalized.second >= 0.0
            bits[i * 2] = inPhase
            bits[i * 2 + 1] = quadrature
            // Preserve each equalized QPSK axis distance from its decision
            // boundary so repetition FEC can weight reliable observations.
            reliabilities[i * 2] = abs(equalized.first)
            reliabilities[i * 2 + 1] = abs(equalized.second)
            val actualPhase = atan2(equalized.second, equalized.first)
            val idealPhase = atan2(if (quadrature) 1.0 else -1.0, if (inPhase) 1.0 else -1.0)
            val error = wrapPhase(actualPhase - idealPhase)
            phaseErrors[carrierIndex] = error
            phaseCos += kotlin.math.cos(error)
            phaseSin += kotlin.math.sin(error)
        }
        val used = profile.indices.toSet()
        val medianMagnitude = used.map { magnitudes[it] }.sorted()[used.size / 2].coerceAtLeast(1e-12)
        val carrierMetrics = (0 until SUBCARRIER_COUNT).map { carrierIndex ->
            val h = channel[carrierIndex]
            CarrierSymbolMetric(
                carrierIndex = carrierIndex,
                fftBin = carrierBins[carrierIndex],
                receivedMagnitude = magnitudes[carrierIndex],
                channelGain = hypot(h.first, h.second),
                normalizedGain = magnitudes[carrierIndex] / medianMagnitude,
                phaseErrorRadians = phaseErrors[carrierIndex],
                status = if (carrierIndex in used) "used" else "skipped"
            )
        }
        return SymbolDemodulation(bits, reliabilities, atan2(phaseSin, phaseCos), carrierMetrics)
    }

    private fun buildOfdmSymbol(
        bits: BooleanArray,
        amplitude: Double,
        profile: SubcarrierProfile = DEFAULT_PROFILE,
        carrierBins: IntArray = bins
    ): ShortArray {
        val real = DoubleArray(FFT_SIZE)
        val imaginary = DoubleArray(FFT_SIZE)
        for (i in profile.indices.indices) {
            val inPhase = if (bits[i * 2]) 1.0 else -1.0
            val quadrature = if (bits[i * 2 + 1]) 1.0 else -1.0
            val re = inPhase * QPSK_SCALE
            val im = quadrature * QPSK_SCALE
            val bin = carrierBins[profile.indices[i]]
            real[bin] = re
            imaginary[bin] = im
            real[FFT_SIZE - bin] = re
            imaginary[FFT_SIZE - bin] = -im
        }
        val time = fft(real, imaginary, inverse = true)
        val output = ShortArray(SYMBOL_SAMPLES)
        for (i in 0 until CYCLIC_PREFIX_SAMPLES) {
            output[i] = toPcm(time.first[FFT_SIZE - CYCLIC_PREFIX_SAMPLES + i] * amplitude)
        }
        for (i in 0 until FFT_SIZE) output[CYCLIC_PREFIX_SAMPLES + i] = toPcm(time.first[i] * amplitude)
        return output
    }

    private fun readSymbol(samples: ShortArray, offset: Int): DoubleArray? {
        if (offset < 0 || offset + SYMBOL_SAMPLES > samples.size) return null
        return DoubleArray(SYMBOL_SAMPLES) { samples[offset + it].toDouble() / Short.MAX_VALUE }
    }

    private fun makePilot(): Array<Pair<Double, Double>> {
        var state = 0x5A3D
        return Array(SUBCARRIER_COUNT) {
            state = ((state shl 1) xor (if ((state and 0x4000) != 0) 0x100B else 0)) and 0x7FFF
            val re = if ((state and 1) == 0) 1.0 else -1.0
            state = ((state shl 1) xor (if ((state and 0x4000) != 0) 0x100B else 0)) and 0x7FFF
            val im = if ((state and 1) == 0) 1.0 else -1.0
            Pair(re, im)
        }
    }

    private fun buildOfdmSymbol(
        values: Array<Pair<Double, Double>>,
        amplitude: Double,
        carrierBins: IntArray = bins
    ): ShortArray {
        val bits = BooleanArray(SUBCARRIER_COUNT * 2)
        for (i in values.indices) {
            bits[i * 2] = values[i].first > 0.0
            bits[i * 2 + 1] = values[i].second > 0.0
        }
        return buildOfdmSymbol(bits, amplitude, carrierBins = carrierBins)
    }

    private fun bytesToBits(bytes: ByteArray): List<Boolean> =
        bytes.flatMap { byte -> (7 downTo 0).map { bit -> ((byte.toInt() ushr bit) and 1) != 0 } }

    private fun bitsToBytes(bits: List<Boolean>): ByteArray =
        ByteArray(bits.size / 8) { index ->
            var value = 0
            for (bit in 0 until 8) if (bits[index * 8 + bit]) value = value or (1 shl (7 - bit))
            value.toByte()
        }

    private fun repeatEachBit(bits: List<Boolean>, count: Int): List<Boolean> =
        bits.flatMap { bit -> List(count) { bit } }

    private fun complexDivide(ar: Double, ai: Double, br: Double, bi: Double): Pair<Double, Double> {
        val denominator = br * br + bi * bi
        if (denominator < 1e-18) return Pair(0.0, 0.0)
        return Pair((ar * br + ai * bi) / denominator, (ai * br - ar * bi) / denominator)
    }

    private fun toPcm(value: Double): Short =
        (value * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()

    private fun fftReal(values: DoubleArray): Pair<DoubleArray, DoubleArray> =
        fft(values, DoubleArray(values.size), inverse = false)

    /** Iterative radix-2 FFT; inverse output is normalized by N. */
    private fun fft(inputReal: DoubleArray, inputImaginary: DoubleArray, inverse: Boolean): Pair<DoubleArray, DoubleArray> {
        val n = inputReal.size
        require(n == FFT_SIZE && n and (n - 1) == 0)
        val real = inputReal.copyOf()
        val imaginary = inputImaginary.copyOf()
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imaginary[i]; imaginary[i] = imaginary[j]; imaginary[j] = ti
            }
        }
        var length = 2
        while (length <= n) {
            val angle = (if (inverse) 2.0 else -2.0) * PI / length
            val wLenR = cos(angle)
            val wLenI = sin(angle)
            var start = 0
            while (start < n) {
                var wr = 1.0
                var wi = 0.0
                for (k in 0 until length / 2) {
                    val even = start + k
                    val odd = even + length / 2
                    val oddR = real[odd] * wr - imaginary[odd] * wi
                    val oddI = real[odd] * wi + imaginary[odd] * wr
                    real[odd] = real[even] - oddR
                    imaginary[odd] = imaginary[even] - oddI
                    real[even] += oddR
                    imaginary[even] += oddI
                    val nextWr = wr * wLenR - wi * wLenI
                    wi = wr * wLenI + wi * wLenR
                    wr = nextWr
                }
                start += length
            }
            length = length shl 1
        }
        if (inverse) for (i in 0 until n) {
            real[i] /= n
            imaginary[i] /= n
        }
        return Pair(real, imaginary)
    }
}

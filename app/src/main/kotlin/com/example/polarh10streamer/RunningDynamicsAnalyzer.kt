package com.example.polarh10streamer

import java.util.Locale
import kotlin.math.pow
import kotlin.math.sqrt

class RunningDynamicsAnalyzer {
    private var sessionStartNs: Long? = null
    private var sessionEndNs: Long? = null
    private var gravityEstimateG: Double? = null
    private var smoothedImpactG = 0.0
    private var previous2: DetectorPoint? = null
    private var previous1: DetectorPoint? = null
    private var lastStepNs: Long? = null

    private val allStepTimesNs = mutableListOf<Long>()
    private val recentStepTimesNs = ArrayDeque<Long>()
    private val minuteBuckets = linkedMapOf<Int, MinuteAccumulator>()
    private var totalSquaredDynamicG = 0.0
    private var totalSamples = 0L
    private var peakImpactSumG = 0.0
    private var peakImpactCount = 0

    fun reset() {
        sessionStartNs = null
        sessionEndNs = null
        gravityEstimateG = null
        smoothedImpactG = 0.0
        previous2 = null
        previous1 = null
        lastStepNs = null
        allStepTimesNs.clear()
        recentStepTimesNs.clear()
        minuteBuckets.clear()
        totalSquaredDynamicG = 0.0
        totalSamples = 0
        peakImpactSumG = 0.0
        peakImpactCount = 0
    }

    fun addSample(timestampNs: Long, xMilliG: Int, yMilliG: Int, zMilliG: Int): RunningLiveMetrics {
        val startNs = sessionStartNs ?: timestampNs.also { sessionStartNs = it }
        sessionEndNs = timestampNs

        val xG = xMilliG / 1000.0
        val yG = yMilliG / 1000.0
        val zG = zMilliG / 1000.0
        val magnitudeG = sqrt(xG * xG + yG * yG + zG * zG)
        val gravityG = gravityEstimateG ?: magnitudeG
        val updatedGravityG = gravityG + GRAVITY_ALPHA * (magnitudeG - gravityG)
        gravityEstimateG = updatedGravityG

        val dynamicG = magnitudeG - updatedGravityG
        val impactCandidateG = dynamicG.coerceAtLeast(0.0)
        smoothedImpactG += IMPACT_SMOOTHING_ALPHA * (impactCandidateG - smoothedImpactG)

        val elapsedNs = timestampNs - startNs
        val minuteIndex = (elapsedNs / NANOS_PER_MINUTE).toInt().coerceAtLeast(0)
        val bucket = minuteBuckets.getOrPut(minuteIndex) { MinuteAccumulator() }
        bucket.addSample(timestampNs, dynamicG)
        totalSquaredDynamicG += dynamicG * dynamicG
        totalSamples += 1

        detectStep(DetectorPoint(timestampNs, smoothedImpactG), bucket)
        discardOldRecentSteps(timestampNs)

        return liveMetrics()
    }

    fun finish(): RunningReport {
        val startNs = sessionStartNs
        val endNs = sessionEndNs
        if (startNs == null || endNs == null || endNs <= startNs) {
            return RunningReport.empty()
        }

        val durationSeconds = (endNs - startNs) / NANOS_PER_SECOND_DOUBLE
        val stepIntervalsSeconds = allStepTimesNs.zipWithNext { a, b ->
            (b - a) / NANOS_PER_SECOND_DOUBLE
        }
        val minuteMetrics = minuteBuckets.map { (minuteIndex, accumulator) ->
            accumulator.toMetrics(minuteIndex)
        }

        return RunningReport(
            durationSeconds = durationSeconds,
            estimatedSteps = allStepTimesNs.size,
            averageCadenceSpm = cadenceFromSteps(allStepTimesNs.size, durationSeconds),
            cadenceVariabilityPercent = coefficientOfVariation(stepIntervalsSeconds),
            dynamicRmsG = rms(totalSquaredDynamicG, totalSamples),
            averageImpactG = if (peakImpactCount > 0) peakImpactSumG / peakImpactCount else null,
            minuteMetrics = minuteMetrics
        )
    }

    private fun detectStep(point: DetectorPoint, bucket: MinuteAccumulator) {
        val a = previous2
        val b = previous1
        if (a != null && b != null) {
            val isPeak = b.valueG > a.valueG &&
                b.valueG >= point.valueG &&
                b.valueG >= MIN_STEP_PEAK_G
            if (isPeak && isPlausibleStep(b.timestampNs)) {
                allStepTimesNs.add(b.timestampNs)
                recentStepTimesNs.addLast(b.timestampNs)
                lastStepNs = b.timestampNs
                bucket.addStep(b.valueG)
                peakImpactSumG += b.valueG
                peakImpactCount += 1
            }
        }
        previous2 = b
        previous1 = point
    }

    private fun isPlausibleStep(timestampNs: Long): Boolean {
        val last = lastStepNs ?: return true
        val intervalNs = timestampNs - last
        return intervalNs in MIN_STEP_INTERVAL_NS..MAX_STEP_INTERVAL_NS
    }

    private fun discardOldRecentSteps(nowNs: Long) {
        while (recentStepTimesNs.isNotEmpty() && nowNs - recentStepTimesNs.first() > LIVE_CADENCE_WINDOW_NS) {
            recentStepTimesNs.removeFirst()
        }
    }

    private fun liveMetrics(): RunningLiveMetrics {
        val startNs = sessionStartNs
        val endNs = sessionEndNs
        val durationSeconds = if (startNs != null && endNs != null) {
            ((endNs - startNs) / NANOS_PER_SECOND_DOUBLE).coerceAtLeast(0.0)
        } else {
            0.0
        }

        val recentIntervalsSeconds = recentStepTimesNs.zipWithNext { a, b ->
            (b - a) / NANOS_PER_SECOND_DOUBLE
        }

        return RunningLiveMetrics(
            durationSeconds = durationSeconds,
            estimatedSteps = allStepTimesNs.size,
            currentCadenceSpm = cadenceFromIntervals(recentIntervalsSeconds),
            cadenceVariabilityPercent = coefficientOfVariation(recentIntervalsSeconds),
            dynamicRmsG = rms(totalSquaredDynamicG, totalSamples)
        )
    }

    private fun cadenceFromIntervals(intervalsSeconds: List<Double>): Double? {
        if (intervalsSeconds.size < 2) return null
        val averageStepSeconds = intervalsSeconds.average()
        if (averageStepSeconds <= 0.0) return null
        return 60.0 / averageStepSeconds
    }

    private fun cadenceFromSteps(steps: Int, durationSeconds: Double): Double? {
        if (steps <= 1 || durationSeconds < 10.0) return null
        return steps / (durationSeconds / 60.0)
    }

    private fun coefficientOfVariation(values: List<Double>): Double? {
        if (values.size < 3) return null
        val mean = values.average()
        if (mean <= 0.0) return null
        val variance = values.sumOf { (it - mean).pow(2.0) } / values.size
        return sqrt(variance) / mean * 100.0
    }

    private fun rms(sumSquares: Double, sampleCount: Long): Double {
        if (sampleCount <= 0) return 0.0
        return sqrt(sumSquares / sampleCount)
    }

    private data class DetectorPoint(
        val timestampNs: Long,
        val valueG: Double
    )

    private class MinuteAccumulator {
        private var firstTimestampNs: Long? = null
        private var lastTimestampNs: Long? = null
        private var sampleCount = 0L
        private var sumSquaredDynamicG = 0.0
        private var steps = 0
        private var peakImpactSumG = 0.0
        private var peakImpactCount = 0

        fun addSample(timestampNs: Long, dynamicG: Double) {
            if (firstTimestampNs == null) firstTimestampNs = timestampNs
            lastTimestampNs = timestampNs
            sampleCount += 1
            sumSquaredDynamicG += dynamicG * dynamicG
        }

        fun addStep(impactG: Double) {
            steps += 1
            peakImpactSumG += impactG
            peakImpactCount += 1
        }

        fun toMetrics(minuteIndex: Int): MinuteMetrics {
            val first = firstTimestampNs
            val last = lastTimestampNs
            val durationSeconds = if (first != null && last != null && last > first) {
                ((last - first) / NANOS_PER_SECOND_DOUBLE).coerceAtMost(60.0)
            } else {
                0.0
            }
            return MinuteMetrics(
                minuteIndex = minuteIndex,
                durationSeconds = durationSeconds,
                steps = steps,
                cadenceSpm = if (durationSeconds >= 5.0) steps / (durationSeconds / 60.0) else null,
                dynamicRmsG = if (sampleCount > 0) sqrt(sumSquaredDynamicG / sampleCount) else 0.0,
                impactG = if (peakImpactCount > 0) peakImpactSumG / peakImpactCount else null
            )
        }
    }

    companion object {
        private const val NANOS_PER_SECOND_DOUBLE = 1_000_000_000.0
        private const val NANOS_PER_MINUTE = 60_000_000_000L
        private const val GRAVITY_ALPHA = 0.01
        private const val IMPACT_SMOOTHING_ALPHA = 0.35
        private const val MIN_STEP_PEAK_G = 0.18
        private const val MIN_STEP_INTERVAL_NS = 240_000_000L
        private const val MAX_STEP_INTERVAL_NS = 1_200_000_000L
        private const val LIVE_CADENCE_WINDOW_NS = 10_000_000_000L
    }
}

data class RunningLiveMetrics(
    val durationSeconds: Double,
    val estimatedSteps: Int,
    val currentCadenceSpm: Double?,
    val cadenceVariabilityPercent: Double?,
    val dynamicRmsG: Double
) {
    fun format(): String {
        val cadence = currentCadenceSpm?.let { String.format(Locale.US, "%.0f spm", it) } ?: "-- spm"
        val variability = cadenceVariabilityPercent?.let { String.format(Locale.US, "%.1f%%", it) } ?: "--"
        return "Run: ${formatDuration(durationSeconds)} | cadence $cadence | steps $estimatedSteps | RMS ${dynamicRmsG.oneDecimalG()} | variability $variability"
    }
}

data class RunningReport(
    val durationSeconds: Double,
    val estimatedSteps: Int,
    val averageCadenceSpm: Double?,
    val cadenceVariabilityPercent: Double?,
    val dynamicRmsG: Double,
    val averageImpactG: Double?,
    val minuteMetrics: List<MinuteMetrics>
) {
    fun summaryText(): String {
        val cadence = averageCadenceSpm?.let { String.format(Locale.US, "%.0f spm", it) } ?: "-- spm"
        val variability = cadenceVariabilityPercent?.let { String.format(Locale.US, "%.1f%%", it) } ?: "--"
        val impact = averageImpactG?.oneDecimalG() ?: "-- g"
        return """
            Duration: ${formatDuration(durationSeconds)}
            Estimated steps: ${String.format(Locale.US, "%,d", estimatedSteps)}
            Average cadence: $cadence
            Cadence variability: $variability
            Dynamic acceleration RMS: ${dynamicRmsG.oneDecimalG()}
            Impact proxy: $impact
        """.trimIndent()
    }

    fun minuteTableText(): String {
        if (minuteMetrics.isEmpty()) return "No minute trend data yet."
        return buildString {
            appendLine("Minute | Cadence | RMS | Impact")
            minuteMetrics.forEach { metric ->
                val cadence = metric.cadenceSpm?.let { String.format(Locale.US, "%.0f", it) } ?: "--"
                val impact = metric.impactG?.oneDecimalG() ?: "--"
                appendLine(
                    String.format(
                        Locale.US,
                        "%6d | %7s | %s | %s",
                        metric.minuteIndex + 1,
                        cadence,
                        metric.dynamicRmsG.oneDecimalG(),
                        impact
                    )
                )
            }
        }.trimEnd()
    }

    companion object {
        fun empty(): RunningReport =
            RunningReport(
                durationSeconds = 0.0,
                estimatedSteps = 0,
                averageCadenceSpm = null,
                cadenceVariabilityPercent = null,
                dynamicRmsG = 0.0,
                averageImpactG = null,
                minuteMetrics = emptyList()
            )
    }
}

data class MinuteMetrics(
    val minuteIndex: Int,
    val durationSeconds: Double,
    val steps: Int,
    val cadenceSpm: Double?,
    val dynamicRmsG: Double,
    val impactG: Double?
)

fun formatDuration(durationSeconds: Double): String {
    val totalSeconds = durationSeconds.toLong().coerceAtLeast(0L)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}

private fun Double.oneDecimalG(): String = String.format(Locale.US, "%.2f g", this)

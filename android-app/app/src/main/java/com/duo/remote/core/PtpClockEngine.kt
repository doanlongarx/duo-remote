package com.duo.remote.core

import android.os.Process
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToLong

data class PtpClockStats(
    val locked: Boolean = false,
    val offsetUs: Long = 0L,
    val rttUs: Long = 0L,
    val skewPpm: Int = 0,
    val sampleCount: Int = 0
)

/**
 * Microsecond PTP/NTP Clock Discipline Engine (UDP :19844).
 * Uses System.nanoTime() / 1000L (CLOCK_MONOTONIC) — the EXACT same clock base as
 * AudioTrack.getTimestamp(AudioTimestamp).nanoTime — so hardware DAC timestamps map directly
 * onto the Host's monotonic timeline within ±100–250 µs and track crystal oscillator skew (ppm).
 */
class PtpClockEngine {
    companion object {
        const val PTP_PORT = 19844
        const val PTP_REQ_MAGIC = 0x50545051 // "PTPQ"
        const val PTP_RES_MAGIC = 0x50545052 // "PTPR"
        private const val WINDOW_SIZE = 24
        private const val STEP_THRESHOLD_US = 6_000.0
        private const val STEP_CONSENSUS_COUNT = 3
        private const val STEP_CONSENSUS_SPREAD_US = 4_000L
        private const val MIN_SKEW_SPAN_US = 45_000_000.0 // 45s minimum span before estimating crystal skew
        private const val MAX_CRYSTAL_SKEW = 0.00008 // ±80 ppm physical crystal bound
    }

    private data class PtpSample(
        val localUs: Long,
        val offsetUs: Long,
        val rttUs: Long
    )

    private val lock = Object()
    private val sleepMonitor = Object()
    private val samples = ArrayDeque<PtpSample>(WINDOW_SIZE + 2)
    private val pendingStepSamples = ArrayList<PtpSample>(STEP_CONSENSUS_COUNT + 1)
    private var bestRttUs: Long = Long.MAX_VALUE
    private var refLocalUs: Long = 0L
    private var baseOffsetUs: Double = 0.0
    private var skewSlope: Double = 0.0 // dimensionless (e.g. 25e-6 = 25 ppm)
    private var skewAnchorLocalUs: Long = 0L
    private var skewAnchorOffsetUs: Double = 0.0
    private val burstRemaining = java.util.concurrent.atomic.AtomicInteger(0)

    @Volatile
    var stats: PtpClockStats = PtpClockStats()
        private set

    @Volatile
    private var clientRunning = false
    private var clientThread: Thread? = null

    fun isUdpClientRunning(): Boolean = clientRunning

    @Volatile
    private var serverRunning = false
    private var serverSocket: DatagramSocket? = null
    private var serverThread: Thread? = null

    fun localMonoUs(): Long = System.nanoTime() / 1000L

    fun monoNsToHostUs(monoNs: Long): Long {
        val localUs = monoNs / 1000L
        return synchronized(lock) {
            if (!stats.locked) {
                localUs
            } else {
                val dt = (localUs - refLocalUs).toDouble()
                localUs + (baseOffsetUs + skewSlope * dt).roundToLong()
            }
        }
    }

    fun hostNowUs(): Long = monoNsToHostUs(System.nanoTime())

    fun startClient(hostIp: String, port: Int = PTP_PORT) {
        stopClient()
        if (hostIp.isBlank()) return
        synchronized(lock) {
            samples.clear()
            pendingStepSamples.clear()
            bestRttUs = Long.MAX_VALUE
            refLocalUs = 0L
            baseOffsetUs = 0.0
            skewSlope = 0.0
            skewAnchorLocalUs = 0L
            skewAnchorOffsetUs = 0.0
            stats = PtpClockStats()
        }
        burstRemaining.set(24)
        clientRunning = true
        clientThread = Thread({
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
            val sock = runCatching { DatagramSocket().apply { soTimeout = 350 } }.getOrNull()
                ?: return@Thread
            val addr = runCatching { InetAddress.getByName(hostIp) }.getOrNull() ?: run {
                sock.close()
                return@Thread
            }
            var seq = 1
            val reqBuf = ByteArray(16)
            val resBuf = ByteArray(64)
            try {
                while (clientRunning) {
                    val t1 = localMonoUs()
                    val bbReq = ByteBuffer.wrap(reqBuf).order(ByteOrder.BIG_ENDIAN)
                    bbReq.putInt(PTP_REQ_MAGIC)
                    bbReq.putInt(seq)
                    bbReq.putLong(t1)
                    runCatching {
                        sock.send(DatagramPacket(reqBuf, 16, addr, port))
                        val rxPkt = DatagramPacket(resBuf, resBuf.size)
                        sock.receive(rxPkt)
                        val t4 = localMonoUs()
                        if (rxPkt.length >= 32) {
                            val bb = ByteBuffer.wrap(resBuf, 0, rxPkt.length).order(ByteOrder.BIG_ENDIAN)
                            val magic = bb.int
                            val rxSeq = bb.int
                            val rxT1 = bb.long
                            val t2 = bb.long
                            val t3 = bb.long
                            if (magic == PTP_RES_MAGIC && rxSeq == seq && rxT1 == t1) {
                                val rtt = (t4 - t1) - (t3 - t2)
                                if (rtt in 20L..35_000L) {
                                    val offset = ((t2 - t1) + (t3 - t4)) / 2L
                                    recordSample(t4, offset, rtt)
                                }
                            }
                        }
                    }.onFailure { err ->
                        if (err !is SocketTimeoutException) {
                            Thread.sleep(150L)
                        }
                    }
                    seq++
                    val sleepMs = if (burstRemaining.getAndUpdate { if (it > 0) it - 1 else 0 } > 0) {
                        25L
                    } else {
                        650L
                    }
                    synchronized(sleepMonitor) {
                        if (clientRunning && burstRemaining.get() == 0) {
                            sleepMonitor.wait(sleepMs)
                        } else if (clientRunning) {
                            sleepMonitor.wait(25L)
                        }
                    }
                }
            } catch (_: InterruptedException) {
                // clean exit
            } finally {
                runCatching { sock.close() }
            }
        }, "DUO-PTP-Client").apply {
            isDaemon = true
            start()
        }
    }

    fun stopClient() {
        clientRunning = false
        synchronized(sleepMonitor) { sleepMonitor.notifyAll() }
        clientThread?.interrupt()
        clientThread = null
    }

    fun triggerBurstRecalibration(hostIp: String, port: Int = PTP_PORT) {
        if (!clientRunning && hostIp.isNotBlank()) {
            startClient(hostIp, port)
            return
        }
        // Wake running client immediately and burst 16 low-latency probes (recovers CPU Doze steps in <400ms)
        burstRemaining.set(16)
        synchronized(sleepMonitor) { sleepMonitor.notifyAll() }
    }

    /**
     * Also accept fallback WebSocket microsecond estimates when UDP :19844 isn't direct (e.g. Cloud WAN).
     */
    fun recordWsEstimate(clientT4Us: Long, offsetUs: Long, rttUs: Long) {
        if (rttUs in 10L..120_000L) {
            recordSample(clientT4Us, offsetUs, rttUs)
        }
    }

    internal fun recordSampleForTest(localUs: Long, offsetUs: Long, rttUs: Long) {
        recordSample(localUs, offsetUs, rttUs)
    }

    private fun recordSample(localUs: Long, offsetUs: Long, rttUs: Long) {
        synchronized(lock) {
            if (samples.isEmpty()) {
                resetWindowLocked(listOf(PtpSample(localUs, offsetUs, rttUs)))
                return
            }

            // Prefer clean low-RTT samples even on bootstrap so a Wi-Fi spike never seeds a 60ms offset
            if (samples.size == 1 && rttUs < bestRttUs / 2L) {
                resetWindowLocked(listOf(PtpSample(localUs, offsetUs, rttUs)))
                return
            }

            // Detect real clock step (e.g. Android CLOCK_MONOTONIC paused during CPU Doze/deep sleep):
            // Never freeze permanently! After 3 consecutive clean-RTT samples agree within ±4ms, reset cleanly.
            val predicted = baseOffsetUs + skewSlope * (localUs - refLocalUs).toDouble()
            val stepDiff = abs(offsetUs - predicted)
            if (samples.size >= 4 && stepDiff > STEP_THRESHOLD_US) {
                if (rttUs <= 25_000L) {
                    if (pendingStepSamples.isNotEmpty() &&
                        abs(offsetUs - pendingStepSamples.last().offsetUs) > STEP_CONSENSUS_SPREAD_US
                    ) {
                        pendingStepSamples.clear()
                    }
                    pendingStepSamples.add(PtpSample(localUs, offsetUs, rttUs))
                    if (pendingStepSamples.size >= STEP_CONSENSUS_COUNT) {
                        val minOff = pendingStepSamples.minOf { it.offsetUs }
                        val maxOff = pendingStepSamples.maxOf { it.offsetUs }
                        if (maxOff - minOff <= STEP_CONSENSUS_SPREAD_US) {
                            val accepted = ArrayList(pendingStepSamples)
                            val deltaUs = (offsetUs - predicted).roundToLong()
                            pendingStepSamples.clear()
                            resetWindowLocked(accepted)
                            runCatching {
                                DuoLogger.info(
                                    "audio",
                                    "PTP clock step recovered (${deltaUs}us)",
                                    "rtt=${rttUs}us newOffset=${stats.offsetUs}us"
                                )
                            }
                        } else {
                            pendingStepSamples.removeAt(0)
                        }
                    }
                }
                return
            }
            pendingStepSamples.clear()

            // Decay bestRttUs slightly so slow Wi-Fi route changes never lock out updates forever
            bestRttUs = minOf(rttUs, (bestRttUs * 1.005).toLong().coerceAtLeast(100L))
            val spikeThreshold = maxOf((bestRttUs * 22L) / 10L, bestRttUs + 1500L)
            if (rttUs > spikeThreshold && samples.size >= 4) {
                return
            }

            samples.addLast(PtpSample(localUs, offsetUs, rttUs))
            while (samples.size > WINDOW_SIZE) samples.removeFirst()

            // Min-RTT NTP Clock Filter (RFC 5905): use median of lowest-RTT subset to reject Wi-Fi queue jitter
            val topK = (samples.size / 3).coerceIn(1, 5)
            val lowestRtt = samples.sortedBy { it.rttUs }.take(topK)
            val sortedOff = lowestRtt.map { it.offsetUs.toDouble() }.sorted()
            val mid = sortedOff.size / 2
            val filteredOffset = if (sortedOff.size % 2 == 1) {
                sortedOff[mid]
            } else {
                (sortedOff[mid - 1] + sortedOff[mid]) * 0.5
            }
            val latestLow = lowestRtt.maxByOrNull { it.localUs } ?: samples.last()

            // Estimate crystal skew ONLY over long baselines (>= 45s) to avoid Wi-Fi jitter false slopes
            if (skewAnchorLocalUs == 0L) {
                skewAnchorLocalUs = latestLow.localUs
                skewAnchorOffsetUs = filteredOffset
                skewSlope = 0.0
            } else {
                val spanUs = (latestLow.localUs - skewAnchorLocalUs).toDouble()
                if (spanUs >= MIN_SKEW_SPAN_US) {
                    val rawSlope = ((filteredOffset - skewAnchorOffsetUs) / spanUs)
                        .coerceIn(-MAX_CRYSTAL_SKEW, MAX_CRYSTAL_SKEW)
                    skewSlope = skewSlope * 0.7 + rawSlope * 0.3
                }
            }

            refLocalUs = latestLow.localUs
            baseOffsetUs = filteredOffset

            val curOffset = (baseOffsetUs + skewSlope * (localUs - refLocalUs).toDouble()).roundToLong()
            stats = PtpClockStats(
                locked = true,
                offsetUs = curOffset,
                rttUs = bestRttUs,
                skewPpm = (skewSlope * 1_000_000.0).roundToLong().toInt(),
                sampleCount = samples.size
            )
        }
    }

    private fun resetWindowLocked(initial: List<PtpSample>) {
        samples.clear()
        pendingStepSamples.clear()
        for (s in initial) samples.addLast(s)
        val best = samples.minByOrNull { it.rttUs } ?: samples.last()
        bestRttUs = best.rttUs
        refLocalUs = best.localUs
        baseOffsetUs = best.offsetUs.toDouble()
        skewSlope = 0.0
        skewAnchorLocalUs = best.localUs
        skewAnchorOffsetUs = best.offsetUs.toDouble()
        stats = PtpClockStats(
            locked = true,
            offsetUs = best.offsetUs,
            rttUs = best.rttUs,
            skewPpm = 0,
            sampleCount = samples.size
        )
    }

    fun startStandbyServer(port: Int = PTP_PORT) {
        if (serverRunning) return
        serverRunning = true
        serverThread = Thread({
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
            val sock = runCatching { DatagramSocket(port).apply { reuseAddress = true } }.getOrNull() ?: run {
                serverRunning = false
                return@Thread
            }
            serverSocket = sock
            val rx = ByteArray(64)
            val tx = ByteArray(36)
            while (serverRunning) {
                val ok = runCatching {
                    val pkt = DatagramPacket(rx, rx.size)
                    sock.receive(pkt)
                    val t2 = localMonoUs()
                    if (pkt.length >= 16) {
                        val bb = ByteBuffer.wrap(rx, 0, pkt.length).order(ByteOrder.BIG_ENDIAN)
                        if (bb.int == PTP_REQ_MAGIC) {
                            val seq = bb.int
                            val t1 = bb.long
                            val out = ByteBuffer.wrap(tx).order(ByteOrder.BIG_ENDIAN)
                            out.putInt(PTP_RES_MAGIC)
                            out.putInt(seq)
                            out.putLong(t1)
                            out.putLong(t2)
                            out.putLong(localMonoUs())
                            out.putInt(0)
                            sock.send(DatagramPacket(tx, 36, pkt.address, pkt.port))
                        }
                    }
                    true
                }.getOrDefault(false)
                if (!ok && serverRunning) break
            }
            runCatching { sock.close() }
        }, "DUO-PTP-Server").apply {
            isDaemon = true
            start()
        }
    }

    fun stopStandbyServer() {
        serverRunning = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        serverThread?.interrupt()
        serverThread = null
    }

    fun release() {
        stopClient()
        stopStandbyServer()
    }
}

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
        private const val WINDOW_SIZE = 16
    }

    private data class PtpSample(
        val localUs: Long,
        val offsetUs: Long,
        val rttUs: Long
    )

    private val lock = Object()
    private val samples = ArrayDeque<PtpSample>(WINDOW_SIZE + 2)
    private var bestRttUs: Long = Long.MAX_VALUE
    private var refLocalUs: Long = 0L
    private var baseOffsetUs: Double = 0.0
    private var skewSlope: Double = 0.0 // dimensionless (e.g. 25e-6 = 25 ppm)

    @Volatile
    var stats: PtpClockStats = PtpClockStats()
        private set

    @Volatile
    private var clientRunning = false
    private var clientThread: Thread? = null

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
            bestRttUs = Long.MAX_VALUE
            refLocalUs = 0L
            baseOffsetUs = 0.0
            skewSlope = 0.0
            stats = PtpClockStats()
        }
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
            var burstRemaining = 24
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
                    val sleepMs = if (burstRemaining > 0) {
                        burstRemaining--
                        25L
                    } else {
                        650L
                    }
                    Thread.sleep(sleepMs)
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
        clientThread?.interrupt()
        clientThread = null
    }

    fun triggerBurstRecalibration(hostIp: String, port: Int = PTP_PORT) {
        if (!clientRunning && hostIp.isNotBlank()) {
            startClient(hostIp, port)
        }
    }

    /**
     * Also accept fallback WebSocket microsecond estimates when UDP :19844 isn't direct (e.g. Cloud WAN).
     */
    fun recordWsEstimate(clientT4Us: Long, offsetUs: Long, rttUs: Long) {
        if (rttUs in 10L..120_000L) {
            recordSample(clientT4Us, offsetUs, rttUs)
        }
    }

    private fun recordSample(localUs: Long, offsetUs: Long, rttUs: Long) {
        synchronized(lock) {
            if (samples.isEmpty()) {
                bestRttUs = rttUs
                refLocalUs = localUs
                baseOffsetUs = offsetUs.toDouble()
                skewSlope = 0.0
                samples.addLast(PtpSample(localUs, offsetUs, rttUs))
                stats = PtpClockStats(
                    locked = true,
                    offsetUs = offsetUs,
                    rttUs = rttUs,
                    skewPpm = 0,
                    sampleCount = 1
                )
                return
            }

            // Prefer clean low-RTT samples even on bootstrap so a Wi-Fi spike never seeds a 60ms offset
            if (samples.size == 1 && rttUs < bestRttUs / 2L) {
                samples.clear()
                bestRttUs = rttUs
                refLocalUs = localUs
                baseOffsetUs = offsetUs.toDouble()
                skewSlope = 0.0
                samples.addLast(PtpSample(localUs, offsetUs, rttUs))
                stats = PtpClockStats(
                    locked = true,
                    offsetUs = offsetUs,
                    rttUs = rttUs,
                    skewPpm = 0,
                    sampleCount = 1
                )
                return
            }

            // Decay bestRttUs slightly so slow Wi-Fi route changes never lock out updates forever
            bestRttUs = minOf(rttUs, (bestRttUs * 1.005).toLong().coerceAtLeast(100L))
            val spikeThreshold = maxOf((bestRttUs * 20L) / 10L, bestRttUs + 1200L)
            if (rttUs > spikeThreshold && samples.size >= 3) {
                return
            }

            // Reject massive isolated clock outlier (> 8ms step when already tightly locked)
            val predicted = baseOffsetUs + skewSlope * (localUs - refLocalUs).toDouble()
            if (samples.size >= 8 && abs(offsetUs - predicted) > 8_000.0) {
                return
            }

            samples.addLast(PtpSample(localUs, offsetUs, rttUs))
            while (samples.size > WINDOW_SIZE) samples.removeFirst()

            // Inverse-RTT weighted linear regression: offset(t) = base + slope * (t - ref)
            val n = samples.size
            if (n < 4) {
                val best = samples.minByOrNull { it.rttUs } ?: samples.last()
                refLocalUs = best.localUs
                baseOffsetUs = best.offsetUs.toDouble()
                skewSlope = 0.0
            } else {
                val newRef = samples.first().localUs
                var sumW = 0.0
                var sumX = 0.0
                var sumY = 0.0
                for (s in samples) {
                    val w = 1.0 / (s.rttUs.toDouble().coerceAtLeast(80.0))
                    val x = (s.localUs - newRef).toDouble()
                    val y = s.offsetUs.toDouble()
                    sumW += w
                    sumX += w * x
                    sumY += w * y
                }
                val meanX = sumX / sumW
                val meanY = sumY / sumW
                var num = 0.0
                var den = 0.0
                for (s in samples) {
                    val w = 1.0 / (s.rttUs.toDouble().coerceAtLeast(80.0))
                    val dx = (s.localUs - newRef).toDouble() - meanX
                    val dy = s.offsetUs.toDouble() - meanY
                    num += w * dx * dy
                    den += w * dx * dx
                }
                val rawSlope = if (den > 1e9 && n >= 6) (num / den).coerceIn(-0.0005, 0.0005) else 0.0
                refLocalUs = newRef
                skewSlope = rawSlope
                baseOffsetUs = meanY - rawSlope * meanX
            }

            val curOffset = (baseOffsetUs + skewSlope * (localUs - refLocalUs).toDouble()).roundToLong()
            stats = PtpClockStats(
                locked = true,
                offsetUs = curOffset,
                rttUs = bestRttUs,
                skewPpm = (skewSlope * 1_000_000.0).roundToLong().toInt(),
                sampleCount = n
            )
        }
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

package com.duo.remote.media

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin 2D Acoustic Localization, Direction & Multi-Device BeepBeep Trilateration Solver.
 * Mirrors `windows-app/src/audio/acousticTrilateration.ts` identically so Windows Host and
 * Android Host produce identical 2D (x, y) layouts and directional speaker roles.
 */
object AcousticTrilateration {

    data class PeerGeometryInput(
        val deviceId: String,
        val name: String,
        val distanceM: Double,
        val distLM: Double? = null,
        val distRM: Double? = null,
        val prevX: Double? = null,
        val prevY: Double? = null,
        val hasManualPrior: Boolean = false
    )

    data class PairwiseEdge(
        val idA: String,
        val idB: String,
        val distanceM: Double,
        val weight: Double = 1.0
    )

    data class SolvedPeerPosition(
        val deviceId: String,
        val name: String,
        val xMeters: Double,
        val yMeters: Double,
        val distanceM: Double,
        val azimuthDeg: Int,
        val role: String,
        val method: String // "trilateration_2d" | "stereo_tdoa" | "distance_only"
    )

    data class Layout2DResult(
        val positions: List<SolvedPeerPosition>,
        val solvedByTrilateration: Boolean,
        val anchorCount: Int,
        val pairwiseCount: Int,
        val rmsErrorCm: Double,
        val estimatedBaselineM: Double
    )

    private data class EigenResult(val values: DoubleArray, val vectors: Array<DoubleArray>)

    private fun symmetricJacobiEigen(mat: Array<DoubleArray>): EigenResult {
        val n = mat.size
        val a = Array(n) { i -> mat[i].copyOf() }
        val v = Array(n) { i -> DoubleArray(n) { j -> if (i == j) 1.0 else 0.0 } }

        for (iter in 0 until 120) {
            var p = 0
            var q = 1
            var maxOff = 0.0
            for (i in 0 until n) {
                for (j in i + 1 until n) {
                    val av = abs(a[i][j])
                    if (av > maxOff) {
                        maxOff = av
                        p = i
                        q = j
                    }
                }
            }
            if (maxOff < 1e-11) break

            val app = a[p][p]
            val aqq = a[q][q]
            val apq = a[p][q]
            val tau = (aqq - app) / (2.0 * apq)
            val t = if (tau >= 0.0) 1.0 / (tau + sqrt(1.0 + tau * tau)) else -1.0 / (-tau + sqrt(1.0 + tau * tau))
            val c = 1.0 / sqrt(1.0 + t * t)
            val s = t * c

            a[p][p] = app - t * apq
            a[q][q] = aqq + t * apq
            a[p][q] = 0.0
            a[q][p] = 0.0

            for (k in 0 until n) {
                if (k == p || k == q) continue
                val akp = a[k][p]
                val akq = a[k][q]
                a[k][p] = c * akp - s * akq
                a[p][k] = a[k][p]
                a[k][q] = s * akp + c * akq
                a[q][k] = a[k][q]
            }
            for (k in 0 until n) {
                val vkp = v[k][p]
                val vkq = v[k][q]
                v[k][p] = c * vkp - s * vkq
                v[k][q] = s * vkp + c * vkq
            }
        }

        val order = (0 until n).sortedByDescending { a[it][it] }
        return EigenResult(
            values = DoubleArray(n) { idx -> a[order[idx]][order[idx]] },
            vectors = Array(n) { colIdx -> DoubleArray(n) { row -> v[row][order[colIdx]] } }
        )
    }

    private fun completeDistanceMatrix(n: Int, dist: Array<DoubleArray>): Array<DoubleArray> {
        val out = Array(n) { i -> dist[i].copyOf() }
        for (i in 0 until n) out[i][i] = 0.0
        val sp = Array(n) { i -> DoubleArray(n) { j -> if (i == j) 0.0 else if (out[i][j] > 0.0) out[i][j] else 1e9 } }
        for (k in 0 until n) {
            for (i in 0 until n) {
                for (j in 0 until n) {
                    if (sp[i][k] + sp[k][j] < sp[i][j]) sp[i][j] = sp[i][k] + sp[k][j]
                }
            }
        }
        for (i in 0 until n) {
            for (j in i + 1 until n) {
                if (out[i][j] <= 0.0) {
                    val est = if (sp[i][j] < 1e8) sp[i][j] * 0.85 else 1.5
                    out[i][j] = est
                    out[j][i] = est
                }
            }
        }
        return out
    }

    private fun classicalMds2D(distMat: Array<DoubleArray>): Triple<Array<DoubleArray>, Double, Double> {
        val n = distMat.size
        val d2 = Array(n) { i -> DoubleArray(n) { j -> distMat[i][j] * distMat[i][j] } }
        val rowMean = DoubleArray(n) { i -> d2[i].sum() / n }
        val grandMean = rowMean.sum() / n
        val b = Array(n) { i -> DoubleArray(n) { j -> -0.5 * (d2[i][j] - rowMean[i] - rowMean[j] + grandMean) } }
        val eig = symmetricJacobiEigen(b)
        val l1 = max(0.0, eig.values.getOrElse(0) { 0.0 })
        val l2 = max(0.0, eig.values.getOrElse(1) { 0.0 })
        val s1 = sqrt(l1)
        val s2 = sqrt(l2)
        val raw = Array(n) { i ->
            doubleArrayOf(
                s1 * (eig.vectors.getOrNull(0)?.get(i) ?: 0.0),
                s2 * (eig.vectors.getOrNull(1)?.get(i) ?: 0.0)
            )
        }
        val hx = raw[0][0]
        val hy = raw[0][1]
        val shifted = Array(n) { i -> doubleArrayOf(raw[i][0] - hx, raw[i][1] - hy) }
        return Triple(shifted, l1, l2)
    }

    private data class EdgeIdx(val i: Int, val j: Int, val d: Double, val w: Double)

    private fun refineTrilateration2D(
        initial: Array<DoubleArray>,
        edges: List<EdgeIdx>
    ): Pair<Array<DoubleArray>, Double> {
        val n = initial.size
        val pts = Array(n) { i -> initial[i].copyOf() }
        pts[0][0] = 0.0
        pts[0][1] = 0.0

        var maxY = 0.0
        for (i in 1 until n) maxY = max(maxY, abs(pts[i][1]))
        if (maxY < 1e-4) {
            for (i in 1 until n) pts[i][1] = (if (i % 2 == 0) 1.0 else -1.0) * 0.15
        }

        fun energy(p: Array<DoubleArray>): Double {
            var e = 0.0
            for (ed in edges) {
                val err = hypot(p[ed.i][0] - p[ed.j][0], p[ed.i][1] - p[ed.j][1]) - ed.d
                e += ed.w * err * err
            }
            return e
        }

        var curE = energy(pts)
        var step = 0.55
        for (iter in 0 until 160) {
            val gx = DoubleArray(n)
            val gy = DoubleArray(n)
            val wSum = DoubleArray(n)
            for (ed in edges) {
                val dx = pts[ed.i][0] - pts[ed.j][0]
                val dy = pts[ed.i][1] - pts[ed.j][1]
                val dist = hypot(dx, dy)
                if (dist < 1e-6) continue
                val f = (ed.w * (dist - ed.d)) / dist
                gx[ed.i] += f * dx
                gy[ed.i] += f * dy
                gx[ed.j] -= f * dx
                gy[ed.j] -= f * dy
                wSum[ed.i] += ed.w
                wSum[ed.j] += ed.w
            }
            val cand = Array(n) { i -> pts[i].copyOf() }
            var maxMove = 0.0
            for (i in 1 until n) {
                if (wSum[i] <= 0.0) continue
                val mx = (step * gx[i]) / wSum[i]
                val my = (step * gy[i]) / wSum[i]
                cand[i][0] -= mx
                cand[i][1] -= my
                maxMove = max(maxMove, hypot(mx, my))
            }
            val nextE = energy(cand)
            if (nextE <= curE) {
                for (i in 1 until n) {
                    pts[i][0] = cand[i][0]
                    pts[i][1] = cand[i][1]
                }
                curE = nextE
                step = min(0.85, step * 1.05)
                if (maxMove < 1e-5) break
            } else {
                step *= 0.5
                if (step < 1e-4) break
            }
        }

        var sqErr = 0.0
        var totalW = 0.0
        for (ed in edges) {
            val err = hypot(pts[ed.i][0] - pts[ed.j][0], pts[ed.i][1] - pts[ed.j][1]) - ed.d
            sqErr += ed.w * err * err
            totalW += ed.w
        }
        val rms = if (totalW > 0.0) sqrt(sqErr / totalW) else 0.0
        return pts to rms
    }

    private fun solveSinglePeerStereo(
        peer: PeerGeometryInput,
        baselineM: Double,
        hostOrientation: String
    ): Triple<Double, Double, String> {
        val d = peer.distanceM.coerceIn(SpatialAudioEngine.MIN_DISTANCE_M, SpatialAudioEngine.MAX_DISTANCE_M)
        val dL = peer.distLM
        val dR = peer.distRM
        val hasStereo = dL != null && dR != null && dL > 0.05 && dR > 0.05 && abs(dL - dR) <= max(0.28, baselineM * 1.1)
        if (hasStereo && dL != null && dR != null) {
            val rawAxis = ((dL * dL - dR * dR) / (2.0 * baselineM)).coerceIn(-d, d)
            val orthoMag = sqrt(max(0.0, d * d - rawAxis * rawAxis))
            if (hostOrientation == "portrait") {
                val y = -rawAxis
                val xSign = if ((peer.prevX ?: 0.0) < -0.15) -1.0 else 1.0
                return Triple(xSign * orthoMag, y, "stereo_tdoa")
            }
            val ySign = if (peer.hasManualPrior && (peer.prevY ?: 0.0) < -0.25) -1.0 else 1.0
            return Triple(rawAxis, ySign * orthoMag, "stereo_tdoa")
        }
        val px = peer.prevX?.takeIf { it.isFinite() } ?: 0.0
        val py = peer.prevY?.takeIf { it.isFinite() } ?: 1.0
        val cur = hypot(px, py)
        if (cur < 1e-4) return Triple(0.0, d, "distance_only")
        return Triple((px / cur) * d, (py / cur) * d, "distance_only")
    }

    fun solveSpatialLayout2D(
        hostId: String,
        peers: List<PeerGeometryInput>,
        pairwiseDistances: List<PairwiseEdge>,
        hostOrientation: String = "landscape",
        defaultStereoBaselineM: Double = if (hostOrientation == "landscape") 0.28 else 0.18
    ): Layout2DResult {
        val validPeers = peers.filter { it.distanceM.isFinite() && it.distanceM >= SpatialAudioEngine.MIN_DISTANCE_M }
        if (validPeers.isEmpty()) {
            return Layout2DResult(emptyList(), false, 1, 0, 0.0, defaultStereoBaselineM)
        }

        val nodeIds = listOf(hostId) + validPeers.map { it.deviceId }
        val idToIdx = nodeIds.withIndex().associate { it.value to it.index }
        val n = nodeIds.size

        val distMat = Array(n) { DoubleArray(n) }
        val edges = mutableListOf<EdgeIdx>()
        for (idx in validPeers.indices) {
            val pIdx = idx + 1
            val d = validPeers[idx].distanceM.coerceIn(SpatialAudioEngine.MIN_DISTANCE_M, SpatialAudioEngine.MAX_DISTANCE_M)
            distMat[0][pIdx] = d
            distMat[pIdx][0] = d
            edges.add(EdgeIdx(0, pIdx, d, 2.0))
        }

        var pairwiseCount = 0
        val seenPairs = HashSet<String>()
        for (edge in pairwiseDistances) {
            if (!edge.distanceM.isFinite() || edge.distanceM < 0.08 || edge.distanceM > 15.0) continue
            val ia = idToIdx[edge.idA] ?: continue
            val ib = idToIdx[edge.idB] ?: continue
            if (ia == ib || ia == 0 || ib == 0) continue
            val lo = min(ia, ib)
            val hi = max(ia, ib)
            val key = "$lo:$hi"
            if (!seenPairs.add(key)) continue
            distMat[lo][hi] = edge.distanceM
            distMat[hi][lo] = edge.distanceM
            edges.add(EdgeIdx(lo, hi, edge.distanceM, edge.weight))
            pairwiseCount++
        }

        if (n >= 3 && pairwiseCount >= 1) {
            val fullMat = completeDistanceMatrix(n, distMat)
            val (mdsCoords, l1, l2) = classicalMds2D(fullMat)
            val nonCollinear = l1 > 1e-3 && (l2 / l1) > 0.008
            val (refined, rmsErr) = refineTrilateration2D(mdsCoords, edges)

            var spanX = 0.0
            var spanY = 0.0
            for (i in 1 until n) {
                spanX = max(spanX, abs(refined[i][0]))
                spanY = max(spanY, abs(refined[i][1]))
            }
            val is2D = (nonCollinear || (spanX > 0.12 && spanY > 0.12)) && rmsErr < 0.35

            if (is2D) {
                data class StereoObs(val u: Double, val v: Double, val s: Double, val d: Double)
                val obs = mutableListOf<StereoObs>()
                for (idx in validPeers.indices) {
                    val p = validPeers[idx]
                    val dL = p.distLM
                    val dR = p.distRM
                    if (dL != null && dR != null && dL > 0.05 && dR > 0.05 && abs(dL - dR) <= 0.35) {
                        val u = refined[idx + 1][0]
                        val v = refined[idx + 1][1]
                        obs.add(StereoObs(u, v, (dL * dL - dR * dR) / 2.0, p.distanceM))
                    }
                }

                var aligned = Array(n) { i -> refined[i].copyOf() }
                var estBaseline = defaultStereoBaselineM

                if (obs.size >= 2) {
                    var a11 = 0.0; var a12 = 0.0; var a22 = 0.0; var b1 = 0.0; var b2 = 0.0
                    for (o in obs) {
                        val wt = 1.0 / max(0.5, o.d * o.d)
                        a11 += wt * o.u * o.u
                        a12 += wt * o.u * o.v
                        a22 += wt * o.v * o.v
                        b1 += wt * o.u * o.s
                        b2 += wt * o.v * o.s
                    }
                    val det = a11 * a22 - a12 * a12
                    if (abs(det) > 1e-8) {
                        val w1 = (a22 * b1 - a12 * b2) / det
                        val w2 = (-a12 * b1 + a11 * b2) / det
                        val wNorm = hypot(w1, w2)
                        if (wNorm > 0.03) {
                            estBaseline = wNorm.coerceIn(0.08, 0.80)
                            val nx = w1 / wNorm
                            val ny = w2 / wNorm
                            aligned = if (hostOrientation == "portrait") {
                                Array(n) { i ->
                                    val u = refined[i][0]; val v = refined[i][1]
                                    doubleArrayOf(-ny * u + nx * v, -nx * u - ny * v)
                                }
                            } else {
                                Array(n) { i ->
                                    val u = refined[i][0]; val v = refined[i][1]
                                    doubleArrayOf(nx * u + ny * v, -ny * u + nx * v)
                                }
                            }
                        }
                    }
                } else if (obs.size == 1) {
                    val o = obs[0]
                    val r = hypot(o.u, o.v)
                    if (r > 0.05) {
                        val targetAxis = (o.s / defaultStereoBaselineM).coerceIn(-r, r)
                        val curAng = atan2(o.v, o.u)
                        val targetAng = if (hostOrientation == "portrait") {
                            atan2(-targetAxis, sqrt(max(0.0, r * r - targetAxis * targetAxis)))
                        } else {
                            atan2(sqrt(max(0.0, r * r - targetAxis * targetAxis)), targetAxis)
                        }
                        val phi = targetAng - curAng
                        val c = cos(phi); val s = sin(phi)
                        aligned = Array(n) { i ->
                            val u = refined[i][0]; val v = refined[i][1]
                            doubleArrayOf(c * u - s * v, s * u + c * v)
                        }
                    }
                }

                if (hostOrientation == "landscape") {
                    val flipped = Array(n) { i -> doubleArrayOf(aligned[i][0], -aligned[i][1]) }
                    var scoreNorm = 0.0
                    var scoreFlip = 0.0
                    var hasPrior = false
                    for (idx in validPeers.indices) {
                        val p = validPeers[idx]
                        if (p.hasManualPrior && p.prevY != null && abs(p.prevY) > 0.2) {
                            hasPrior = true
                            scoreNorm -= hypot(aligned[idx + 1][0] - (p.prevX ?: 0.0), aligned[idx + 1][1] - p.prevY)
                            scoreFlip -= hypot(flipped[idx + 1][0] - (p.prevX ?: 0.0), flipped[idx + 1][1] - p.prevY)
                        }
                    }
                    if (!hasPrior) {
                        for (idx in validPeers.indices) {
                            val wt = 1.0 / max(0.4, validPeers[idx].distanceM * validPeers[idx].distanceM)
                            scoreNorm += wt * aligned[idx + 1][1]
                            scoreFlip += wt * flipped[idx + 1][1]
                        }
                    }
                    if (scoreFlip > scoreNorm) aligned = flipped
                } else {
                    val flipped = Array(n) { i -> doubleArrayOf(-aligned[i][0], aligned[i][1]) }
                    var scoreNorm = 0.0
                    var scoreFlip = 0.0
                    for (idx in validPeers.indices) {
                        val p = validPeers[idx]
                        if (p.hasManualPrior && p.prevX != null && abs(p.prevX) > 0.2) {
                            scoreNorm -= abs(aligned[idx + 1][0] - p.prevX)
                            scoreFlip -= abs(flipped[idx + 1][0] - p.prevX)
                        }
                    }
                    if (scoreFlip > scoreNorm) aligned = flipped
                }

                val positions = validPeers.mapIndexed { idx, p ->
                    val rx = aligned[idx + 1][0]
                    val ry = aligned[idx + 1][1]
                    val r = hypot(rx, ry)
                    val targetD = p.distanceM.coerceIn(SpatialAudioEngine.MIN_DISTANCE_M, SpatialAudioEngine.MAX_DISTANCE_M)
                    val sc = if (r > 1e-4) targetD / r else 1.0
                    val xm = SpatialAudioEngine.snapMeters((rx * sc).coerceIn(-SpatialAudioEngine.MAX_DISTANCE_M, SpatialAudioEngine.MAX_DISTANCE_M))
                    val ym = SpatialAudioEngine.snapMeters((ry * sc).coerceIn(-SpatialAudioEngine.MAX_DISTANCE_M, SpatialAudioEngine.MAX_DISTANCE_M))
                    val az = round(atan2(xm, ym) * 180.0 / PI).toInt()
                    SolvedPeerPosition(
                        deviceId = p.deviceId,
                        name = p.name,
                        xMeters = xm,
                        yMeters = ym,
                        distanceM = round(targetD * 100.0) / 100.0,
                        azimuthDeg = az,
                        role = SpatialAudioEngine.classifySpeakerPositionRole(xm, ym),
                        method = "trilateration_2d"
                    )
                }
                return Layout2DResult(
                    positions = positions,
                    solvedByTrilateration = true,
                    anchorCount = n,
                    pairwiseCount = pairwiseCount,
                    rmsErrorCm = round(rmsErr * 1000.0) / 10.0,
                    estimatedBaselineM = round(estBaseline * 1000.0) / 1000.0
                )
            }
        }

        val positions = validPeers.map { p ->
            val (sx, sy, method) = solveSinglePeerStereo(p, defaultStereoBaselineM, hostOrientation)
            val xm = SpatialAudioEngine.snapMeters(sx.coerceIn(-SpatialAudioEngine.MAX_DISTANCE_M, SpatialAudioEngine.MAX_DISTANCE_M))
            val ym = SpatialAudioEngine.snapMeters(sy.coerceIn(-SpatialAudioEngine.MAX_DISTANCE_M, SpatialAudioEngine.MAX_DISTANCE_M))
            val az = round(atan2(xm, ym) * 180.0 / PI).toInt()
            SolvedPeerPosition(
                deviceId = p.deviceId,
                name = p.name,
                xMeters = xm,
                yMeters = ym,
                distanceM = round(p.distanceM.coerceIn(SpatialAudioEngine.MIN_DISTANCE_M, SpatialAudioEngine.MAX_DISTANCE_M) * 100.0) / 100.0,
                azimuthDeg = az,
                role = SpatialAudioEngine.classifySpeakerPositionRole(xm, ym),
                method = method
            )
        }
        return Layout2DResult(positions, false, n, pairwiseCount, 0.0, defaultStereoBaselineM)
    }
}

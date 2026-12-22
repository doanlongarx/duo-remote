package com.duo.remote.core

import android.content.Context
import android.net.Uri
import android.os.Build
import com.android.apksig.ApkSigner
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * On-device Android App Bundle (.AAB) -> signed universal .APK converter.
 *
 * Pipeline:
 * 1. Repacks AAB `base/` (proto manifest, resources.pb, dex, res, assets, root, matching ABI libs)
 *    + any dynamic feature module assets/libs into a proto-APK ZIP.
 * 2. Invokes bundled native `libaapt2.so convert --output-format binary` (Google AOSP aapt2) to compile
 *    proto XML & resources.pb -> binary AXML & resources.arsc with 100% Play Store fidelity.
 * 3. Aligns uncompressed entries (resources.arsc 4B, native .so 4096B) and signs via Google `apksig`
 *    (APK Signature Scheme v1 + v2 + v3) using a persistent local RSA-2048 certificate.
 */
object AabPackageConverter {

    private const val KEYSTORE_FILE = "duo_local_aab_signer.p12"
    private const val KEY_ALIAS = "duo_aab_key"
    private val KEY_PASS = "duo_local_2026".toCharArray()

    data class RepackResult(
        val entryCount: Int,
        val dexCount: Int,
        val nativeLibCount: Int,
        val matchedAbi: String?
    )

    fun convertAabUriToSignedApk(
        context: Context,
        uri: Uri,
        fileName: String,
        workDir: File,
        onProgress: (String) -> Unit = {}
    ): File {
        workDir.mkdirs()
        val protoApk = File(workDir, "proto.apk")
        val binaryApk = File(workDir, "binary_unsigned.apk")
        val alignedApk = File(workDir, "aligned_unsigned.apk")
        val signedApk = File(workDir, "universal_signed.apk")

        onProgress("Đang giải nén & tách cấu trúc AAB ($fileName)...")
        val ins = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Không thể mở tệp AAB: $fileName")
        val repack = ins.use { stream ->
            repackAabStreamToProtoApk(stream, protoApk, Build.SUPPORTED_ABIS.toList())
        }
        if (repack.entryCount == 0) {
            throw IllegalStateException("Tệp AAB không hợp lệ hoặc không có module base/.")
        }

        onProgress("Đang biên dịch tài nguyên AAB → APK (aapt2)...")
        val aapt2File = resolveAapt2Binary(context)
            ?: throw IllegalStateException("Không tìm thấy công cụ libaapt2.so tương thích CPU thiết bị.")
        runAapt2ConvertToBinary(aapt2File, protoApk, binaryApk)

        onProgress("Đang căn chỉnh & ký APK chuẩn v1/v2/v3...")
        alignApkForInstall(binaryApk, alignedApk)
        signApkV1V2V3(context, alignedApk, signedApk)

        DuoLogger.info(
            "files",
            "Converted AAB -> signed universal APK: $fileName",
            "entries=${repack.entryCount} dex=${repack.dexCount} libs=${repack.nativeLibCount} abi=${repack.matchedAbi ?: "none"} outBytes=${signedApk.length()}"
        )
        return signedApk
    }

    internal fun mapAabEntryToApkPath(rawEntry: String): String? {
        val norm = rawEntry.replace('\\', '/').trimStart('/')
        if (norm.isBlank() || norm.endsWith("/") || norm.startsWith("__MACOSX/") || norm.contains("..")) {
            return null
        }
        if (norm.startsWith("META-INF/", ignoreCase = true) || norm.equals("BundleConfig.pb", ignoreCase = true)) {
            return null
        }
        if (norm.startsWith("BUNDLE-METADATA/")) return null

        val slash = norm.indexOf('/')
        if (slash <= 0) return null
        val moduleName = norm.substring(0, slash)
        val rel = norm.substring(slash + 1)
        if (rel.isBlank()) return null

        if (moduleName == "base") {
            return when {
                rel == "manifest/AndroidManifest.xml" -> "AndroidManifest.xml"
                rel == "resources.pb" -> "resources.pb"
                rel.startsWith("dex/") -> rel.removePrefix("dex/")
                rel.startsWith("res/") -> rel
                rel.startsWith("assets/") -> rel
                rel.startsWith("lib/") -> rel
                rel.startsWith("root/") -> rel.removePrefix("root/").takeIf {
                    it.isNotBlank() && !it.startsWith("META-INF/", ignoreCase = true)
                }
                else -> null
            }
        }

        // Dynamic feature modules: merge non-conflicting assets/libs/root safely
        return when {
            rel.startsWith("assets/") -> rel
            rel.startsWith("lib/") -> rel
            rel.startsWith("root/") -> rel.removePrefix("root/").takeIf {
                it.isNotBlank() && !it.startsWith("META-INF/", ignoreCase = true)
            }
            else -> null
        }
    }

    internal fun repackAabStreamToProtoApk(
        aabStream: InputStream,
        protoApkOut: File,
        deviceAbis: List<String>
    ): RepackResult {
        // First buffer to temp file so we can scan ABIs cleanly in 2 passes without exhausting RAM
        val tmpAab = File(protoApkOut.parentFile ?: File("."), "source_bundle.aab")
        FileOutputStream(tmpAab).use { fos ->
            aabStream.copyTo(fos, 256 * 1024)
        }
        try {
            return repackAabFileToProtoApk(tmpAab, protoApkOut, deviceAbis)
        } finally {
            runCatching { tmpAab.delete() }
        }
    }

    internal fun repackAabFileToProtoApk(
        aabFile: File,
        protoApkOut: File,
        deviceAbis: List<String>
    ): RepackResult {
        val availableAbis = LinkedHashSet<String>()
        ZipFile(aabFile).use { zf ->
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                val mapped = mapAabEntryToApkPath(e.name) ?: continue
                if (mapped.startsWith("lib/")) {
                    val parts = mapped.split('/')
                    if (parts.size >= 3) availableAbis.add(parts[1])
                }
            }
        }

        // Pick best matching ABI (keep both 64-bit & 32-bit if needed? No: Android requires single primary ABI consistency!)
        val preferredAbi = deviceAbis.firstOrNull { dAbi ->
            availableAbis.any { it.equals(dAbi, ignoreCase = true) }
        }

        val writtenPaths = HashSet<String>()
        var entryCount = 0
        var dexCount = 0
        var nativeLibCount = 0

        ZipFile(aabFile).use { zf ->
            ZipOutputStream(BufferedOutputStream(FileOutputStream(protoApkOut), 256 * 1024)).use { zos ->
                zos.setLevel(Deflater.DEFAULT_COMPRESSION)
                val entries = zf.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    if (e.isDirectory) continue
                    val targetPath = mapAabEntryToApkPath(e.name) ?: continue

                    if (targetPath.startsWith("lib/")) {
                        val parts = targetPath.split('/')
                        if (parts.size < 3) continue
                        val entryAbi = parts[1]
                        if (preferredAbi != null && !entryAbi.equals(preferredAbi, ignoreCase = true)) {
                            continue
                        }
                        nativeLibCount++
                    }

                    if (!writtenPaths.add(targetPath)) continue
                    if (targetPath.endsWith(".dex") && !targetPath.contains('/')) dexCount++

                    val outEntry = ZipEntry(targetPath)
                    zos.putNextEntry(outEntry)
                    zf.getInputStream(e).use { ins -> ins.copyTo(zos, 256 * 1024) }
                    zos.closeEntry()
                    entryCount++
                }
            }
        }

        return RepackResult(
            entryCount = entryCount,
            dexCount = dexCount,
            nativeLibCount = nativeLibCount,
            matchedAbi = preferredAbi
        )
    }

    private fun resolveAapt2Binary(context: Context): File? {
        val nativeDir = context.applicationInfo.nativeLibraryDir
        if (!nativeDir.isNullOrBlank()) {
            val f = File(nativeDir, "libaapt2.so")
            if (f.exists() && f.length() > 0L) {
                runCatching { f.setExecutable(true, false) }
                return f
            }
        }
        return null
    }

    private fun runAapt2ConvertToBinary(aapt2Bin: File, protoApk: File, binaryApk: File) {
        if (binaryApk.exists()) binaryApk.delete()
        val pb = ProcessBuilder(
            aapt2Bin.absolutePath,
            "convert",
            "--output-format",
            "binary",
            "-o",
            binaryApk.absolutePath,
            protoApk.absolutePath
        ).redirectErrorStream(true)

        val proc = pb.start()
        val output = proc.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val finished = proc.waitFor(90, TimeUnit.SECONDS)
        if (!finished) {
            proc.destroyForcibly()
            throw IllegalStateException("aapt2 convert hết thời gian (timeout 90s)")
        }
        val code = proc.exitValue()
        if (code != 0 || !binaryApk.exists() || binaryApk.length() == 0L) {
            val shortErr = output.trim().take(260).ifBlank { "exitCode=$code" }
            throw IllegalStateException("aapt2 convert thất bại: $shortErr")
        }
    }

    /**
     * Produces a properly aligned APK ready for Android 11+ (R+):
     * - `resources.arsc`: STORED (uncompressed) & 4-byte aligned
     * - `lib/**/*.so`: STORED (uncompressed) & 4096-byte page aligned (required when extractNativeLibs=false)
     * - all other entries: preserved cleanly
     */
    internal fun alignApkForInstall(inputApk: File, alignedApk: File) {
        if (alignedApk.exists()) alignedApk.delete()
        ZipFile(inputApk).use { zf ->
            CountingOutputStream(BufferedOutputStream(FileOutputStream(alignedApk), 256 * 1024)).use { cos ->
                ZipOutputStream(cos).use { zos ->
                    zos.setLevel(Deflater.DEFAULT_COMPRESSION)
                    val entries = zf.entries()
                    while (entries.hasMoreElements()) {
                        val e = entries.nextElement()
                        if (e.isDirectory) continue
                        val name = e.name
                        if (name.startsWith("META-INF/", ignoreCase = true)) continue

                        val isArsc = name == "resources.arsc"
                        val isNativeSo = name.startsWith("lib/") && name.endsWith(".so")
                        val storeUncompressed = isArsc || isNativeSo || e.method == ZipEntry.STORED

                        if (storeUncompressed) {
                            val data = zf.getInputStream(e).use { it.readBytes() }
                            val crc = CRC32().apply { update(data) }.value
                            val align = if (isNativeSo) 4096 else 4
                            val nameBytes = name.toByteArray(Charsets.UTF_8)
                            // Local file header size = 30 + nameBytes.size + extra.size
                            val baseOffset = cos.bytesWritten + 30L + nameBytes.size
                            val rem = (baseOffset % align).toInt()
                            val pad = if (rem == 0) 0 else (align - rem)

                            val outEntry = ZipEntry(name).apply {
                                method = ZipEntry.STORED
                                size = data.size.toLong()
                                compressedSize = data.size.toLong()
                                this.crc = crc
                                if (pad > 0) extra = ByteArray(pad)
                            }
                            zos.putNextEntry(outEntry)
                            zos.write(data)
                            zos.closeEntry()
                        } else {
                            val outEntry = ZipEntry(name).apply { method = ZipEntry.DEFLATED }
                            zos.putNextEntry(outEntry)
                            zf.getInputStream(e).use { ins -> ins.copyTo(zos, 256 * 1024) }
                            zos.closeEntry()
                        }
                    }
                }
            }
        }
    }

    internal fun signApkV1V2V3(context: Context, inputApk: File, signedApk: File) {
        val (privKey, cert) = loadOrCreateLocalSigningKey(File(context.filesDir, KEYSTORE_FILE))
        signApkWithKey(privKey, cert, inputApk, signedApk)
    }

    internal fun signApkWithKey(
        privKey: PrivateKey,
        cert: X509Certificate,
        inputApk: File,
        signedApk: File
    ) {
        if (signedApk.exists()) signedApk.delete()
        val signerConfig = ApkSigner.SignerConfig.Builder(
            "DUO",
            privKey,
            listOf(cert)
        ).build()

        val signer = ApkSigner.Builder(listOf(signerConfig))
            .setInputApk(inputApk)
            .setOutputApk(signedApk)
            .setMinSdkVersion(21)
            .setV1SigningEnabled(true)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .setCreatedBy("DUO Package Installer")
            .build()
        signer.sign()
    }

    internal fun loadOrCreateLocalSigningKey(keystoreFile: File): Pair<PrivateKey, X509Certificate> {
        if (keystoreFile.exists() && keystoreFile.length() > 0L) {
            val loaded = runCatching {
                val ks = KeyStore.getInstance("PKCS12")
                FileInputStream(keystoreFile).use { ks.load(it, KEY_PASS) }
                val key = ks.getKey(KEY_ALIAS, KEY_PASS) as? PrivateKey
                val cert = ks.getCertificate(KEY_ALIAS) as? X509Certificate
                if (key != null && cert != null) key to cert else null
            }.getOrNull()
            if (loaded != null) return loaded
        }

        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048, SecureRandom())
        val kp = kpg.generateKeyPair()
        val cert = buildSelfSignedX509Cert(kp.public.encoded, kp.private, "CN=DUO Local Installer, O=DUO")

        runCatching {
            keystoreFile.parentFile?.mkdirs()
            val ks = KeyStore.getInstance("PKCS12")
            ks.load(null, null)
            ks.setKeyEntry(KEY_ALIAS, kp.private, KEY_PASS, arrayOf(cert))
            FileOutputStream(keystoreFile).use { ks.store(it, KEY_PASS) }
        }
        return kp.private to cert
    }

    /**
     * Minimal dependency-free DER X.509 v3 self-signed certificate builder (SHA256withRSA).
     */
    internal fun buildSelfSignedX509Cert(
        subjectPublicKeyInfoDer: ByteArray,
        privateKey: PrivateKey,
        commonName: String
    ): X509Certificate {
        val serial = BigInteger(64, SecureRandom()).abs().max(BigInteger.ONE)
        val nowMs = System.currentTimeMillis()
        val notBefore = Date(nowMs - 86_400_000L)
        val notAfter = Date(nowMs + 25L * 365L * 86_400_000L)

        // OID 1.2.840.113549.1.1.11 (sha256WithRSAEncryption) + NULL
        val sigAlgId = derSeq(
            derOid(intArrayOf(1, 2, 840, 113549, 1, 1, 11)),
            byteArrayOf(0x05, 0x00)
        )
        // Subject & Issuer: SEQUENCE { SET { SEQUENCE { OID 2.5.4.3 (CN), UTF8String } } }
        val rdn = derSet(
            derSeq(
                derOid(intArrayOf(2, 5, 4, 3)),
                derTag(0x0C, commonName.toByteArray(Charsets.UTF_8))
            )
        )
        val nameSeq = derSeq(rdn)

        val validity = derSeq(
            derUtcTime(notBefore),
            derGeneralizedTime(notAfter)
        )

        val versionField = derTag(0xA0, derInteger(BigInteger.valueOf(2))) // v3
        val tbsCert = derSeq(
            versionField,
            derInteger(serial),
            sigAlgId,
            nameSeq,
            validity,
            nameSeq,
            subjectPublicKeyInfoDer
        )

        val sig = Signature.getInstance("SHA256withRSA")
        sig.initSign(privateKey)
        sig.update(tbsCert)
        val sigBytes = sig.sign()

        val fullCertDer = derSeq(
            tbsCert,
            sigAlgId,
            derBitString(sigBytes)
        )
        val cf = CertificateFactory.getInstance("X.509")
        return cf.generateCertificate(ByteArrayInputStream(fullCertDer)) as X509Certificate
    }

    private fun derTag(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        writeDerLength(out, content.size)
        out.write(content)
        return out.toByteArray()
    }

    private fun derSeq(vararg items: ByteArray): ByteArray {
        val body = ByteArrayOutputStream()
        items.forEach { body.write(it) }
        return derTag(0x30, body.toByteArray())
    }

    private fun derSet(vararg items: ByteArray): ByteArray {
        val body = ByteArrayOutputStream()
        items.forEach { body.write(it) }
        return derTag(0x31, body.toByteArray())
    }

    private fun derInteger(v: BigInteger): ByteArray = derTag(0x02, v.toByteArray())

    private fun derBitString(bytes: ByteArray): ByteArray {
        val content = ByteArray(bytes.size + 1)
        content[0] = 0x00
        System.arraycopy(bytes, 0, content, 1, bytes.size)
        return derTag(0x03, content)
    }

    private fun derOid(arcs: IntArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(arcs[0] * 40 + arcs[1])
        for (i in 2 until arcs.size) {
            var v = arcs[i]
            val stack = IntArray(6)
            var idx = 0
            stack[idx++] = v and 0x7F
            v = v ushr 7
            while (v > 0) {
                stack[idx++] = (v and 0x7F) or 0x80
                v = v ushr 7
            }
            for (j in idx - 1 downTo 0) out.write(stack[j])
        }
        return derTag(0x06, out.toByteArray())
    }

    private fun derUtcTime(date: Date): ByteArray {
        val sdf = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return derTag(0x17, sdf.format(date).toByteArray(Charsets.US_ASCII))
    }

    private fun derGeneralizedTime(date: Date): ByteArray {
        val sdf = SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return derTag(0x18, sdf.format(date).toByteArray(Charsets.US_ASCII))
    }

    private fun writeDerLength(out: ByteArrayOutputStream, len: Int) {
        if (len < 0x80) {
            out.write(len)
        } else {
            val bytes = mutableListOf<Int>()
            var n = len
            while (n > 0) {
                bytes.add(n and 0xFF)
                n = n ushr 8
            }
            out.write(0x80 or bytes.size)
            for (i in bytes.size - 1 downTo 0) out.write(bytes[i])
        }
    }

    private class CountingOutputStream(private val delegate: BufferedOutputStream) : java.io.OutputStream() {
        var bytesWritten: Long = 0L
            private set

        override fun write(b: Int) {
            delegate.write(b)
            bytesWritten++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
            bytesWritten += len
        }

        override fun flush() = delegate.flush()
        override fun close() = delegate.close()
    }
}

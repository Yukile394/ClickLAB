package com.clicklab.app

import android.content.Context
import android.os.Build
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import sun.security.x509.AlgorithmId
import sun.security.x509.CertificateAlgorithmId
import sun.security.x509.CertificateExtensions
import sun.security.x509.CertificateIssuerName
import sun.security.x509.CertificateSerialNumber
import sun.security.x509.CertificateSubjectName
import sun.security.x509.CertificateValidity
import sun.security.x509.CertificateVersion
import sun.security.x509.CertificateX509Key
import sun.security.x509.KeyIdentifier
import sun.security.x509.PrivateKeyUsageExtension
import sun.security.x509.SubjectKeyIdentifierExtension
import sun.security.x509.X500Name
import sun.security.x509.X509CertImpl
import sun.security.x509.X509CertInfo
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.Random

/**
 * Telefonun kendi kablosuz hata ayıklama (adbd) hizmetine bağlanan istemci.
 * Anahtar çifti dosyada saklanır; eşleme bir kez yapılır, sonra aynı anahtarla bağlanılır.
 */
class AdbConn private constructor(private val dir: File) : AbsAdbConnectionManager() {

    private lateinit var pk: PrivateKey
    private lateinit var cert: Certificate

    init {
        setApi(Build.VERSION.SDK_INT)
        val kf = File(dir, "adb_key.pk8")
        val cf = File(dir, "adb_cert.der")
        var loadedKey: PrivateKey? = null
        var loadedCert: Certificate? = null
        try {
            if (kf.exists() && cf.exists()) {
                loadedKey = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(kf.readBytes()))
                loadedCert = CertificateFactory.getInstance("X.509")
                    .generateCertificate(ByteArrayInputStream(cf.readBytes()))
            }
        } catch (e: Exception) {
            loadedKey = null
            loadedCert = null
        }
        if (loadedKey == null || loadedCert == null) {
            val kpg = KeyPairGenerator.getInstance("RSA")
            kpg.initialize(2048, SecureRandom())
            val kp = kpg.generateKeyPair()
            val pub = kp.public
            val priv = kp.private
            val algo = "SHA512withRSA"
            val notBefore = Date()
            val notAfter = Date(System.currentTimeMillis() + 10L * 365L * 86400000L)
            val ext = CertificateExtensions()
            ext.set("SubjectKeyIdentifier", SubjectKeyIdentifierExtension(KeyIdentifier(pub).identifier))
            val name = X500Name("CN=ClickLab")
            ext.set("PrivateKeyUsage", PrivateKeyUsageExtension(notBefore, notAfter))
            val validity = CertificateValidity(notBefore, notAfter)
            val info = X509CertInfo()
            info.set("version", CertificateVersion(2))
            info.set("serialNumber", CertificateSerialNumber(Random().nextInt() and Int.MAX_VALUE))
            info.set("algorithmID", CertificateAlgorithmId(AlgorithmId.get(algo)))
            info.set("subject", CertificateSubjectName(name))
            info.set("key", CertificateX509Key(pub))
            info.set("validity", validity)
            info.set("issuer", CertificateIssuerName(name))
            info.set("extensions", ext)
            val impl = X509CertImpl(info)
            impl.sign(priv, algo)
            loadedKey = priv
            loadedCert = impl
            try {
                kf.writeBytes(priv.encoded)
                cf.writeBytes(impl.encoded)
            } catch (e: Exception) { }
        }
        pk = loadedKey!!
        cert = loadedCert!!
    }

    override fun getPrivateKey(): PrivateKey = pk

    override fun getCertificate(): Certificate = cert

    override fun getDeviceName(): String = "ClickLab"

    companion object {
        @Volatile private var inst: AdbConn? = null

        @Synchronized
        fun get(ctx: Context): AdbConn {
            var i = inst
            if (i == null) {
                i = AdbConn(ctx.applicationContext.filesDir)
                inst = i
            }
            return i
        }

        /** Eşlemeyi sıfırlar: anahtar silinir, bir sonraki kullanımda yenisi üretilir. */
        @Synchronized
        fun reset(ctx: Context) {
            try { (inst as? Closeable)?.close() } catch (e: Throwable) { }
            inst = null
            val d = ctx.applicationContext.filesDir
            try { File(d, "adb_key.pk8").delete() } catch (e: Exception) { }
            try { File(d, "adb_cert.der").delete() } catch (e: Exception) { }
        }
    }
}

package com.polydock.transport

import java.io.File
import java.net.InetAddress
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import kotlin.concurrent.thread
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.BeforeClass
import org.junit.Test

/** Certificate pinning against a real TLS listener. */
class TlsTest {
    @Test
    fun theRightFingerprintIsAccepted() {
        Tls.connect("127.0.0.1", server.localPort, fingerprint).use {
            assertArrayEquals(fingerprint, it.fingerprint)
        }
    }

    @Test
    fun anotherFingerprintIsRefused() {
        assertThrows(CertificateMismatchException::class.java) {
            Tls.connect("127.0.0.1", server.localPort, ByteArray(32)).close()
        }
    }

    @Test
    fun anUnpinnedConnectionReportsWhatItSaw() {
        Tls.connect("127.0.0.1", server.localPort, null).use {
            assertArrayEquals(fingerprint, it.fingerprint)
        }
    }

    companion object {
        private lateinit var server: SSLServerSocket
        private lateinit var fingerprint: ByteArray
        private lateinit var folder: File

        @BeforeClass
        @JvmStatic
        fun start() {
            // keytool ships with the JDK, so no private key has to live in the repository.
            folder = java.nio.file.Files.createTempDirectory("polydock-tls").toFile()
            val store = File(folder, "test.keystore")
            val keytool = File(System.getProperty("java.home"), "bin/keytool").path
            val process = ProcessBuilder(
                keytool, "-genkeypair", "-keystore", store.path, "-storetype", "PKCS12",
                "-storepass", "test-only", "-alias", "pc", "-keyalg", "EC", "-keysize", "256",
                "-dname", "CN=PolyDock", "-validity", "2",
            ).redirectErrorStream(true).start()
            val output = process.inputStream.readBytes().decodeToString()
            check(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0) { "keytool failed: $output" }

            val keys = KeyStore.getInstance("PKCS12")
            store.inputStream().use { keys.load(it, "test-only".toCharArray()) }
            fingerprint = MessageDigest.getInstance("SHA-256").digest(keys.getCertificate("pc").encoded)
            val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            managers.init(keys, "test-only".toCharArray())
            val context = SSLContext.getInstance("TLS")
            context.init(managers.keyManagers, null, null)
            server = context.serverSocketFactory
                .createServerSocket(0, 10, InetAddress.getByName("127.0.0.1")) as SSLServerSocket
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val socket = runCatching { server.accept() }.getOrNull() ?: break
                    thread(isDaemon = true) { runCatching { socket.use { it.getInputStream().read() } } }
                }
            }
        }

        @AfterClass
        @JvmStatic
        fun stop() {
            server.close()
            folder.deleteRecursively()
        }
    }
}

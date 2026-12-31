package com.polydock.transport

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PairedHostStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    /** Stands in for the Android Keystore. Reversible, never equal to the input. */
    private val box = object : SecretBox {
        override fun seal(plain: ByteArray) = plain.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
        override fun open(sealed: ByteArray) = seal(sealed)
    }

    private val file: File by lazy { File(folder.root, "hosts.bin") }

    private fun host(id: String = SERVER_ID, name: String = "DESKTOP") =
        PairedHost(id, name, FINGERPRINT, KEY, listOf("192.168.1.20", "10.0.0.5"), 47810)

    @Test
    fun savedHostsSurviveAReload() {
        PairedHostStore(file, box).save(host())

        val loaded = PairedHostStore(file, box).list().single()

        assertEquals(SERVER_ID, loaded.serverId)
        assertEquals("DESKTOP", loaded.name)
        assertArrayEquals(FINGERPRINT, loaded.fingerprint)
        assertArrayEquals(KEY, loaded.pairingKey)
        assertEquals(listOf("192.168.1.20", "10.0.0.5"), loaded.addresses)
        assertEquals(47810, loaded.port)
    }

    @Test
    fun theKeyNeverReachesTheDiskInTheClear() {
        PairedHostStore(file, box).save(host())

        val disk = file.readBytes().joinToString(",")

        assertFalse(disk.contains(KEY.joinToString(",")))
    }

    @Test
    fun savingTheSamePcAgainReplacesItAndRemoveForgetsIt() {
        val store = PairedHostStore(file, box)
        store.save(host())
        store.save(host(name = "RENAMED"))
        store.save(host(id = "second"))

        assertEquals(listOf("RENAMED", "DESKTOP"), store.list().map { it.name })

        store.remove(SERVER_ID)

        assertNull(store.find(SERVER_ID))
        assertEquals("second", store.list().single().serverId)
    }

    @Test
    fun theUdpPortIsStored() {
        PairedHostStore(file, box).save(host().copy(udpPort = 50000))

        assertEquals(50000, PairedHostStore(file, box).list().single().udpPort)
    }

    @Test
    fun aFileFromBeforeTheUdpPortStillLoads() {
        val bytes = java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(bytes).use { out ->
            out.writeInt(1) // Format 1.
            out.writeInt(1)
            out.writeUTF(SERVER_ID)
            out.writeUTF("DESKTOP")
            out.write(FINGERPRINT)
            out.write(KEY)
            out.writeInt(0)
            out.writeInt(47810)
        }
        file.writeBytes(box.seal(bytes.toByteArray()))

        val loaded = PairedHostStore(file, box).list().single()

        assertEquals(47810, loaded.port)
        assertEquals(47811, loaded.udpPort)
    }

    @Test
    fun anUnreadableFileMeansNothingIsPaired() {
        file.writeBytes(byteArrayOf(1, 2, 3))

        assertEquals(emptyList<PairedHost>(), PairedHostStore(file, box).list())
    }
}

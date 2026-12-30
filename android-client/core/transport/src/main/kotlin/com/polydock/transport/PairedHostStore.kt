package com.polydock.transport

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** A PC this phone has paired with. */
class PairedHost(
    val serverId: String,
    val name: String,
    /** SHA-256 of the PC's certificate. */
    val fingerprint: ByteArray,
    val pairingKey: ByteArray,
    /** Where it was last reachable. Discovery may know better. */
    val addresses: List<String>,
    val port: Int,
) {
    fun copy(name: String = this.name, addresses: List<String> = this.addresses, port: Int = this.port) =
        PairedHost(serverId, name, fingerprint, pairingKey, addresses, port)

    override fun toString() = "PairedHost($name, $serverId)" // Never the key.
}

/** Encrypts at rest. The Android implementation uses a Keystore key. */
interface SecretBox {
    fun seal(plain: ByteArray): ByteArray

    fun open(sealed: ByteArray): ByteArray
}

/** The paired PCs, in one encrypted file. Thread safe. */
class PairedHostStore(private val file: File, private val box: SecretBox) {
    @Synchronized
    fun list(): List<PairedHost> {
        if (!file.exists()) return emptyList()
        // A lost Keystore key or a damaged file means pairing again, not crashing.
        return runCatching { decode(box.open(file.readBytes())) }.getOrDefault(emptyList())
    }

    fun find(serverId: String): PairedHost? = list().firstOrNull { it.serverId == serverId }

    /** Adds the PC, or replaces the entry with the same ID. */
    @Synchronized
    fun save(host: PairedHost) {
        val hosts = list().toMutableList()
        val index = hosts.indexOfFirst { it.serverId == host.serverId }
        if (index < 0) hosts.add(host) else hosts[index] = host
        write(hosts)
    }

    @Synchronized
    fun remove(serverId: String) = write(list().filter { it.serverId != serverId })

    private fun write(hosts: List<PairedHost>) {
        val temporary = File(file.path + ".tmp")
        temporary.writeBytes(box.seal(encode(hosts)))
        Files.move(
            temporary.toPath(), file.toPath(),
            StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE,
        )
    }

    private fun encode(hosts: List<PairedHost>): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(FORMAT)
            out.writeInt(hosts.size)
            for (host in hosts) {
                out.writeUTF(host.serverId)
                out.writeUTF(host.name)
                out.write(host.fingerprint)
                out.write(host.pairingKey)
                out.writeInt(host.addresses.size)
                host.addresses.forEach(out::writeUTF)
                out.writeInt(host.port)
            }
        }
        return bytes.toByteArray()
    }

    private fun decode(bytes: ByteArray): List<PairedHost> {
        val input = DataInputStream(ByteArrayInputStream(bytes))
        check(input.readInt() == FORMAT) { "Unknown format." }
        return List(input.readInt()) {
            val serverId = input.readUTF()
            val name = input.readUTF()
            val fingerprint = ByteArray(32).also(input::readFully)
            val key = ByteArray(32).also(input::readFully)
            val addresses = List(input.readInt()) { input.readUTF() }
            PairedHost(serverId, name, fingerprint, key, addresses, input.readInt())
        }
    }

    private companion object {
        const val FORMAT = 1
    }
}

package com.polydock.transport

import com.google.protobuf.ByteString
import com.polydock.protocol.PairingCrypto
import com.polydock.protocol.SessionAuth
import com.polydock.protocol.v1.AuthOk
import com.polydock.protocol.v1.Challenge
import com.polydock.protocol.v1.Envelope
import com.polydock.protocol.v1.Error
import com.polydock.protocol.v1.ErrorCode
import com.polydock.protocol.v1.Hello
import com.polydock.protocol.v1.PairingChallenge
import com.polydock.protocol.v1.PairingComplete
import com.polydock.protocol.v1.PairingMessage
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

val PHONE = PhoneInfo("test-device", "Test phone", "0.1.0-alpha", "Anchor", 1)
val KEY = ByteArray(32) { (0x40 + it).toByte() }
val FINGERPRINT = ByteArray(32) { (0xA0 + it).toByte() }
val QR_SECRET = ByteArray(16) { (0x10 + it).toByte() }
const val SERVER_ID = "00112233445566778899aabbccddeeff"

/** A phone-side channel connected over loopback to a scripted PC. */
class ScriptedPc(script: (ControlChannel) -> Unit) : AutoCloseable {
    private val listener = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
    private val result = CompletableFuture<Unit>()
    private val pcSocket = CompletableFuture<Socket>()

    init {
        thread(isDaemon = true) {
            try {
                val socket = listener.accept()
                pcSocket.complete(socket)
                socket.use { script(channelOf(it)) }
                result.complete(Unit)
            } catch (failure: Throwable) {
                result.completeExceptionally(failure)
            }
        }
    }

    private val phoneSocket = Socket(InetAddress.getLoopbackAddress(), listener.localPort)
        .apply { soTimeout = 10_000 }

    val channel = channelOf(phoneSocket)

    /** Rethrows anything the PC script failed on. */
    fun await() {
        result.get(30, TimeUnit.SECONDS)
    }

    override fun close() {
        phoneSocket.close()
        if (pcSocket.isDone) pcSocket.get().close()
        listener.close()
    }

    private fun channelOf(socket: Socket) =
        ControlChannel(socket.getInputStream(), socket.getOutputStream(), socket)
}

fun ControlChannel.next(): Envelope = checkNotNull(receive(ControlChannel.MAX_AUTHENTICATED)) { "Peer closed." }

fun ControlChannel.hello(): Hello = next().also { check(it.hasHello()) { "Expected Hello, got $it" } }.hello

fun ControlChannel.pairing(message: PairingMessage.Builder) =
    send(Envelope.newBuilder().setPairing(message).build())

fun ControlChannel.refuse(code: ErrorCode) =
    send(Envelope.newBuilder().setError(Error.newBuilder().setCode(code).setMessage("no")).build())

fun bytes(value: ByteArray): ByteString = ByteString.copyFrom(value)

/** The PC half of session authentication, as PolyDockServer does it. Returns the phone's Hello. */
fun ControlChannel.acceptSession(
    key: ByteArray = KEY,
    sessionId: Int = 7,
    udpSecret: ByteArray? = ByteArray(32) { 9 },
    challengeProtocol: Int = 1,
): Hello {
    val hello = hello()
    val serverNonce = ByteArray(32) { 2 }
    send(
        Envelope.newBuilder().setChallenge(
            Challenge.newBuilder()
                .setServerNonce(bytes(serverNonce))
                .setProtocolVersion(challengeProtocol)
                .setVersionName("0.1.0-alpha")
                .setCodename("Anchor"),
        ).build(),
    )
    val auth = receive(ControlChannel.MAX_AUTHENTICATED) ?: return hello
    val transcript = SessionAuth.transcript(
        hello.role, hello.deviceId, hello.clientNonce.toByteArray(), serverNonce,
        hello.protocolVersion, challengeProtocol, FINGERPRINT,
    )
    check(auth.auth.mac == bytes(SessionAuth.clientMac(KEY, transcript))) { "Phone sent a wrong MAC." }
    val ok = AuthOk.newBuilder().setMac(bytes(SessionAuth.serverMac(key, transcript))).setSessionId(sessionId)
    if (udpSecret != null) ok.setUdpSecret(bytes(udpSecret))
    send(Envelope.newBuilder().setAuthOk(ok).build())
    return hello
}

/** The PC half of pairing up to the challenge. */
fun ControlChannel.challengePairing(): Pair<Hello, ByteArray> {
    val hello = hello()
    val serverNonce = ByteArray(32) { 3 }
    pairing(PairingMessage.newBuilder().setChallenge(PairingChallenge.newBuilder().setServerNonce(bytes(serverNonce))))
    return hello to serverNonce
}

fun ControlChannel.completePairing(serverId: String = SERVER_ID) =
    pairing(
        PairingMessage.newBuilder()
            .setComplete(PairingComplete.newBuilder().setPairingKey(bytes(KEY)).setServerId(serverId)),
    )

/** The PC half of QR pairing. */
fun ControlChannel.acceptQrPairing(serverId: String = SERVER_ID): Hello {
    val (hello, serverNonce) = challengePairing()
    val proof = next().pairing.qrProof.mac
    val expected = PairingCrypto.qrProof(
        QR_SECRET, hello.deviceId, hello.clientNonce.toByteArray(), serverNonce, FINGERPRINT,
    )
    if (proof == bytes(expected)) completePairing(serverId) else refuse(ErrorCode.ERROR_CODE_PAIRING_FAILED)
    return hello
}

/** The PC half of PIN pairing. */
fun ControlChannel.acceptPinPairing(pin: String, sendConfirm: Boolean = true, fingerprint: ByteArray = FINGERPRINT) {
    val (hello, serverNonce) = challengePairing()
    val nonce = hello.clientNonce.toByteArray()
    val exchange = JPakeExchange.pc(SERVER_ID, pin)
    val phoneRound1 = next().pairing.jpakeRound1
    val round1 = exchange.createRound1()
    exchange.receiveRound1(phoneRound1)
    pairing(PairingMessage.newBuilder().setJpakeRound1(round1))
    val phoneRound2 = next().pairing.jpakeRound2
    val round2 = exchange.createRound2()
    exchange.receiveRound2(phoneRound2)
    pairing(PairingMessage.newBuilder().setJpakeRound2(round2))
    val confirm = next().pairing.jpakeConfirm
    if (!exchange.verifyConfirm(confirm, nonce, serverNonce, fingerprint)) {
        refuse(ErrorCode.ERROR_CODE_PAIRING_FAILED)
        return
    }
    if (sendConfirm) {
        pairing(PairingMessage.newBuilder().setJpakeConfirm(exchange.createConfirm(nonce, serverNonce, fingerprint)))
    }
    completePairing()
}

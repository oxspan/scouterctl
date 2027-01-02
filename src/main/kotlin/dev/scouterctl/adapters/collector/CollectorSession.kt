package dev.scouterctl.adapters.collector

import dev.scouterctl.core.Endpoint
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.ServerInfo
import scouter.io.DataInputX
import scouter.io.DataOutputX
import scouter.lang.pack.MapPack
import scouter.lang.pack.Pack
import scouter.net.NetCafe
import scouter.net.RequestCmd
import scouter.net.TcpFlag
import scouter.util.CipherUtil
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.InetSocketAddress
import java.net.Socket

private const val SHORT_LENGTH_MARKER = 255
private const val INT_LENGTH_MARKER = 254
private const val MAX_BLOB_BYTES = 8_388_608
private const val MAX_RESPONSE_PACKS = 10001

internal class CollectorSession private constructor(private val socket: Socket, private val clientVersion: String) :
    AutoCloseable {
    companion object {
        fun connect(endpoint: Endpoint, password: String, clientVersion: String): CollectorSession =
            collectorOperation {
                val socket = Socket()
                var connected = false
                try {
                    socket.connect(InetSocketAddress(endpoint.host, endpoint.port), endpoint.timeoutMs)
                    socket.soTimeout = endpoint.timeoutMs
                    val transport = CollectorSession(socket, clientVersion)
                    transport.login(endpoint.user, password)
                    connected = true
                    transport
                } finally {
                    if (!connected) socket.close()
                }
            }
    }

    private val input = object : DataInputX(BufferedInputStream(socket.getInputStream())) {
        override fun readBlob(): ByteArray {
            val marker = readUnsignedByte()
            val length = when (marker) {
                SHORT_LENGTH_MARKER -> readUnsignedShort()
                INT_LENGTH_MARKER -> readInt()
                else -> marker
            }
            if (length !in
                0..MAX_BLOB_BYTES
            ) {
                throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Blob exceeds 8 MiB limit")
            }
            return read(length)
        }
    }
    private val output = DataOutputX(BufferedOutputStream(socket.getOutputStream()))
    private var session = 0L
    lateinit var info: ServerInfo
        private set
    private fun login(user: String, password: String) {
        output.writeInt(NetCafe.TCP_CLIENT)
        output.flush()
        val request = MapPack().apply {
            put("id", user)
            put("pass", CipherUtil.sha256(password))
            put("version", "scouterctl/$clientVersion")
            put("hostname", "scouterctl")
            put("ip", socket.localAddress.hostAddress)
        }
        val reply = exchange(RequestCmd.LOGIN, request).singleOrNull() as? MapPack
            ?: throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Expected one login response")
        session = reply.getLong("session")
        if (session == 0L) {
            throw OperationFailure(
                ErrorCode.AUTH_FAILED,
                "Collector authentication failed; check --user and " +
                    "SCOUTERCTL_PASSWORD with the Collector administrator",
            )
        }
        val version = reply.getText("version") ?: "unknown"
        requireSupportedCollector(version)
        info = ServerInfo(
            reply.getText("server_id") ?: "unknown",
            version,
            reply.getText("timezone") ?: "unknown",
            reply.getText("type") ?: "unknown",
        )
    }

    fun exchange(command: String, request: MapPack? = null): List<Pack> {
        output.writeText(command)
        output.writeLong(session)
        if (request != null) output.writePack(request)
        output.flush()
        val result = mutableListOf<Pack>()
        while (true) {
            when (input.readByte()) {
                TcpFlag.HasNEXT -> {
                    result.add(readResponsePack(result.size))
                }

                TcpFlag.NoNEXT -> return result

                TcpFlag.INVALID_SESSION -> throw OperationFailure(ErrorCode.AUTH_FAILED, "Collector session expired")

                else -> throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Unexpected response flag")
            }
        }
    }

    private fun readResponsePack(count: Int): Pack {
        if (count >=
            MAX_RESPONSE_PACKS
        ) {
            throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Response pack limit exceeded")
        }
        return input.readPack() ?: throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Missing pack")
    }

    override fun close() = collectorOperation {
        socket.close()
    }
}

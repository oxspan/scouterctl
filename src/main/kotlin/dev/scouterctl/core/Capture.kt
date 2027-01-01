package dev.scouterctl.core

data class PageFile(val name: String, val sha256: String, val records: Int)

data class CaptureManifest(
    val schemaVersion: String = CaptureFormat.V1.id,
    val source: ServerInfo,
    val endpoint: String,
    val query: Query,
    val cursor: Cursor = Cursor(),
    val executionComplete: Boolean = false,
    val upstreamCoverage: String = "unknown",
    val sampling: String = "unknown",
    val timezoneVerification: String = "operator-declared",
    val files: List<PageFile> = emptyList(),
) {
    val policy = CaptureFormat.fromId(schemaVersion).policy

    companion object {
        fun create(source: ServerInfo, endpoint: String, query: Query) =
            CaptureManifest(CaptureFormat.forNewCapture(CaptureKind.TRANSACTIONS).id, source, endpoint, query)
    }
}

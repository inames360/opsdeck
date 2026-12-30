package com.opsdeck.app.model

import java.io.File
import java.io.InputStream

/** Bytes so far, and the size of the whole file or [UNKNOWN_SIZE]. */
typealias TransferProgress = (bytes: Long, total: Long) -> Unit

const val UNKNOWN_SIZE = -1L

/** A file on the phone. [open] is called again for each try, because an upload always starts at the beginning. */
class UploadSource(val name: String, val sizeBytes: Long = UNKNOWN_SIZE, val open: () -> InputStream)

/** Size and time of a remote file. When both are the same after a break, the bytes received before are still good. */
data class RemoteVersion(val sizeBytes: Long, val modifiedSeconds: Int)

/** A download that may go on after a break: [file] holds the first bytes of the remote file as it was at [version]. */
class PartialDownload(val file: File) {
    @Volatile
    var version: RemoteVersion? = null
}

/** The reason is written for the user. Trying again without a change would give the same result. */
class TransferException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

/** The connection ended or stood still in the middle, so it is worth another try. */
class TransferCutException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

/** There was no connection to begin with. */
class TransferConnectException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

/** Interface boundary for files on their way to or from a server (backed by [SftpTransfers]). Only [TransferManager] calls it. */
interface TransferGateway {
    /** Returns the number of bytes sent. [uploadId] names the temporary file on the server and stays the same for each try. */
    suspend fun upload(node: FleetNode, remotePath: String, source: UploadSource, uploadId: String, onProgress: TransferProgress): Long

    /** Returns the size of the file. After a failure [target] keeps what has arrived. */
    suspend fun download(node: FleetNode, remotePath: String, target: PartialDownload, onProgress: TransferProgress): Long
}

internal class SshTransferGateway(private val context: android.content.Context) : TransferGateway {
    override suspend fun upload(node: FleetNode, remotePath: String, source: UploadSource, uploadId: String, onProgress: TransferProgress): Long =
        SftpTransfers.upload(node, remotePath, source, uploadId, context, onProgress = onProgress)

    override suspend fun download(node: FleetNode, remotePath: String, target: PartialDownload, onProgress: TransferProgress): Long =
        SftpTransfers.download(node, remotePath, target, context, onProgress = onProgress)
}

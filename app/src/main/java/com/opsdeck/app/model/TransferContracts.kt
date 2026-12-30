package com.opsdeck.app.model

/** Interface boundary for files on their way to or from a server (backed by [SftpTransfers]). Only [TransferManager] calls it. */
interface TransferGateway {
    /** Returns the number of bytes sent. [uploadId] names the temporary file on the server and stays the same for each try. */
    suspend fun upload(node: FleetNode, remotePath: String, source: UploadSource, uploadId: String, onProgress: TransferProgress): Long

    /** Returns the size of the file. After a failure [target] keeps what has arrived. */
    suspend fun download(node: FleetNode, remotePath: String, target: PartialDownload, onProgress: TransferProgress): Long
}

internal class SshTransferGateway(private val ssh: SshPool) : TransferGateway {
    override suspend fun upload(node: FleetNode, remotePath: String, source: UploadSource, uploadId: String, onProgress: TransferProgress): Long =
        ssh.transfers.upload(node, remotePath, source, uploadId, onProgress = onProgress)

    override suspend fun download(node: FleetNode, remotePath: String, target: PartialDownload, onProgress: TransferProgress): Long =
        ssh.transfers.download(node, remotePath, target, onProgress = onProgress)
}

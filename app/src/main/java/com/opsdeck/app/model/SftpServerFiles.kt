package com.opsdeck.app.model

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.SftpATTRS
import com.jcraft.jsch.SftpException
import kotlinx.coroutines.CancellationException

internal fun ChannelSftp.attributesOf(path: String): SftpATTRS? = try {
    stat(RemoteFiles.literalPath(path))
} catch (e: SftpException) {
    SafeLog.d("SftpServerFiles", "stat: ${e.id}")
    null
}

internal fun ChannelSftp.versionOf(path: String): RemoteVersion? = attributesOf(path)?.let { RemoteVersion(it.size, it.mTime) }

/** The rename must not replace a link with a file. Not every server follows links in `realpath`. */
internal fun ChannelSftp.behindLink(path: String): String {
    var target = path
    try {
        var steps = 0
        while (steps++ < MAX_LINKS && lstat(RemoteFiles.literalPath(target)).isLink) {
            val next = readlink(RemoteFiles.literalPath(target))
            target = if (next.startsWith("/")) next else "${target.substringBeforeLast('/')}/$next"
        }
    } catch (e: SftpException) {
        // A new file, or a link to one
        SafeLog.d("SftpServerFiles", "lstat: ${e.id}")
    }
    return target
}

private const val MAX_LINKS = 8

/** Null when the server does not tell. */
internal fun ChannelSftp.freeBytes(folder: String): Long? = try {
    statVFS(RemoteFiles.literalPath(folder)).let { if (it.blocks > 0L) it.availBlocks * it.fragmentSize else null }
} catch (e: SftpException) {
    SafeLog.d("SftpServerFiles", "statVFS: ${e.id}")
    null
}

/** Gives [temp] the owner and the mode of the file it will replace. False when this login may not do that. */
internal fun ChannelSftp.takesOver(temp: String, old: SftpATTRS): Boolean = try {
    val path = RemoteFiles.literalPath(temp)
    val mine = stat(path)
    if (mine.uId != old.uId) chown(old.uId, path)
    if (mine.gId != old.gId) chgrp(old.gId, path)
    chmod(old.permissions and PERMISSION_BITS, path)
    true
} catch (e: SftpException) {
    SafeLog.d("SftpServerFiles", "takeOver: ${e.id}")
    false
}

private const val PERMISSION_BITS = 0x1FF

internal fun ChannelSftp.removeIfThere(path: String) {
    try {
        rm(RemoteFiles.literalPath(path))
    } catch (e: SftpException) {
        if (e.id != ChannelSftp.SSH_FX_NO_SUCH_FILE) SafeLog.d("SftpServerFiles", "rm: ${e.id}")
    }
}

/** Old servers refuse to rename over a file. There the old file steps aside, and comes back when the rename fails. */
internal fun ChannelSftp.putInPlaceOf(temp: String, target: String) {
    val from = RemoteFiles.literalPath(temp)
    val to = RemoteFiles.literalPath(target)
    try {
        rename(from, to)
    } catch (e: SftpException) {
        if (attributesOf(target) == null) throw e
        val aside = RemoteFiles.literalPath("$temp.old")
        rename(to, aside)
        try {
            rename(from, to)
        } catch (second: SftpException) {
            rename(aside, to)
            throw second
        }
        removeIfThere("$temp.old")
    }
}

/** JSch has many texts for a channel that closed in the middle. [action] starts with a connected one. */
internal inline fun <T> ChannelSftp.untilLost(action: () -> T): T = try {
    action()
} catch (e: CancellationException) {
    throw e
} catch (e: TransferException) {
    throw e
} catch (e: Exception) {
    throw if (isConnected) e else ConnectionLostException(e)
}

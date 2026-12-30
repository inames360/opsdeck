package com.opsdeck.app.model

import com.jcraft.jsch.Session

/** The session a caller would get now. It is not in use afterwards. */
internal suspend fun SshPool.sessionOf(node: FleetNode, replacing: Session? = null, isPtyRecovery: Boolean = false): Session {
    val lease = hold(node, if (isPtyRecovery) SshPurpose.SHELL_AGAIN else SshPurpose.CHANNEL, replacing)
    return lease.session.also { lease.release() }
}

package com.opsdeck.app.model

import com.jcraft.jsch.Session
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Decides whether a server may get a login now, runs the login and remembers how it ended. Failed logins back off
 * exponentially, so no caller can make the app look like a brute-force client to sshd, fail2ban or CrowdSec.
 */
internal class SshLoginGate(
    private val scope: CoroutineScope,
    private val events: SshEventLog,
    private val keepAliveMs: () -> Int,
    /** Puts the session into its slot. False when the credentials have changed since the login began. */
    private val keep: (SshPoolSlot, SshTarget, SshLink?) -> Boolean,
    private val onChange: () -> Unit
) {
    /** Throws while the server is cooling down or has used up its logins. No network traffic either way. */
    fun refuseIfPaused(target: SshTarget, key: String, slot: SshPoolSlot, isPtyRecovery: Boolean, now: Long) {
        if (isPtyRecovery && !slot.wasRefused) {
            slot.retryAtNanos = null
            if (slot.state == SshConnectionState.BACKOFF) slot.state = SshConnectionState.IDLE
        }
        val retryAt = slot.retryAtNanos
        if (retryAt != null && retryAt - now > 0) {
            val waitMs = (retryAt - now) / 1_000_000
            events.add("SSH_BACKOFF_ACTIVE", "$key kind=${slot.lastFailureKind} retry_in=${waitMs}ms (no network attempt)")
            throw SshLoginException(SshResult.LoginPaused(backoffMessage(target, slot, waitMs), waitMs, slot.wasRefused))
        }
        // PTY recovery has its own small budget, so a flapping link cannot turn reconnects into a login storm.
        val refusal = slot.loginBudget.refusal(isPtyRecovery, now) ?: return
        if (!isPtyRecovery) {
            slot.retryAtNanos = now + refusal.waitMs * 1_000_000
            slot.state = SshConnectionState.BACKOFF
        }
        events.add("SSH_THROTTLED", "$key logins_in_window=${refusal.limit} pty_recovery=$isPtyRecovery retry_in=${refusal.waitMs}ms")
        val text = "SSH to ${target.user}@${target.node.hostname} paused: ${refusal.limit} logins in " +
            "${SshLoginBudget.WINDOW_MS / 60_000} min. Retrying in ${SshPolicy.seconds(refusal.waitMs)}."
        throw SshLoginException(SshResult.LoginPaused(text, refusal.waitMs, slot.wasRefused))
    }

    /** Starts a login of its own coroutine and gives the lock of [slot], which the caller holds, back when it has ended. */
    fun start(slot: SshPoolSlot, key: String, target: SshTarget): CompletableDeferred<Result<Session>> {
        val login = SshLogin(target, key, keepAliveMs(), events::add)
        val result = CompletableDeferred<Result<Session>>()
        slot.state = SshConnectionState.CONNECTING
        val job = scope.launch {
            result.complete(
                try {
                    Result.success(finish(slot, key, target, login))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Result.failure(e)
                }
            )
        }
        slot.login = job
        job.invokeOnCompletion { cause ->
            if (cause != null) result.completeExceptionally(cause)
            // The cancel can also come when the login has just ended, and then its outcome stands
            if (slot.state == SshConnectionState.CONNECTING) {
                slot.state = SshConnectionState.IDLE
                if (!login.hasReachedServer) slot.loginBudget.serverNotReached()
                events.add("SSH_LOGIN_CANCELLED", key)
                onChange()
            }
            slot.mutex.unlock()
        }
        return result
    }

    private suspend fun finish(slot: SshPoolSlot, key: String, target: SshTarget, login: SshLogin): Session {
        events.add("SSH_CONNECT_REQUEST", "$key routes=${target.endpoints.joinToString(",")} prior_failures=${slot.consecutiveFailures}")
        val link = try {
            login.run()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            slot.state = SshConnectionState.IDLE
            slot.lastError = e.message
            throw e
        }
        // Credentials were changed (e.g. the user fixed the password) while this login used the old ones: neither keep
        // its session nor turn its failure into a new lockout
        if (!keep(slot, target, link)) {
            link?.let { SshJsch.disconnect(it.session) }
            slot.state = SshConnectionState.IDLE
            events.add("SSH_DISCONNECT", "$key reason=credentials_changed_while_connecting")
            throw IllegalStateException("SSH credentials changed while connecting. Retry the connection.")
        }
        if (link == null) throw SshLoginException(rememberFailure(slot, key, login))
        slot.markConnected()
        onChange()
        return link.session
    }

    private fun rememberFailure(slot: SshPoolSlot, key: String, login: SshLogin): SshResult.Failure {
        val kind = login.failureKind
        if (!login.hasReachedServer) slot.loginBudget.serverNotReached()
        val retryInMs = scheduleRetry(slot, kind)
        slot.lastError = login.problems
        events.add("SSH_RETRY", "$key kind=$kind consecutive_failures=${slot.consecutiveFailures} next_attempt_in=${retryInMs}ms")
        onChange()
        return login.failure(retryInMs)
    }

    private fun scheduleRetry(slot: SshPoolSlot, kind: SshFailureKind): Long {
        slot.consecutiveFailures++
        val baseMs = if (kind == SshFailureKind.AUTH) {
            slot.authFailures++
            SshPolicy.exponential(AUTH_BACKOFF_BASE_MS, slot.authFailures, AUTH_BACKOFF_MAX_MS)
        } else {
            SshPolicy.exponential(NETWORK_BACKOFF_BASE_MS, slot.consecutiveFailures, NETWORK_BACKOFF_MAX_MS)
        }
        // Up to +20% jitter so a fleet of failing servers does not retry in lockstep
        val delayMs = baseMs + Random.nextLong(baseMs / 5 + 1)
        slot.lastFailureKind = kind
        slot.retryAtNanos = System.nanoTime() + delayMs * 1_000_000
        slot.state = if (kind == SshFailureKind.AUTH) SshConnectionState.AUTH_LOCKED else SshConnectionState.BACKOFF
        return delayMs
    }

    private fun backoffMessage(target: SshTarget, slot: SshPoolSlot, waitMs: Long): String =
        SshPolicy.backoffMessage(
            target = "${target.user}@${target.node.hostname}",
            isAuthFailure = slot.lastFailureKind == SshFailureKind.AUTH,
            consecutiveFailures = slot.consecutiveFailures,
            lastError = slot.lastError,
            waitMs = waitMs
        )

    private companion object {
        const val NETWORK_BACKOFF_BASE_MS = 5_000L
        const val NETWORK_BACKOFF_MAX_MS = 2 * 60_000L
        const val AUTH_BACKOFF_BASE_MS = 10 * 60_000L
        const val AUTH_BACKOFF_MAX_MS = 2 * 60 * 60_000L
    }
}

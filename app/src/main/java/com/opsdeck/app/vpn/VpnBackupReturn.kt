package com.opsdeck.app.vpn

/**
 * Finds out when the user's own server works again while a backup carries the traffic.
 *
 * Only that one server is tested, and it has to answer several times in a row: a server that comes and goes would
 * otherwise cut every connection each time. The state outlives a session, because every switch starts a new one.
 */
internal class VpnBackupReturn(private val clock: () -> Long) {

    private var runningId = ""
    private var ownId = ""
    private var goodRounds = 0
    private var lastTestAtMs = 0L
    private var testEveryMs = SCREEN_ON_TEST_MS

    // The last return: whether it held is only known when a backup has to take over again
    private var returnedTo = ""
    private var returnedAtMs = 0L

    /** A tunnel on [profileId] starts. A return that did not hold for long makes the next one wait longer. */
    fun onSessionStart(profileId: String) {
        val now = clock()
        if (returnedTo.isNotEmpty() && profileId != returnedTo) {
            testEveryMs = if (now - returnedAtMs in 0L until SETBACK_WITHIN_MS) (testEveryMs * 2).coerceAtMost(MAX_TEST_MS) else SCREEN_ON_TEST_MS
            returnedTo = ""
        }
        runningId = profileId
        ownId = ""
    }

    /** The server the user chose, when another one runs in its place. */
    fun ownServer(settings: VpnSettings): VpnProfile? {
        if (VpnServerChooser.of(settings.switchRule) != VpnServerChooser.USER) return null
        if (settings.activeProfileId == runningId) return null
        return settings.profiles.find { it.id == settings.activeProfileId && VpnServerSwitchEngine.isSyncedProfile(it) }
    }

    fun nextTestAtMs(settings: VpnSettings, isScreenOn: Boolean): Long {
        val own = ownServer(settings) ?: return Long.MAX_VALUE
        if (own.id != ownId) {
            ownId = own.id
            goodRounds = 0
            lastTestAtMs = clock()
        }
        val wait = when {
            goodRounds > 0 -> CONFIRM_MS
            isScreenOn -> testEveryMs
            else -> maxOf(testEveryMs, SCREEN_OFF_TEST_MS)
        }
        return lastTestAtMs + wait
    }

    /** The own server cannot be tested now, or does not matter at the moment. */
    fun postpone() {
        lastTestAtMs = clock()
    }

    /** Returns true when the own server has worked for long enough to go back to it. */
    fun onTested(isWorking: Boolean): Boolean {
        lastTestAtMs = clock()
        goodRounds = if (isWorking) goodRounds + 1 else 0
        return goodRounds >= GOOD_ROUNDS
    }

    fun onReturn(profileId: String) {
        returnedTo = profileId
        returnedAtMs = clock()
    }

    /** Just back on the own server: if it carries no traffic after all, the backup takes over at once. */
    fun isOnTrial(profileId: String): Boolean =
        profileId == returnedTo && clock() - returnedAtMs in 0L until VpnHealthPolicy.SWITCH_COOLDOWN_MS

    companion object {
        const val SCREEN_ON_TEST_MS = 5 * 60_000L
        const val SCREEN_OFF_TEST_MS = 15 * 60_000L
        const val CONFIRM_MS = 60_000L
        const val GOOD_ROUNDS = 3
        const val SETBACK_WITHIN_MS = 30 * 60_000L
        const val MAX_TEST_MS = 60 * 60_000L
    }
}

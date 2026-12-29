package com.opsdeck.app.vpn

/** Who picks the server. Each choice has one switch, and choice plus switch stands for one stored [VpnServerSwitchRule]. */
enum class VpnServerChooser(val ruleSwitchOn: VpnServerSwitchRule, val ruleSwitchOff: VpnServerSwitchRule) {
    /** Switch: move to a backup if the server fails. */
    USER(VpnServerSwitchRule.MANUAL_FAILOVER, VpnServerSwitchRule.MANUAL_STRICT),

    /** Switch: ignore small speed differences. */
    FASTEST(VpnServerSwitchRule.SMART_STICKY, VpnServerSwitchRule.AUTO_BEST_MS),

    /** Switch: use other countries while every server in the chosen one is down. */
    COUNTRY(VpnServerSwitchRule.COUNTRY_FALLBACK_GLOBAL, VpnServerSwitchRule.COUNTRY_BEST);

    fun rule(switchOn: Boolean): VpnServerSwitchRule = if (switchOn) ruleSwitchOn else ruleSwitchOff

    companion object {
        fun of(rule: VpnServerSwitchRule): VpnServerChooser =
            entries.first { rule == it.ruleSwitchOn || rule == it.ruleSwitchOff }

        fun isSwitchOn(rule: VpnServerSwitchRule): Boolean = rule == of(rule).ruleSwitchOn
    }
}

/** Changes who picks the server and keeps the switch of every choice as the user left it. The country choice needs a country, so it starts with one that has servers. */
fun VpnSettings.withChooser(chooser: VpnServerChooser): VpnSettings {
    if (chooser == VpnServerChooser.of(switchRule)) return this
    val current = VpnServerChooser.of(switchRule)
    val others = chooserSwitchesOff.orEmpty() - current.name
    val switchesOff = if (VpnServerChooser.isSwitchOn(switchRule)) others else others + current.name
    val updated = copy(switchRule = chooser.rule(chooser.name !in switchesOff), chooserSwitchesOff = switchesOff.ifEmpty { null })
    if (chooser != VpnServerChooser.COUNTRY) return updated
    val known = VpnServerSwitchEngine.availableCountries(profiles).filter { it != VpnServerSwitchEngine.COUNTRY_UNKNOWN }
    val preferred = VpnServerSwitchEngine.normalizedPreferredCountry(updated)
    if (preferred in known) return updated
    val here = activeProfile?.let { VpnServerSwitchEngine.inferCountryCode(it) }
    return updated.copy(preferredCountryCode = here?.takeIf { it in known } ?: known.firstOrNull().orEmpty())
}

/** The user tapped a server. An automatic rule would replace it after the next test, so the choice becomes theirs. */
fun VpnSettings.withPickedServer(profileId: String): VpnSettings =
    withChosenServer(profileId).withChooser(VpnServerChooser.USER)

package com.opsdeck.app.model

/** The node was added by a domain, which is looked up anew for every connection. */
internal val FleetNode.hasDomainAddress: Boolean
    get() = publicIp.isNotBlank() && !IpAddressValidator.isValidIp(publicIp)

/** The public address as an IP: for a domain the one of the last DNS check, or blank when none is known. */
internal val FleetNode.knownPublicIp: String
    get() = when {
        !hasDomainAddress -> publicIp.trim()
        !cloudflareDns.record.trim().equals(publicIp.trim(), ignoreCase = true) -> ""
        else -> cloudflareDns.dnsIp.trim().takeIf { IpAddressValidator.isValidIp(it) }.orEmpty()
    }

/** Like [knownPublicIp], but asks DNS where a domain leads now. Behind the Cloudflare proxy only the zone knows that. */
internal suspend fun FleetNode.currentPublicIp(): String {
    if (!hasDomainAddress || (cloudflareDns.proxied && knownPublicIp.isNotEmpty())) return knownPublicIp
    return RealNetworkProbeEngine.resolveDns(publicIp).takeIf { IpAddressValidator.isValidIp(it) } ?: knownPublicIp
}

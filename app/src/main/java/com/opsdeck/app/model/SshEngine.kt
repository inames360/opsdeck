package com.opsdeck.app.model

/**
 * Leads the engines that are still objects, such as [FleetDataRepository] and [RealNetworkProbeEngine], to the [SshPool]
 * of the app. Whoever has a Context or a gateway takes the pool of [AppContainer] instead.
 */
internal object SshEngine {
    /** Only for code that runs before there is a container, as in plain unit tests. */
    private val withoutContainer by lazy { SshPool() }

    @Volatile
    private var forTests: SshPool? = null

    val pool: SshPool get() = forTests ?: AppContainer.current?.ssh ?: withoutContainer

    internal fun setForTests(custom: SshPool?) {
        forTests = custom
    }
}

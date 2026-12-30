package com.opsdeck.app.model

import android.content.Context

/**
 * Lightweight manual dependency-injection container (zero reflection / annotation-processor overhead).
 * Provides shared application-scoped access to core repositories, SSH/SFTP/DNS engines, gateways,
 * coroutine dispatchers, and preferences, with constructor overrides for deterministic unit tests.
 */
class AppContainer(
    applicationContext: Context,
    fleetInventoryStore: FleetInventoryStore = DefaultFleetInventoryStore,
    sshTransportGateway: SshTransportGateway? = null,
    val vpnEngineGateway: VpnEngineGateway = DefaultVpnEngineGateway,
    val adBlockGateway: AdBlockGateway = DefaultAdBlockGateway,
    sftpGateway: SftpGateway? = null,
    val networkProbeGateway: NetworkProbeGateway = DefaultNetworkProbeGateway,
    val workSchedulerGateway: WorkSchedulerGateway = DefaultWorkSchedulerGateway,
    nodeTelemetryGateway: NodeTelemetryGateway? = null,
    val tailscaleAclGateway: TailscaleAclGateway = DefaultTailscaleAclGateway,
    val metricsProbeGateway: MetricsProbeGateway = DefaultMetricsProbeGateway,
    terminalSessionGateway: TerminalSessionGateway? = null,
    val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    val clock: AppClock = SystemAppClock,
    val fleetRepository: FleetRepositoryGateway = DefaultFleetRepositoryGateway,
    sshSession: SshSessionGateway? = null,
    transferGateway: TransferGateway? = null,
    ssh: SshPool? = null
) {
    val appContext: Context = applicationContext.applicationContext
    val fleetStore: FleetStore by lazy { FleetStore(appContext, fleetInventoryStore, dispatchers.io) }
    val securityPreferences: SecurityPreferences by lazy { SecurityPreferences(appContext) }
    /** All SSH of the app goes through this pool. The gateways below and the ones for transfers and commands are its users. */
    val ssh: SshPool = ssh ?: SshPool { securityPreferences }
    val sshSession: SshSessionGateway = sshSession ?: DefaultSshSessionGateway(this.ssh)
    val sshTransportGateway: SshTransportGateway = sshTransportGateway ?: DefaultSshTransportGateway(this.ssh)
    val sftpGateway: SftpGateway = sftpGateway ?: DefaultSftpGateway(this.ssh)
    val nodeTelemetryGateway: NodeTelemetryGateway = nodeTelemetryGateway ?: DefaultNodeTelemetryGateway(this.ssh)
    val terminalSessionGateway: TerminalSessionGateway = terminalSessionGateway ?: DefaultTerminalSessionGateway(this.ssh)
    val cloudflareDnsClient: CloudflareDnsClient = CloudflareDnsClient
    val benchmarkRunner: FleetBenchmarkRunner = FleetBenchmarkRunner
    val pendingIpRotations: PendingIpRotations by lazy { PendingIpRotations(appContext) }
    val ipChanges: IpChangeRunner by lazy { IpChangeRunner(appContext, fleetRepository) }
    val transfers: TransferManager by lazy { TransferManager(transferGateway ?: SshTransferGateway(this.ssh)) }
    val sshCommandRunner: SshCommandRunner = PooledCommandRunner(this.ssh)

    init {
        com.opsdeck.app.config.AppCatalog.attach(appContext)
    }

    companion object {
        @Volatile
        private var instance: AppContainer? = null

        /** The container when there is one already. It takes a Context to make it. */
        internal val current: AppContainer? get() = instance

        /** Test hook: Robolectric creates a new Application per test, so drop the container bound to the old one. */
        internal fun resetForTests() {
            synchronized(this) { instance = null }
        }

        /** Test hook: injects a custom container with fake gateways/dispatchers for deterministic tests. */
        internal fun setForTests(custom: AppContainer?) {
            synchronized(this) { instance = custom }
        }

        fun get(context: Context): AppContainer =
            instance ?: synchronized(this) {
                instance ?: AppContainer(context.applicationContext).also { instance = it }
            }
    }
}

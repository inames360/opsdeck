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
    val sshTransportGateway: SshTransportGateway = DefaultSshTransportGateway,
    val vpnEngineGateway: VpnEngineGateway = DefaultVpnEngineGateway,
    val adBlockGateway: AdBlockGateway = DefaultAdBlockGateway,
    val sftpGateway: SftpGateway = DefaultSftpGateway,
    val networkProbeGateway: NetworkProbeGateway = DefaultNetworkProbeGateway,
    val workSchedulerGateway: WorkSchedulerGateway = DefaultWorkSchedulerGateway,
    val nodeTelemetryGateway: NodeTelemetryGateway = DefaultNodeTelemetryGateway,
    val tailscaleAclGateway: TailscaleAclGateway = DefaultTailscaleAclGateway,
    val metricsProbeGateway: MetricsProbeGateway = DefaultMetricsProbeGateway,
    val terminalSessionGateway: TerminalSessionGateway = DefaultTerminalSessionGateway,
    val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    val clock: AppClock = SystemAppClock,
    val fleetRepository: FleetRepositoryGateway = DefaultFleetRepositoryGateway,
    val sshSession: SshSessionGateway = DefaultSshSessionGateway,
    transferGateway: TransferGateway? = null
) {
    val appContext: Context = applicationContext.applicationContext
    val fleetStore: FleetStore by lazy { FleetStore(appContext, fleetInventoryStore, dispatchers.io) }
    val securityPreferences: SecurityPreferences by lazy { SecurityPreferences(appContext) }
    val cloudflareDnsClient: CloudflareDnsClient = CloudflareDnsClient
    val sftpClient: SftpClient = SftpClient
    val sshBandwidthProber: SshBandwidthProber = SshBandwidthProber
    val benchmarkRunner: FleetBenchmarkRunner = FleetBenchmarkRunner
    val pendingIpRotations: PendingIpRotations by lazy { PendingIpRotations(appContext) }
    val ipChanges: IpChangeRunner by lazy { IpChangeRunner(appContext, fleetRepository) }
    val transfers: TransferManager by lazy { TransferManager(transferGateway ?: SshTransferGateway(appContext)) }
    val sshCommandRunner: SshCommandRunner = SshEngineCommandRunner

    init {
        com.opsdeck.app.config.AppCatalog.attach(appContext)
    }

    companion object {
        @Volatile
        private var instance: AppContainer? = null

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

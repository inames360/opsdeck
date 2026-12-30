# OpsDeck — Architecture

OpsDeck (`com.opsdeck.app`) is a native Android fleet control, NOC telemetry, SSH/SFTP administration, Cloud Re-IP, and Xray-core (`libv2ray.aar`) VPN application organized cleanly into UI, domain/use-case, and transport/storage layers.

---

## 1. Layered Package Structure

```text
app/src/main/java/com/opsdeck/app/
├── MainActivity.kt                  # Single-activity Jetpack Compose host + StrictMode debug guards
├── ui/
│   ├── MainScreen.kt                # Puts the parts below together: bars, page, sheets, PIN gate
│   ├── MainNavigation.kt            # Which page is open (tab, settings, tools segment, terminal target)
│   ├── OpenSheets.kt                # Which sheets are open and which one is on top
│   ├── AppLockState.kt              # Locked or not, and what the lock covers
│   ├── MainActions.kt               # What the buttons of pages and sheets do
│   ├── FleetOverview.kt             # Alerts, incidents, history and score of all nodes together
│   ├── MainNavigationChrome.kt      # AppTopBar, AppBottomBar, AppNavigationRail
│   ├── MainLockLifecycleEffect.kt   # Transport handoff, idle SSH eviction, auto-refresh & auto-lock
│   ├── MainSheets.kt                # Draws the open sheets (Detail, Alerts, Diag, SFTP, NOC)
│   ├── FleetViewModel.kt            # Fleet live probe, benchmark, reboot, DNS & SSL orchestration
│   ├── FleetConsoleStateHolder.kt   # Snoozed incident & dismissed alert persistence
│   ├── IncidentQuickFixRunner.kt    # Guided incident remediation dispatch
│   ├── screens/                     # Dashboard, Fleet, Services, VPN, Tools, DNS, SecurityLock
│   ├── components/                  # Sheets (NodeDetail, SFTP, Diagnostics, Logs, SSL, VPN) & widgets
│   ├── config/                      # Config cards (SSH/CF credentials, Cloud Re-IP, Tailscale, WorkManager, Backup)
│   ├── dashboard/                   # Home Fast VPN, Tailscale, Phone Status, Service Health cards
│   └── vpn/                         # VpnViewModel & Compose sections (Hero, Config, AdBlock, Per-App, Editor)
├── model/                           # Core engines, CoreContracts/AppContainer DI, SSH/SFTP, Cloud Re-IP, storage
├── vpn/                             # OpsDeckVpnService, VpnTunBuilder, VpnNetworkMonitor, VpnHealthPolicy, VpnEventTimeline, XrayConfigBuilder, AdBlockListManager
└── work/                            # FleetSyncWorker, AiHealthAndSslWorker, AdBlockRefreshWorker (all battery-not-low)
app/src/androidTest/                 # MainActivitySmokeTest instrumentation cold-launch smoke test
```

---

## 2. UI State & Process-Death Survival

- **`FleetViewModel` owns the fleet (`FleetUiState`)**: nodes, last-refresh stamp, AI gateway status, TLS certificates, benchmark results and live pings live in one `StateFlow<FleetUiState>`. `MainScreen` collects it with `collectAsStateWithLifecycle()` and only renders it; every change is an intent on the ViewModel (refresh, DNS sync, probes, benchmark, reboot, add/rename/remove host, quick-fix updates). The ViewModel rebuilds the state from the disk caches in `init`, so rotation keeps it (same instance) and process death restores it as "Cached Data" with zero SSH traffic. One-shot feedback goes through a buffered `Channel` (`FleetEvent`) collected under `repeatOnLifecycle(STARTED)`, so a result that lands while the Activity is recreated is delivered when the screen starts again. State transitions are pure functions in `FleetStateReducer` (JVM-tested). Persistence and SSH commands go through the `AppContainer` gateways (`FleetInventoryStore`, `SshTransportGateway`).
- **`VpnViewModel`**: remote VLESS SSH syncs, installed-app queries and real-delay sweeps run in `viewModelScope`; VPN connection state itself lives in the service's `StateFlow`, so the UI re-attaches after recreation.
- **Pages and sheets that survive a restart (`MainNavigation`, `OpenSheets`)**: each is one object with its own `Saver`. A sheet is an entry of `Sheet` and is saved as a short text (`node edge-1`); its node is looked up by name in the current list, so no `FleetNode` is ever saved. The sheets form a list in the order they were opened: Back closes the last one, a renamed node keeps its sheets, a removed one closes them, and behind the lock none is drawn. A new sheet needs an entry in `Sheet` and a branch in `MainSheets`. State inside sheets (e.g. the SFTP path and unsaved editor text) uses plain `remember` and is not restored.
- **Render Isolation, Lifecycle & Crash Guards (`VpnViewModel`, `MainLockLifecycleEffect`, `Charts`)**: High-frequency VPN traffic speed snapshots (`2–3s` ticks) stay isolated inside `VpnHeroPowerCard`, while `VpnControlPanel` subscribes to `distinctUntilChanged()` `connectionState` and `lastSwitchReason` flows. `MainLockLifecycleEffect` and `SecurityLockScreen` use `rememberUpdatedState` + `rememberSaveable` (preserving lock PIN input across rotations and scoping `ContainerLogsSheet` pause state per host/command), while `UsageBar`, `NocMiniMeter`, and `TimeSeriesChart` guard against `NaN`/`Infinity` and tiny chart heights.

---

## 3. SSH, SFTP & Interactive PTY Subsystem

- **Session Pooling & Anti-Lockout (`SshConnectionManager.kt`)**:
  - Maintains one persistent multiplexed JSch session slot per normalized host.
  - Enforces `MaxAuthTries = 1`, `CONNECT_BUDGET = 5` logins per 5-minute window, active-channel refcounting (`activeChannels`) so long-running downloads are never evicted mid-stream, and exponential backoff (`BACKOFF` / `AUTH_LOCKED`).
  - Interactive shells hold a **PTY lease** (`ptyLeases`, keyed by host) that is separate from channel accounting: telemetry teardown, `disconnectConnectedSessions` and transport handoff zero only `activeChannels`, so a running terminal is never treated as idle and evicted under itself. PTY recovery reconnects have their own budget (`PTY_RECOVERY_BUDGET = 6` per 5 minutes, shared helper `SshSessionPolicyHelper.budgetWaitMs`) and never put the host into `BACKOFF`, so a flapping link cannot lock out normal logins and normal logins cannot starve terminal recovery.
  - A known-hosts-only credential reload (a new host pinned by TOFU) swaps credentials in place (`SshCredentials.sameIdentity`) instead of closing every terminal tab; only a key/password/passphrase change tears sessions down.
  - Decision: no separate `TerminalSessionManager`. Tabs stay in `SshEngine.terminalTabs`; the lease registry gives PTYs their own lifecycle. Process death still ends the shells (the PTY loop cannot outlive the process), but `TerminalTabLayoutStore` saves the tab list, the active tab and each tab's host, and the terminal screen recreates the tabs and reconnects saved fleet hosts that were connected. Ad-hoc hosts are only re-selected, because their password lived in memory.
  - Drops stale sockets proactively on network transport transitions (`onTransportHandOff`), offloads `Session.disconnect()` and `closeShellInternal` socket teardown from Main looper threads to `Dispatchers.IO`, and evicts idle sessions via `nextIdleCheckDelayMs()`; the sweep is driven by `MainLockLifecycleEffect`, so it only runs while `MainScreen` is composed.
- **TOFU Host-Key Pinning (`TofuHostKeyRepository.kt`, `SshCredentials.kt`)**:
  - Implements Trust-On-First-Use (TOFU) host key pinning backed by `SecurityPreferences.knownHostsJson`: previously unseen servers are pinned on first connection when strict checking is off, while unexpected key changes are blocked to prevent MITM key substitution until explicitly cleared in Settings. A host that is already pinned and presents a key of a *different type* is treated as `CHANGED` (JSch reports it as `NOT_INCLUDED`). A new address of a known server is pinned only when it shows the key saved for the address of the last login (`SshServerAddresses`, kept per server, network and port).
  - Keys are pinned per logical node via `session.hostKeyAlias` (`[<hostname>.opsdeck-node]:<port>`), so the Tailscale and public-IP routes of a node share one pin. Existing `[ip]:port` entries are still honoured and migrated to the alias on first connect.
  - Optional **Strict host key verification** blocks any host not pre-populated in Known Hosts.
- **Typed Blocking Stream Executor (`SshStreamExecutor.kt`, `SshEngine.kt`)**:
  - Executes `ChannelExec` commands using blocking `Dispatchers.IO` coroutine stream readers (`stdout` & `stderr` read concurrently via `async`) without `InputStream.available()` sleep-polling loops, runs each channel under `runWithCancelCleanup` (a watchdog child that closes the streams and disconnects the channel on cancellation, so timeouts actually end a blocked `read()`; SFTP calls use the same pattern via `ChannelSftp.cancellable`), tracks `streamCommandOutput` via `acquireChannel`/`releaseChannel`, and returns structured `SshCommandResult(exitCode, stdout, stderr, error)`.
- **Full SFTP Client (`SftpClient.kt`, `SftpExplorerSheet.kt`)**:
  - Supports directory browsing (including symlink directories), 1 MB (`MAX_READ_FILE_BYTES`) capped text editing (including symlinks and `head -c` fallbacks, routing larger files to Download), binary upload (`GetContent` -> `uploadBytes`), download & `FileProvider` sharing, `mkdir`, `rename`, and `rm`/`rmdir` deletion with confirmation prompts, `CancellationException` propagation, and `shellQuote`-safe `sudo -n` fallbacks (plus guaranteed `.sb_stage_*` temp cleanup in `NonCancellable` blocks).
- **60fps Terminal Rendering (`TerminalEmulator.kt`, `PersistentTerminalSession.kt`)**:
  - ANSI/VT100 grid tracks per-row dirty flags (`rowDirty`) and caches unchanged row `AnnotatedString`s across cursor updates and `O(1)` reference-rotated scrolls.
  - Leading + trailing-edge `16ms` (~60fps) frame coalescing prevents UI recomposition storms under bursty `dmesg`/`htop` output while keeping interactive commands immediate.
  - The PTY read loop hands output to `PersistentTerminalSession.appendOutput` directly on the IO thread (it is lock-protected and marshals UI updates itself), so ANSI parsing no longer runs on the main thread.
  - `MainLockLifecycleEffect` ignores `ON_STOP` while the Activity is changing configuration (locale, font scale, density), so a config change neither locks the app nor drops SSH sessions as if it went to the background.

---

## 4. Built-In Xray-core VPN & GFW Hardening

- **Multi-Protocol URI Codec (`ProxyUriCodec.kt`)**: Parses and serializes `vless://`, `vmess://` (preserving `"type"` / `headerType`), `trojan://`, and `ss://` (SIP002 & legacy Base64) cleanly outside JSON generation.
- **Tunnel Router (`TunnelRouter.kt`)**: One `VpnService`, one decision per connection. `TunnelRouter.plan()` splits a start into four slices that each layer reads on its own: VPN engine (proxy outbound, absent in AdBlock Only), AdBlock engine (DNS sinkhole + block rules, absent in VPN Only), packet routing (LAN/CN bypass, TUN vs local proxy) and app scope (Per-App rules and presets, applied by `VpnTunBuilder` in every mode). `TunnelRouter.startRequest()` is the only way the Home card, tile, widget, boot receiver and consent activity pick a mode, and a profile-less start (Always-on VPN) restores the saved mode. Block Ad Only is stored as `adBlockOnlyMode` and never changes `adBlockEnabled`. Reconnects are make-before-break: the old TUN stays established (packets wait, nothing leaks) until the new one replaces it.
- **Tailscale status (`TailscaleLocalDetector.kt`, `TailscaleStatusParser.kt`, `HomeTailscaleCard.kt`)**: Read-only. Installed state comes from the package manager; connection, IPs, MagicDNS tailnet and exit-node use come from the active VPN network's addresses, search domains and routes. Peer counts use the existing Tailscale API settings (`GET /tailnet/{tailnet}/devices`). Android runs one VPN at a time, so the card shows Tailscale as paused while OpsDeck's VPN is on.
- **Configuration Builder & Service Lifecycle (`XrayConfigBuilder.kt`, `OpsDeckVpnService.kt`, `VpnStatusWidgetProvider.kt`)**:
  - `XrayConfigBuilder` only assembles the JSON. `VpnRoutePlan` decides which names and addresses use the proxy, go direct or are blocked, and which resolver answers them (one place for all routing modes). `XrayConfigSections` holds the parts shared with Ads only.
  - Different routes (`TrafficRoutes.kt`, `TrafficRouteSections`): AI, Hong Kong and China can each use the servers of one country or go direct. All apps stay in the TUN, and ad rules come before route rules. Apps are matched by Android app ID through the core's `ProcessFinder`. `routeWays` lists every way out in order: the chosen country, then for AI other countries that accept it, for Hong Kong and China what all other traffic uses. `onlyChosenCountries` leaves the first group only, and without a usable way the traffic is blocked. Each kind has a balancer that stays on one outbound. `VpnRouteChecker` tests every server on a login of its own at the local HTTP proxy and moves the balancer with `XrayRouteControl` (the core's gRPC `OverrideBalancerTarget`, reached through the same proxy with a control login, so no port is opened). A restart is the last means. Without a password on the local proxy (local proxy shared with the LAN) the core's own observatory falls back to the second server. `AiCatalog` and `HongKongCatalog` list the known apps and sites; the AI list only adds sites that `geosite:category-ai-!cn` does not have.
  - What the VPN is used for (`VpnUse.kt`): with `restDirect` the snapshot lists the kinds of traffic that use a server (`vpnOnlyFor`), and every status text goes through `onlyTitleRes`. `mainServerUse` says whether the main server carries something, is a backup for AI or is not used. `VpnStartProblem` keeps the exact reason of a failed start for the events and a plain text for the screen.
  - Server experience (`ServerMemory.kt`): test results per server, kind of network and quarter of the day, fading with a half-life of 5 days. `ServerExperience.penaltyMs` makes an unreliable server count as slower in `evaluateSwitchRule` and `routeWays`. It stays on the phone and is not exported.
  - Block count (`BlockedSiteLog.kt`): while ads are blocked, the core logs at info level into a named pipe in the app's private folder. One daemon thread reads it, keeps the last 50 blocked domains in memory and saves only the number of the day. Rules that refuse traffic for another reason than ads carry a `refused-N` rule tag, which keeps them out of the count.
  - Places (`VpnPlaces.kt`, `VpnPlaceCard.kt`): mainland, Hong Kong and abroad each set the targets of the routes and `restDirect`; changed targets are kept per place, own apps and sites belong to the kind of traffic. With `restDirect` the last rule sends every address direct and DNS goes direct too. Every rule then names its inbounds, because the core's own server test comes from none and has to reach the first outbound, the server. `PlaceFinder` reads the country of the mobile network and the app only offers the change.
  - Builds Xray-core JSON configs with `tun-in` / `socks-in` / loopback `http-in`, REALITY / XHTTP / WS / gRPC transports, dual-layer AdBlock (`dns.hosts` `0.0.0.0` sinkholing + `routing.rules` to a blocking outbound), AliDNS `223.5.5.5` direct bootstrap for domain-backed nodes, and foreign DNS forced through `proxy`.
  - `VpnTunBuilder` isolates `VpnService.Builder` setup (default `tunMtu = 1400`) and fails closed in `PerAppProxyMode.ONLY_SELECTED`; `VpnNetworkMonitor` orders `cm.activeNetwork` + `NET_CAPABILITY_VALIDATED` transports with diff-gated `setUnderlyingNetworks()`; `VpnEventTimeline` records the latest 30 lifecycle events for `VpnRecoverySheet`; and `XrayConfigBuilder` emits compact JSON with `512 KB` low-power buffers, `uplinkOnly=2`/`downlinkOnly=5`, and global QUIC UDP-443 blocking.
  - `OpsDeckVpnService` fails closed in `PerAppProxyMode.ONLY_SELECTED` when 0 installed packages match, tracks non-VPN underlying physical networks (`NET_CAPABILITY_NOT_VPN` + `!TRANSPORT_VPN`) for `setUnderlyingNetworks`, re-verifies the tunnel after a transport regain or Wi-Fi/cellular handoff through the pure `VpnTransportHandoffTracker`, synchronizes `tunnelJob` updates across start/stop/revoke/auto-switch paths (`launchTunnelJob`), and delegates widget toggle broadcasts exclusively to the non-exported `VpnWidgetToggleReceiver`. While other traffic goes direct and no route uses the main server, `VpnRouteChecker.testDirect` tests the direct way after such a change for the timeline only. The checker works with `RunningRoutes`, the settings and servers the core was started with, because traffic sent to an outbound that the core does not have is dropped. `XrayServerRules` and `XrayXhttpRules` refuse a server that Xray would refuse; when the core still names a server of a route, the service starts again without it.
  - Connection health (`VpnRuntimeSnapshot.health`: `VERIFYING` / `OK` / `DEGRADED`) is separate from connection state. Every switch rule runs a probe through the live core right after connecting; a failure marks the session `DEGRADED` and (except Manual Lock, which stops with an error) triggers the failover path immediately. Network changes and failed manual pings also force an immediate check. Status writes are scoped to a `sessionId` and ignored after `onDestroy`; stops use `stopSelfResult(startId)` so an old request can't stop a newer one. Policy lives in the pure `VpnHealthPolicy`.
  - A backup is temporary (`VpnBackupReturn`): while the user chooses the server and another one runs, only the user's own server is tested, every 5 minutes with the screen on and every 15 with it off. After 3 good tests in a row the VPN goes back. If it then carries no traffic, the backup takes over at once and the next try waits longer.
  - Shared over the hotspot, other devices reach the internet only: private ranges and Tailscale are refused for the LAN inbounds, and what goes direct for them leaves through `direct-lan`, which also refuses a name that leads to such an address.
  - Start requests and the foreground state go through the pure `VpnStartRequestTracker`: a successful start stays a started foreground service; a terminal failure (including an Xray core start failure, which also clears "user wants VPN") releases its start request. Stop and destroy also cancel the live-metrics notification.
  - In `TUN_VPN` mode, `OpsDeckVpnService` binds `http-in` with a per-session random `SecureRandom` username/password (selecting an open ephemeral loopback port if `10809` is occupied) and shares it via `activeLocalHttpProxy` with `HttpTransport`. In `PROXY_ONLY` mode, `127.0.0.1:10809` remains unauthenticated for external apps.
- **Server tests in their own process (`ServerTestService.kt`, `ServerTestClient.kt`)**: Xray keeps the DNS client of direct traffic and the log output once per process, and the last core that started owns them. A test starts a core, so it runs in `:servertest`, which starts with the first test and exits 20 s after the last one. `OpsDeckApp` starts nothing else there (`AppProcess.isMain`), and the process must not touch settings or databases. `prepare()` starts it ahead of a group of tests, with two tries of 10 s. No second core ever starts beside a running VPN, and a configuration that ended the test process runs nowhere else: without the process, a server is judged by the time of its TCP connection. Only without a VPN a test may run in the main process.
- **Allowed sites (`VpnRoutePlan.kt`)**: where the address of a site can decide its way out, allowed sites go through a `loopback` outbound and meet the rules a second time as `allowed-in`, without the filters. Connections from the LAN use a second loopback and come back as `allowed-lan-in`, which the rules that protect the phone name too.
- **Bounded JNI Delay Probe Pool (`XrayCoreBridge.kt`)**: Runs concurrent server tests through a bounded 6-thread queued `ThreadPoolExecutor` (`LinkedBlockingQueue(64)`, `allowCoreThreadTimeOut(true)`), avoiding `RejectedExecutionException` when probing large server lists.
- **HTTP Connection Pool (`HttpTransport.kt`)**: Caches `OkHttpClient` instances per proxy endpoint & timeout pair over one shared `ConnectionPool`, routing external API calls through the local Xray proxy while VPN is connected with automatic direct fallback on `IOException`.

---

## 5. Telemetry Storage, Zero-Sleep Probes & Diagnostics

- **WAL Append-Only Metrics Store (`MetricsHistoryDatabase.kt`, `FleetMetricsHistory.kt`)**:
  - SQLite runs with Write-Ahead Logging (`enableWriteAheadLogging()`) and an indexed `(hostname, timestamp_ms)` table.
  - `FleetMetricsHistory.record` buffers incremental delta samples (`pendingSamples`) and flushes them transactionally via compiled `SQLiteStatement` (`appendBatchAndPrune`) instead of rewriting the whole database.
- **Zero-Sleep SSH Delta Telemetry (`NodeProbeScriptBuilder.kt`, `FleetDataRepository.kt`)**:
  - Tracks per-host `/proc/stat` and `/proc/net/dev` counter baselines (< 10-minute TTL). Warm refreshes run in a single pass with zero remote `sleep`, falling back to a brief `0.25s` window only on the initial cold probe.
- **Parallel Host Discovery & Concurrent Traceroute (`FleetDataRepository.kt`, `RealNetworkProbeEngine.kt`)**:
  - `probeAndDetectHost` probes candidate TCP ports concurrently (`3s` worst-case vs `15s` serial).
  - `probeTraceroute` executes TTL probes (`1..15`) in concurrent windows of 4 with bounded `ProcessBuilder` timeouts (`1.8s` + API-safe process cleanup) and no blocking reverse-DNS stalls on intermediate carrier hops.
- **Predictive Triage & TLS Chain Verification (`AiGatewayProbeEngine.kt`, `IncidentTriageEngine.kt`, `HealthAlertsSheet.kt`, `AiHealthAndSslWorker.kt`)**:
  - TLS inspections verify both platform `X509TrustManager` trust chains and `HostnameVerifier` domain matching (`isTrustedChain` / `trustWarning`), surfacing untrusted or expired certs as `CRITICAL` incidents.
  - `IncidentTriageEngine.rank` enforces globally unique `TriageIncident.id` keys (`claimIncidentId`) across alerts, trend rules, and mixed-case SSL domains, while `HealthAlertsSheet` preserves explicit empty snoozed lists without re-ranking snoozed alerts.

---

## 6. Security & Defaults

- **App Lock (`SecurityPreferences.kt`, `SecurityLockScreen.kt`, `ChangePinDialog.kt`)**: Supports 4–8 ASCII (`'0'..'9'`) digit PINs stored as salted `PBKDF2WithHmacSHA256` hashes (`120,000` iterations, constant-time `MessageDigest.isEqual` check) with transparent migration from legacy entries, 5-attempt exponential lockout, `ContextWrapper`-safe (`findFragmentActivity()`) Biometric unlock, and a visible fallback warning if Android Keystore degrades. Fresh installs keep `"1234"` working until the first unlock, which asks for a new PIN; turning the lock on requires a new non-default PIN first. A non-secret `custom_pin_set` marker makes the lock fail closed (biometrics or device screen lock only, then set a new PIN) when a custom PIN's hash or length can't be read (`SecurityPreferences.PinState.UNAVAILABLE`).
- **No compiled-in data**: no credential, IP, domain or fleet topology is compiled into the app. Everything comes from the `opsdeck-config` catalog (see §8).

---

## 7. Build & Verification

```bash
./gradlew :app:verifyQualityGate :core:common:testDebugUnitTest :core:ssh:testDebugUnitTest :core:ops:testDebugUnitTest :core:vpn:testDebugUnitTest :app:testPublicDebugUnitTest :app:lintPublicDebug :app:assemblePublicDebug :app:assemblePublicRelease --no-daemon
```

## Lifecycle notes (1.0 RC)
- App mode (`AppMode.kt`): `showServerTools` decides which `NavTab`s exist. `FleetWorkScheduler` refuses to schedule server checks while the tools are hidden, unless `keepServerChecks` is on; the user's own switch and interval are kept. `lockScope` limits the app lock to everything but the VPN and AdBlock tabs. `AppMode.setUp` decides the start values once per installation, before the first screen.
- Rotation: fleet state and the VPN state survive (ViewModel / service `StateFlow`); terminal tabs survive (process-global).
- Process death: fleet state comes back from disk caches; open sheets come back through `rememberSaveable` keys; terminal tabs and SFTP editor text do not.
- VPN restart: a successful start returns `START_STICKY`. Connect sets a "user wants VPN" flag that Disconnect and `onRevoke` clear, so when Android kills the service and restarts it with a null intent, it reconnects only while the user still wants the VPN; otherwise it stops. If Android refuses the foreground promotion, the service stops and shows why. Android's Always-on VPN still restarts it through `SERVICE_INTERFACE`, and `TunnelRouter` restores the saved mode.
- Background: the idle SSH sweep runs only while `MainScreen` is composed; background sync uses WorkManager.
- AdBlock DNS: the TUN hands Android the resolvers from `XrayConfigBuilder.tunDnsServers`; Xray answers port 53 itself (sinkhole first). Port 853 to the ad-blocking resolvers is blocked so Android's automatic Private DNS falls back to port 53 instead of bypassing the filter. DNS blocks by name before any allow rule for a connection can apply, so when an allowed domain overlaps `geosite:category-ads-all`, `GeositeAdsReader.prepareAdsRuntime` writes a copy without those entries (`geosite_ads_trimmed.dat`) for DNS; connections still use the full category after the allow rule.
- Battery: the traffic monitor stops while the screen is off, notification updates are capped at one per 10 s (30 s in battery saver), auto-switch checks back off to 120 s (screen off) and 300 s (Doze), retries of a server without traffic slow down from 15 s to 4 min (15 min with the screen off), SSH keepalives go from 45 s to 4 min in the background, workers close the SSH sessions they opened, there are no wake locks or alarms, and both Xray configs use the low-power level-8 policy when Low power mode is on.

## Modularization notes
- **VPN collaborators**: `VpnTunBuilder` isolates TUN/per-app rule configuration for pure-JVM verification.
- **Gradle modules** (since rc.8): `:app` depends on four pure library modules that have no Android or app imports. `:core:common` holds config, codecs, `SftpResult` and the `CoreLog` hook. `:core:ssh` holds `SshRoutingPolicy` (host and port choice on plain strings; the `FleetNode` overloads stay in the app as extensions in `SshRoutingPolicyNodes.kt`), `SshCommandCatalog` and `CommandLogFingerprint`. `:core:ops` holds the kinds of alerts with their buttons (`AlertKind`, `QuickFix`), the health limits (`HealthLimits`) and everything the app does on a server with one tap (`ServerTask`); a new alert or task is one entry there. `:core:vpn` holds `XrayConfigBuilder`, `XrayOutboundBuilder`, `ProxyUriCodec`, `ParsedVlessConfig` and `VpnRoutingMode`. The core modules log through `CoreLog`, which `OpsDeckApp` routes to `SafeLog`. `ArchitectureFitnessTest` fails the build if a core module gains an Android or app-only reference, and `verifyQualityGate` scans all four.
- **SFTP typed results**: `SftpDialogs.kt` is split from `SftpExplorerSheet.kt`; the `SftpResult` sealed class gives the dialogs typed results. Since rc.7 every mutating SFTP call (`writeFileResult`, `uploadBytesResult`, `createDirectoryResult`, `renamePathResult`, `deletePathResult`) returns its own failure text; there is no shared error field, and the Boolean wrappers only read `isSuccess`.
- **DI / testability contracts**: `CoreContracts.kt` (`KeyValueStore`, `InMemoryKeyValueStore`, `FleetInventoryStore`, `SshTransportGateway`, `VpnEngineGateway`) declared on `AppContainer` and verified in `ArchitectureRefactorVerificationTest.kt`. `FleetViewModel`, `MetricsViewModel`, `ConfigViewModel`, `NodeDetailViewModel`, `MaintenanceViewModel`, `IncidentQuickFixRunner` and `VpnTunnelSheet` use them. Since rc.5 nothing under `ui/` calls `SshEngine`, `FleetDataRepository` or `SshConnectionManager` actions directly: screens, sheets and ViewModels go through `AppContainer.fleetRepository` (`FleetRepositoryGateway`) and `AppContainer.sshSession` (`SshSessionGateway`), or the pure helpers `SshCommands` and `FleetNodeSupport` (`UiGateways.kt`). `Rc5UiEngineBoundaryTest` fails the build if a direct call comes back. The VPN service internals still call `XrayCoreBridge` directly by design.
- **Android 14+ readiness**: `android:enableOnBackInvokedCallback="true"` and extracted widget string resources.

## 8. Configuration engine (`config/`)

- **Format** (`ConfigFormat`, `ConfigEnvelope`, `ConfigSections`, `CanonicalJson`): `opsdeck-config` envelope with per-section versions, SHA-256 checksum over canonical `sections`, optional `secrets` block (`SecretsCodec`, PBKDF2 + AES-256-GCM via `model/PasswordAead`, AAD = checksum). Spec: `docs/config-format.md`.
- **Compatibility**: `ConfigMigrations` (v1 -> v2 chain, `StableIds` name-based UUIDs), `ConfigResidue` (unknown fields at any depth preserved by item identity and re-exported).
- **Engine**: `ConfigExporter` (effective values, secret-free by default) and `ConfigImporter` (prepare/validate -> preview diff -> Merge/Replace/Skip -> atomic apply with snapshot rollback -> summary). `ConfigDeviceBridge` is the only class touching storage; `PersistedStoreRegistry` declares every persisted store/key and `PersistedStoreRegistryTest` fails when one is missing.
- **Catalog** (`AppCatalog`): user-supplied catalog data (inventory, AI gateway, region rules, port-forward rules, GCP mapping, DNS domain), stored under `catalog_*` keys and read through `AppCatalog.current` by `FleetInventory`, `IncidentTriageEngine`, `SshPortForwardManager`, etc. Every list is empty until the user imports a config.
- **Seed** (`BuiltInSeed`): an optional flavor asset `seed-config.json` is imported on the first launch of a fresh install through `ConfigImporter`. The public flavor bundles no seed, so a fresh install takes the `NoSeedBundled` path and starts empty with the import flow on the Dashboard.

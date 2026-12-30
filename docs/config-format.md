# `opsdeck-config` — OpsDeck configuration file format

OpsDeck exports and imports its whole configuration as one JSON document. The same format is used for an
optional seed bundled by a private build (the public build bundles none and starts empty). Machine-readable schema:
[`docs/schema/opsdeck-config.schema.json`](schema/opsdeck-config.schema.json).

* Encoding: UTF-8 JSON (RFC 8259) with optional UTF-8 BOM stripping and strict parsing (no comments, no trailing commas, no trailing data, no control characters in keys or hostnames).
* File extension: `.json` (suggested name `opsdeck-config-YYYYMMDD-HHMM.json`).
* Limits (rejected before anything is written): 8 MB file, 5,000 items per list/object, 256 K characters per
  string, nesting depth 32, and bounded numeric scale/precision (`<= 1000`).

## 1. Envelope

```json
{
  "format": "opsdeck-config",
  "schemaVersion": 2,
  "minReaderVersion": 1,
  "appVersion": "1.1.0",
  "exportedAt": "2026-12-01T15:04:05Z",
  "sections": { "fleet.nodes": { "version": 1, "data": { "items": [] } } },
  "extensions": {},
  "secrets": null,
  "checksum": "sha256:3f5c…"
}
```

| Field | Type | Meaning |
|---|---|---|
| `format` | string | Always `opsdeck-config`. Anything else is rejected. |
| `schemaVersion` | int ≥ 1 | Envelope version of the writer. Current: **2**. |
| `minReaderVersion` | int ≥ 1 | Oldest reader that can use this file. A reader whose own schema version is lower **rejects** the file with "update the app". Raised only for breaking changes. |
| `appVersion` | string | App version that wrote the file (informational). |
| `exportedAt` | string | UTC ISO-8601 `yyyy-MM-ddTHH:mm:ssZ`. |
| `sections` | object | Section key → `{ "version": int, "data": any }` (plus optional future section wrapper metadata). |
| `extensions` | object | Free-form, owned by other tools / future versions. Preserved and re-exported untouched. |
| `secrets` | object \| absent | Encrypted (or, for locally bundled seeds, plaintext) credentials. See §4. |
| `checksum` | string | `sha256:` + hex SHA-256 of the **canonical JSON of `sections`** (§3). |

Unknown top-level fields are kept and written back on the next export.

## 2. Sections

Every section is `{ "version": <int>, "data": <payload> }` and can be imported on its own
(selective import). Sections are **secret-free**; credentials live only in `secrets`.

| Key | v | Payload (`data`) | Secret part (in `secrets`) |
|---|---|---|---|
| `fleet.nodes` | 1 | `items[]`: `uuid`, `hostname`, `builtIn`, `tailscaleIp`, `publicIp`, `privateIp`, `region`, `architecture`, `kernel`, `roles[]`, `sshPort`, `sshUser`, `provider`, `sshAuthMode` (`global`/`password`/`key`/`key_and_password`), `notes`, `oci{shape, availabilityDomain, bandwidthGbps, freeTier}`, `wakeOnLanMac` (optional); `tailscaleIpFixups[]`: `hostname`, `staleIps[]`, `replacementIp`; `tailscalePort22FallbackHosts[]`; `routingProbeHostname`; `defaultSshUser`, `defaultSshPort` (for nodes added in the app) | – |
| `fleet.dns` | 1 | `provider` (`cloudflare`), `domain`, `zoneId`, `records[]`: `hostname`, `record`, `dnsIp`, `proxied`, `ttl`, `status` | `fleet.dns.cloudflareApiToken` |
| `aiGateway` | 1 | `liteLlm{hostname, port, fallbackHosts[]}`, `ollama{…}`, `monitoredModels[]`, `sslTargetDomains[]` | – |
| `portForwardPresets` | 1 | `rules[]`: `label`, `remoteHost`, `remotePort`, `scheme`, `hostnames[]`, `roleKeywords[]`, `fallbackOnly` | – |
| `regionRules` | 1 | `detect[]{region, ipPrefixes[], nameContains[]}`, `defaultRegion`, `regions[]{code, displayName, shortCode, ociRegion}`, `triageOrder[]`, `triagePrefixes[]{prefix, shortCode}`, `triageDefaultShortCode`, `domainHostAliases{}` | – |
| `ssh.settings` | 1 | `routingMode` (`dual`/`public`/`tailscale`), `idleTimeoutMinutes`, `hasGlobalPrivateKey`*, `hasGlobalPassword`* | `ssh.credentials{privateKey, password, keyPassphrase}` |
| `ssh.snippets` | 1 | `items[]`: `uuid`, `id`, `name`, `command`, `description`, `isDestructive` (custom snippets only; an import ignores it, the app judges the command itself) | – |
| `ssh.bookmarks` | 1 | `items[]`: `uuid`, `user`, `host`, `port` | – |
| `ssh.startupCommands` | 1 | `commands{host: cmd}` (per-host command run when a terminal opens) | – |
| `ssh.hostOverrides` | 1 | `items[]`: `hostname`, `authMode` | `ssh.hostOverrides{host: {privateKey, password, keyPassphrase}}` |
| `ssh.knownHosts` | 1 | `strictHostKeyChecking`, `entries[]` (`[alias]:port type base64`) | – |
| `vpn` | 1 | `profiles[]`: `uuid`, `id`, `name`, `nodeHostname`, `routingModeOverride`, `adBlockOverride`, `countryCode`, `cdnAddressOverride`, `cdnPortOverride`, `endpoint`*; `activeProfileId`; `settings{}` (all other VPN settings: routing, AdBlock lists, per-app list, routes (`trafficRoutes`, `restDirect`, `onlyChosenCountries`, `place`, `placeRoutes`), switch rule, tunnel mode, MTU…) | `vpn.profileUris{id: uri}`, `vpn.adBlockListUrls[]` (list addresses with a login or token) |
| `cloudReIp` | 1 | `ociAccounts[]`: `key`, `region`, `tenancyOcid`, `userOcid`, `fingerprint`, `compartmentOcid`; `gcp{zone, instanceName, accessConfigName, nodeHostnames[], nodeRegions[]}` | `cloudReIp.ociPrivateKeys{key: pem}`, `cloudReIp.gcpServiceAccountJson` |
| `tailscale` | 1 | `tailnet`, `oauthClientId` | `tailscale{oauthClientSecret, apiKey}` |
| `security` | 1 | `lockEnabled`, `autoLockTimeoutSeconds`, `lockScope` (`APP`/`SERVER_TOOLS`) | `security{pinHash, pinSalt, pinLength}` |
| `sync` | 1 | `periodicSyncEnabled`, `intervalMinutes`, `wifiOnly`, `backgroundNotificationsEnabled` | – |
| `ui` | 1 | `themeMode` (`SYSTEM`/`LIGHT`/`DARK`), `liveRefreshSeconds`, `terminalFontSizeSp`, `showServerTools`, `keepServerChecks` | – |

\* informational, derived on export, ignored on import.

**Not exported (runtime cache, regenerated by the app):** cached node telemetry, benchmark history, metrics
SQLite, VPN latency history, AI gateway/SSL caches, alert dedup/dismissals, logs, AdBlock list downloads,
PIN lockout counters, last-sync bookkeeping, VPN per-profile last delay.

### Identity

List items carry a stable `uuid`, and import matches items by `uuid`, then by case-insensitive natural key (`hostname`, `id`,
`user@host:port`, `key`, `code`), **never by position**. New items get a deterministic name-based UUID
(`UUID.nameUUIDFromBytes("opsdeck:node:<hostname>")`, `…:bookmark:<user@host:port>`, `…:snippet:<id>`,
`…:vpnprofile:<id>`), so the same item has the same id everywhere; an id received
through an import is adopted and kept.

The `uuid` of a node is its ID, which stays the same when the node gets another name:

- A new node gets a random one. Only built-in nodes have the name-based one. Up to 1.1.0-rc.19 every node had it, so a
  name-based `uuid`, or none, says no more than the name, and such an item is matched by `hostname`.
- An item is the node with its `uuid`, else the one with its `hostname`, else a new one. In the second case the phone
  takes the `uuid` of the file, so that two phones agree from then on. A node whose name changed takes along what is
  kept under the name (startup command, SSH login, VPN servers, charts and so on).
- All other sections name a node by its `hostname`, and mean the node with that name in the same file. When another node
  of the phone already has the name, that one is called `<hostname>-2`.
- Two items never end up with the same `uuid`: the first keeps it and the next gets a new one.

## 3. Checksum

`checksum = "sha256:" + hex(SHA-256(UTF-8(canonical(sections))))`, where canonical JSON:

* omits object members whose value is `null` (so writers may emit or drop nulls);
* sorts object keys by UTF-16 code unit order, recursively;
* writes no whitespace;
* writes numbers normalized: integral values without fraction or exponent (`4000`, `-1`), other values as
  plain decimals with trailing zeros removed (`-1.5`), zero as `0`;
* escapes strings with only `\"`, `\\`, `\n`, `\r`, `\t`, `\b`, `\f` and `\u00XX` for other control characters.

A file whose checksum does not match is rejected. For hand-edited **plaintext** files, an omitted checksum is accepted
with a warning (or when checksum verification is explicitly bypassed). When `secrets.encoding == "aes-256-gcm"`,
a valid `checksum` is **strictly required** because it is bound as GCM associated data (AAD).

## 4. Secrets

* **Plain export** (default) has no `secrets` key. It contains no passwords, keys, tokens or proxy URIs, so it cannot
  bring VPN servers to another phone. A credential that is not set is left out of an encrypted export.
  Replacing with a file whose servers all lack a link keeps the servers of the phone.
* **Export with secrets** adds:

```json
"secrets": {
  "encoding": "aes-256-gcm",
  "kdf": "PBKDF2WithHmacSHA256",
  "iterations": 600000,
  "salt": "<base64, 16 bytes>",
  "iv": "<base64, 12 bytes>",
  "ciphertext": "<base64, AES-256-GCM output incl. 128-bit tag>"
}
```

  The plaintext is the JSON object described in the "Secret part" column (keys `ssh.credentials`,
  `ssh.hostOverrides`, `fleet.dns`, `vpn`, `cloudReIp`, `tailscale`, `security`). The key is derived with
  PBKDF2-HMAC-SHA256 from the user's non-blank password (min. 10 characters). Files made before 1.1.0-rc.17 have 100,000 iterations and may have a shorter password; they still open. The **checksum string is used as GCM associated data**, so secrets cannot be attached to other or
  modified sections. A wrong password, missing checksum, and tampering all fail authentication with distinct
  actionable errors; nothing is written.
* **`"encoding": "plaintext"`** with a `data` object is used for locally bundled seed files. Importing any external plaintext-secrets file shows a warning.
* Importing a file **without** secrets never clears credentials already on the device: a VPN profile keeps
  its current URI, a host override keeps its password, etc. A VPN profile that has no URI either in the file
  or on the device is skipped and listed in the import summary.

## 5. Compatibility

### Forward (newer file, older app)

* `minReaderVersion` > reader version → rejected before parsing sections ("update the app").
* Otherwise the file is read best-effort: unknown top-level envelope fields, `extensions`, unknown sections,
  future section wrapper metadata (e.g., `version > current` or extra wrapper keys), and unknown fields inside
  sections or list items (matched case-insensitively by item `uuid` or natural key via `ConfigResidue`) are
  stored on import and merged back losslessly into the next export. Section versions newer than the app produce
  a warning; known fields are still applied.

### Backward (older file, newer app)

Envelope and per-section migrations (`ConfigMigrations` + `SectionMigrations`) run in a deterministic chain:

| Step | Change |
|---|---|
| Envelope v1 → v2 | Adds deterministic `uuid` to `fleet.nodes.items`, `ssh.snippets.items`, `ssh.bookmarks.items`, and `vpn.profiles`. |
| Section normalizers | Normalizes legacy field aliases (removing consumed alias keys so they do not linger in residue) and enum variants: `ssh.settings.connMode` → `routingMode`, `sync.periodicSyncIntervalMinutes` → `intervalMinutes`, `ui.fontSize` → `terminalFontSizeSp`, and case-insensitive `themeMode`/`routingMode` values. `vpn.settings.tunnelMode`, `defaultRoutingMode`, `perAppMode` and `switchRule` accept any case and `-`/space for `_` (`proxy_only` → `PROXY_ONLY`); an unknown value adds an import warning and the default is used. |

## 6. Import modes

1. **Validate** — size/depth limits, strict JSON, envelope fields, section shapes, checksum, secrets/AAD shape.
2. **Dry-run preview** — per-section diff: added / changed / removed / unchanged items, field-level change summaries,
   applied migrations, compatibility warnings, and every new or changed startup command with its server, with quick
   presets (*Merge All*, *Replace All*, *Skip Unchanged*).
3. **Mode per section** — *Merge* (add + update, keep items not in the file), *Replace* (section becomes
   exactly the file's content), *Skip*. Selective import = choosing a subset of sections.
   - A blank text field in the file does not clear a filled-in one in *Merge*, and a missing or blank credential never
     clears one on the device in either mode. A passphrase moves together with its key.
   - VPN, *Merge*: a server with the same connection details as a saved one updates it and keeps its id here. Blocked
     sites, allowed sites, custom list URLs and app presets are joined; when one side blocks a site and the other allows
     it, the file decides. Every other VPN setting takes the file's value.
   - VPN, *Replace*: a setting the file does not contain keeps its value on the device.
4. **Atomic apply** — all affected stores and passthrough residue are snapshotted, written with synchronous commits,
   and restored to the snapshot if any step fails, followed by instant live runtime reload (`routingMode`, idle
   timeout, AdBlock lists, WorkManager schedules, VPN & ViewModel state). Malformed input never reaches this step.
5. **Summary** — counts per section, skipped VPN profiles, warnings. A running VPN is not restarted; the summary asks for a
   reconnect when its settings changed.

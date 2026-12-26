package com.opsdeck.app.model

/**
 * Centralized, unit-testable catalog of remote SSH shell commands.
 * Eliminates duplicated bash snippets across UI screens, dialogs, and fetchers.
 */
object SshCommandCatalog {

    /** POSIX single-quote escaping so hostnames, IPs, and paths can never break remote shell scripts. */
    fun shellQuote(arg: String): String = "'" + arg.replace("'", "'\\''") + "'" 

    /**
     * Extracts a live `vless://` REALITY or XHTTP share URI from either a Docker-hosted Xray
     * container or a systemd host Xray config on the target node. [dnsDomain] is the fleet DNS suffix used for
     * the XHTTP fallback host name (the app passes `AppCatalog.current.dnsDomain`).
     */
    fun extractXrayVlessUri(hostname: String, publicIp: String, dnsDomain: String): String {
        val safeHost = shellQuote(hostname.trim())
        val safeIp = shellQuote(publicIp.trim())
        val safeDomain = shellQuote(dnsDomain.trim().trim('.'))
        return """
        NODE_HOST=$safeHost
        NODE_IP=$safeIp
        DNS_DOMAIN=$safeDomain
        DIAL_IP="${'$'}NODE_IP"
        case "${'$'}NODE_IP" in *:*) DIAL_IP="[${'$'}NODE_IP]" ;; esac
        CONTENT=""
        CN=$( (sudo -n docker ps -q --filter name=xray 2>/dev/null || docker ps -q --filter name=xray 2>/dev/null) | head -n1)
        for CFG in /etc/xray/config.json /usr/local/etc/xray/config.json /opt/xray/config.json; do
            if sudo -n test -f "${'$'}CFG" 2>/dev/null || [ -f "${'$'}CFG" ]; then
                CONTENT=$(sudo -n cat "${'$'}CFG" 2>/dev/null || cat "${'$'}CFG" 2>/dev/null)
                [ -n "${'$'}CONTENT" ] && break
            fi
        done
        if [ -z "${'$'}CONTENT" ] && [ -n "${'$'}CN" ]; then
            # Official xtls/xray-core images keep the config in /usr/local/etc/xray; older stacks use /etc/xray
            for CCFG in /usr/local/etc/xray/config.json /etc/xray/config.json; do
                CONTENT=$(sudo -n docker exec "${'$'}CN" cat "${'$'}CCFG" 2>/dev/null || docker exec "${'$'}CN" cat "${'$'}CCFG" 2>/dev/null)
                [ -n "${'$'}CONTENT" ] && break
            done
        fi
        if [ -n "${'$'}CONTENT" ]; then
            UUID=""; XPATH=""; SNI=""; SID=""; PBK=""; FLOW=""; NET=""; PORT=""; PRIV=""
            SEC=""; TLS_SNI=""; WS_PATH=""; WS_HOST=""; XHOST_HDR=""; GRPC_SVC=""
            if command -v jq >/dev/null 2>&1; then
                IB='[.inbounds[]? | select(.protocol == "vless")][0]'
                UUID=$(printf '%s' "${'$'}CONTENT" | jq -r "${'$'}IB | .settings.clients[0].id // empty" 2>/dev/null)
                FLOW=$(printf '%s' "${'$'}CONTENT" | jq -r "${'$'}IB | .settings.clients[0].flow // empty" 2>/dev/null)
                PORT=$(printf '%s' "${'$'}CONTENT" | jq -r "${'$'}IB | .port // empty" 2>/dev/null)
                NET=$(printf '%s' "${'$'}CONTENT" | jq -r "${'$'}IB | .streamSettings.network // empty" 2>/dev/null)
                [ "${'$'}NET" = "raw" ] && NET="tcp"
                SEC=$(printf '%s' "${'$'}CONTENT" | jq -r "${'$'}IB | .streamSettings.security // empty" 2>/dev/null)
                TLS_SNI=$(printf '%s' "${'$'}CONTENT" | jq -r "${'$'}IB | .streamSettings.tlsSettings.serverName // empty" 2>/dev/null)
                XPATH=$(printf '%s' "${'$'}CONTENT" | jq -r "${'$'}IB | .streamSettings.xhttpSettings.path // empty" 2>/dev/null)
                XHOST_HDR=$(printf '%s' "${'$'}CONTENT" | jq -r "${'$'}IB | .streamSettings.xhttpSettings.host // empty" 2>/dev/null)
                WS_PATH=$(printf '%s' "${'$'}CONTENT" | jq -r "${'$'}IB | .streamSettings.wsSettings.path // empty" 2>/dev/null)
                WS_HOST=$(printf '%s' "${'$'}CONTENT" | jq -r "${'$'}IB | .streamSettings.wsSettings.headers.Host // empty" 2>/dev/null)
                GRPC_SVC=$(printf '%s' "${'$'}CONTENT" | jq -r "${'$'}IB | .streamSettings.grpcSettings.serviceName // empty" 2>/dev/null)
                SNI=$(printf '%s' "${'$'}CONTENT" | jq -r "${'$'}IB | .streamSettings.realitySettings.serverNames[0] // empty" 2>/dev/null)
                SID=$(printf '%s' "${'$'}CONTENT" | jq -r "${'$'}IB | .streamSettings.realitySettings.shortIds[0] // empty" 2>/dev/null)
                PRIV=$(printf '%s' "${'$'}CONTENT" | jq -r "${'$'}IB | .streamSettings.realitySettings.privateKey // empty" 2>/dev/null)
            else
                UUID=$(printf '%s' "${'$'}CONTENT" | grep -oE '"id"[[:space:]]*:[[:space:]]*"[^"]+"' | head -n1 | sed -E 's/.*"([^"]+)"/\1/')
                FLOW=$(printf '%s' "${'$'}CONTENT" | grep -oE '"flow"[[:space:]]*:[[:space:]]*"[^"]+"' | head -n1 | sed -E 's/.*"([^"]+)"/\1/')
                PORT=$(printf '%s' "${'$'}CONTENT" | grep -oE '"port"[[:space:]]*:[[:space:]]*[0-9]+' | head -n1 | sed -E 's/.*:[[:space:]]*([0-9]+)/\1/')
                NET=$(printf '%s' "${'$'}CONTENT" | grep -oE '"network"[[:space:]]*:[[:space:]]*"[^"]+"' | head -n1 | sed -E 's/.*"([^"]+)"/\1/')
                [ "${'$'}NET" = "raw" ] && NET="tcp"
                XPATH=$(printf '%s' "${'$'}CONTENT" | grep -oE '"path"[[:space:]]*:[[:space:]]*"[^"]+"' | head -n1 | sed -E 's/.*"([^"]+)"/\1/')
                SNI=$(printf '%s' "${'$'}CONTENT" | grep -oE '"serverNames"[[:space:]]*:[[:space:]]*\[[[:space:]]*"[^"]+"' | head -n1 | sed -E 's/.*"([^"]+)"/\1/')
                SID=$(printf '%s' "${'$'}CONTENT" | grep -oE '"shortIds"[[:space:]]*:[[:space:]]*\[[[:space:]]*"[^"]+"' | head -n1 | sed -E 's/.*"([^"]+)"/\1/')
                PRIV=$(printf '%s' "${'$'}CONTENT" | grep -oE '"privateKey"[[:space:]]*:[[:space:]]*"[^"]+"' | head -n1 | sed -E 's/.*"([^"]+)"/\1/')
            fi
            if [ -n "${'$'}PRIV" ]; then
                if command -v xray >/dev/null 2>&1; then
                    PBK=$(xray x25519 -i "${'$'}PRIV" 2>/dev/null | awk -F': *' '/Public key|Password/ {print ${'$'}2; exit}')
                elif [ -n "${'$'}CN" ]; then
                    PBK=$(sudo -n docker exec "${'$'}CN" xray x25519 -i "${'$'}PRIV" 2>/dev/null | awk -F': *' '/Public key|Password/ {print ${'$'}2; exit}')
                    [ -z "${'$'}PBK" ] && PBK=$(docker exec "${'$'}CN" xray x25519 -i "${'$'}PRIV" 2>/dev/null | awk -F': *' '/Public key|Password/ {print ${'$'}2; exit}')
                fi
            fi
            if [ -n "${'$'}UUID" ]; then
                if [ -n "${'$'}SNI" ]; then
                    LINK="vless://${'$'}UUID@${'$'}DIAL_IP:${'$'}{PORT:-443}?type=${'$'}{NET:-tcp}&security=reality&sni=${'$'}SNI&fp=chrome"
                    [ -n "${'$'}SID" ] && LINK="${'$'}LINK&sid=${'$'}SID"
                    [ -n "${'$'}PBK" ] && LINK="${'$'}LINK&pbk=${'$'}PBK"
                    [ -n "${'$'}FLOW" ] && LINK="${'$'}LINK&flow=${'$'}FLOW"
                    [ "${'$'}{NET:-tcp}" = "xhttp" ] && [ -n "${'$'}XPATH" ] && LINK="${'$'}LINK&path=${'$'}XPATH"
                    echo "${'$'}LINK#${'$'}NODE_HOST-reality"
                else
                    EFF_NET="${'$'}{NET:-xhttp}"
                    EFF_SEC="${'$'}{SEC:-tls}"
                    P=${'$'}{XPATH:-/xhttp}
                    if [ "${'$'}EFF_NET" = "xhttp" ] && [ -n "${'$'}DNS_DOMAIN" ]; then
                        XHOST="${'$'}NODE_HOST.${'$'}DNS_DOMAIN"
                        echo "vless://${'$'}UUID@${'$'}XHOST:443?type=xhttp&security=tls&sni=${'$'}XHOST&host=${'$'}XHOST&path=${'$'}P#${'$'}NODE_HOST-xhttp"
                    else
                        DIAL_HOST="${'$'}DIAL_IP"
                        EFF_PORT="${'$'}{PORT:-443}"
                        if [ -n "${'$'}DNS_DOMAIN" ] && [ "${'$'}EFF_SEC" = "tls" ]; then
                            XHOST="${'$'}NODE_HOST.${'$'}DNS_DOMAIN"
                            DIAL_HOST="${'$'}XHOST"
                        fi
                        LINK="vless://${'$'}UUID@${'$'}DIAL_HOST:${'$'}EFF_PORT?type=${'$'}EFF_NET&security=${'$'}EFF_SEC"
                        if [ -n "${'$'}TLS_SNI" ]; then
                            LINK="${'$'}LINK&sni=${'$'}TLS_SNI"
                        elif [ -n "${'$'}DNS_DOMAIN" ] && [ "${'$'}EFF_SEC" = "tls" ]; then
                            LINK="${'$'}LINK&sni=${'$'}XHOST"
                        fi
                        case "${'$'}EFF_NET" in
                            ws)
                                [ -n "${'$'}WS_HOST" ] && LINK="${'$'}LINK&host=${'$'}WS_HOST"
                                [ -n "${'$'}{WS_PATH:-${'$'}XPATH}" ] && LINK="${'$'}LINK&path=${'$'}{WS_PATH:-${'$'}XPATH}"
                                ;;
                            grpc)
                                [ -n "${'$'}GRPC_SVC" ] && LINK="${'$'}LINK&serviceName=${'$'}GRPC_SVC"
                                ;;
                            xhttp|splithttp)
                                [ -n "${'$'}XHOST_HDR" ] && LINK="${'$'}LINK&host=${'$'}XHOST_HDR"
                                [ -n "${'$'}XPATH" ] && LINK="${'$'}LINK&path=${'$'}XPATH"
                                ;;
                            *)
                                [ -n "${'$'}XPATH" ] && LINK="${'$'}LINK&path=${'$'}XPATH"
                                ;;
                        esac
                        [ -n "${'$'}FLOW" ] && LINK="${'$'}LINK&flow=${'$'}FLOW"
                        echo "${'$'}LINK#${'$'}NODE_HOST-${'$'}EFF_NET"
                    fi
                fi
                exit 0
            fi
        fi
    """.trimIndent()
    }

    private val SAFE_SNI_REGEX = Regex("^[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?(?:\\.[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?)+$")

    /**
     * Safely updates `realitySettings.target`/`dest` (`<sni>:443`) and `realitySettings.serverNames` (`["<sni>"]`)
     * in the target VPS's Xray `config.json` (auto-detecting Docker bind mounts or systemd host paths),
     * backs up `config.json.bak` first, writes in-place via `tee` (preserving Docker single-file bind-mount inodes),
     * and restarts Xray. Returns null if [newSni] is not a valid domain.
     */
    fun updateXrayRealitySni(newSni: String): String? {
        val clean = newSni.trim().lowercase()
        if (!SAFE_SNI_REGEX.matches(clean)) return null
        val qSni = shellQuote(clean)
        return """
        NEW_SNI=$qSni
        TARGET=""
        CN=${'$'}( (sudo -n docker ps -q --filter name=xray 2>/dev/null || docker ps -q --filter name=xray 2>/dev/null) | head -n1)
        for CFG in /etc/xray/config.json /usr/local/etc/xray/config.json /opt/xray/config.json; do
            if sudo -n test -f "${'$'}CFG" 2>/dev/null || [ -f "${'$'}CFG" ]; then
                TARGET="${'$'}CFG"
                break
            fi
        done
        if [ -z "${'$'}TARGET" ] && [ -n "${'$'}CN" ]; then
            TARGET=${'$'}(sudo -n docker inspect "${'$'}CN" --format '{{range .Mounts}}{{if or (eq .Destination "/etc/xray/config.json") (eq .Destination "/usr/local/etc/xray/config.json")}}{{.Source}}{{end}}{{if or (eq .Destination "/etc/xray") (eq .Destination "/usr/local/etc/xray")}}{{.Source}}/config.json{{end}}{{end}}' 2>/dev/null || docker inspect "${'$'}CN" --format '{{range .Mounts}}{{if or (eq .Destination "/etc/xray/config.json") (eq .Destination "/usr/local/etc/xray/config.json")}}{{.Source}}{{end}}{{if or (eq .Destination "/etc/xray") (eq .Destination "/usr/local/etc/xray")}}{{.Source}}/config.json{{end}}{{end}}' 2>/dev/null)
        fi
        if [ -z "${'$'}TARGET" ]; then
            echo "ERROR: No host Xray config.json found (checked /etc/xray, /usr/local/etc/xray, /opt/xray, and Docker mounts)"
            exit 1
        fi
        if ! (sudo -n cp "${'$'}TARGET" "${'$'}TARGET.bak" 2>/dev/null || cp "${'$'}TARGET" "${'$'}TARGET.bak"); then
            echo "ERROR: Failed creating backup ${'$'}TARGET.bak; aborting without modifying config"
            exit 1
        fi
        TMP_OUT=${'$'}(mktemp /tmp/xray_sni_update_XXXXXX.json 2>/dev/null || echo "/tmp/xray_sni_update_${'$'}${ '$' }.json")
        chmod 600 "${'$'}TMP_OUT" 2>/dev/null || true
        trap 'rm -f "${'$'}TMP_OUT"' EXIT
        write_privileged_inplace() {
            sudo -n sh -c 'cat "${'$'}1" > "${'$'}2"' _ "${'$'}1" "${'$'}2" 2>/dev/null || sh -c 'cat "${'$'}1" > "${'$'}2"' _ "${'$'}1" "${'$'}2" 2>/dev/null
        }
        restore_backup() {
            if sudo -n test -s "${'$'}TARGET.bak" 2>/dev/null || [ -s "${'$'}TARGET.bak" ]; then
                write_privileged_inplace "${'$'}TARGET.bak" "${'$'}TARGET"
                return ${'$'}?
            fi
            return 1
        }
        if command -v jq >/dev/null 2>&1; then
            (sudo -n cat "${'$'}TARGET" 2>/dev/null || cat "${'$'}TARGET") | jq --arg sni "${'$'}NEW_SNI" '(.inbounds[]? | select(.streamSettings.realitySettings != null) | .streamSettings.realitySettings) |= ((if has("target") then .target = (${'$'}sni + ":443") else .dest = (${'$'}sni + ":443") end) | .serverNames = [${'$'}sni])' > "${'$'}TMP_OUT"
        elif command -v python3 >/dev/null 2>&1; then
            (sudo -n cat "${'$'}TARGET" 2>/dev/null || cat "${'$'}TARGET") | python3 -c 'import json,sys; d=json.load(sys.stdin); s=sys.argv[1]; [rs.update({("target" if "target" in rs else "dest"): s+":443", "serverNames": [s]}) for ib in d.get("inbounds",[]) for rs in [ib.get("streamSettings",{}).get("realitySettings")] if isinstance(rs, dict)]; json.dump(d, sys.stdout, indent=2)' "${'$'}NEW_SNI" > "${'$'}TMP_OUT"
        else
            echo "ERROR: Neither jq nor python3 available on remote host"
            exit 1
        fi
        if [ ! -s "${'$'}TMP_OUT" ]; then
            echo "ERROR: Generated empty config.json; keeping original untouched"
            exit 1
        fi
        if ! write_privileged_inplace "${'$'}TMP_OUT" "${'$'}TARGET"; then
            if restore_backup; then
                echo "ERROR: Failed writing updated config to ${'$'}TARGET (restored backup)"
            else
                echo "ERROR: Failed writing updated config to ${'$'}TARGET; rollback failed, manual fix needed: ${'$'}TARGET.bak"
            fi
            exit 1
        fi
        if [ -n "${'$'}CN" ]; then
            (sudo -n docker restart "${'$'}CN" >/dev/null 2>&1 || docker restart "${'$'}CN" >/dev/null 2>&1) || {
                if restore_backup; then
                    (sudo -n docker restart "${'$'}CN" >/dev/null 2>&1 || docker restart "${'$'}CN" >/dev/null 2>&1) || true
                    echo "ERROR: Failed restarting Docker container ${'$'}CN (restored backup)"
                else
                    echo "ERROR: Failed restarting Docker container ${'$'}CN; rollback failed, manual fix needed: ${'$'}TARGET.bak"
                fi
                exit 1
            }
        else
            (sudo -n systemctl restart xray >/dev/null 2>&1 || systemctl restart xray >/dev/null 2>&1) || {
                if restore_backup; then
                    (sudo -n systemctl restart xray >/dev/null 2>&1 || systemctl restart xray >/dev/null 2>&1) || true
                    echo "ERROR: Failed restarting xray systemd service (restored backup)"
                else
                    echo "ERROR: Failed restarting xray systemd service; rollback failed, manual fix needed: ${'$'}TARGET.bak"
                fi
                exit 1
            }
        fi
        echo "OK: Updated REALITY SNI to ${'$'}NEW_SNI (${'$'}TARGET)"
        """.trimIndent()
    }

    const val XRAY_LOGS: String =
        "CN=$( (sudo -n docker ps -q --filter name=xray 2>/dev/null || docker ps -q --filter name=xray 2>/dev/null) | head -n1); if [ -n \"\$CN\" ]; then sudo -n docker logs --tail 60 \"\$CN\" 2>&1 || docker logs --tail 60 \"\$CN\" 2>&1; else sudo -n journalctl -u xray -n 60 --no-pager 2>&1; fi"

    const val RESTART_XRAY: String =
        "CN=$( (sudo -n docker ps -q --filter name=xray 2>/dev/null || docker ps -q --filter name=xray 2>/dev/null) | head -n1); if [ -n \"\$CN\" ]; then sudo -n docker restart \"\$CN\" 2>&1 || docker restart \"\$CN\" 2>&1; else sudo -n systemctl restart xray 2>&1 && sudo -n systemctl is-active xray; fi"

    const val RESTART_LITELLM: String =
        "sudo -n docker restart litellm 2>/dev/null || sudo -n systemctl restart litellm 2>/dev/null || docker restart litellm 2>/dev/null || systemctl restart litellm"

    const val RESTART_OLLAMA: String =
        "sudo -n systemctl restart ollama 2>/dev/null || sudo -n docker restart ollama 2>/dev/null || systemctl restart ollama 2>/dev/null || docker restart ollama"

    const val CERT_STATUS: String =
        "sudo -n certbot certificates 2>&1 || certbot certificates 2>&1 || echo 'certbot not available'"

    const val RENEW_CERTS: String =
        "sudo -n certbot renew --no-random-sleep-on-renew 2>&1 || { echo 'certbot renew failed (needs passwordless sudo)'; false; }"

    const val CLEAR_KERNEL_CACHE: String =
        "sudo -n sync && sudo -n sysctl -w vm.drop_caches=3 || (sync && sysctl -w vm.drop_caches=3)"

    const val DISK_USAGE: String =
        "df -h / 2>/dev/null; echo; (sudo -n du -xh / --max-depth=1 2>/dev/null || du -xh ~ --max-depth=1 2>/dev/null) | sort -rh | head -n 8"

    /** `ufw reload` also succeeds when ufw is off and nothing was loaded, so its text decides. */
    const val RELOAD_UFW: String =
        "OUT=$(LC_ALL=C sudo -n ufw reload 2>&1); RC=$?; echo \"\$OUT\"; case \"\$OUT\" in *'not enabled'*) RC=1;; esac; [ \"\$RC\" -eq 0 ]"

    fun processesOrFailedUnits(isFailedServiceAlert: Boolean): String =
        if (isFailedServiceAlert) {
            "systemctl --failed --no-pager 2>/dev/null | head -n 10 || ps -eo pid,pcpu,pmem,comm --sort=-pcpu | head -n 6"
        } else {
            "ps -eo pid,pcpu,pmem,comm --sort=-pcpu | head -n 6"
        }

    const val TAILSCALE_STATUS: String =
        "tailscale status 2>/dev/null || sudo -n tailscale status 2>&1"

    const val TAILSCALE_RELAY_STATUS: String =
        "echo '=== TAILSCALE ==='; (tailscale status 2>/dev/null || sudo -n tailscale status 2>&1 | head -n 25); echo '=== DERP / EXIT ==='; (sudo -n docker ps --filter name=derp --format '{{.Names}} {{.Status}}' 2>/dev/null || true); tailscale netcheck 2>/dev/null | head -n 15 || true"

    const val UFW_STATUS: String =
        "sudo -n ufw status verbose 2>/dev/null || sudo -n iptables -L -n --line-numbers 2>&1 | head -n 40"

    const val OLLAMA_MODELS: String =
        "ollama list 2>/dev/null || sudo -n docker exec ollama ollama list 2>&1 || docker exec ollama ollama list 2>&1"

    const val LITELLM_LOGS: String =
        "sudo -n docker logs --tail 50 litellm 2>&1 || docker logs --tail 50 litellm 2>&1 || sudo -n journalctl -u litellm -n 50 --no-pager 2>&1"
}

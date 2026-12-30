package com.opsdeck.app.model

/**
 * Centralized, unit-testable catalog of remote SSH shell commands.
 * Eliminates duplicated bash snippets across UI screens, dialogs, and fetchers.
 */
object SshCommandCatalog {

    /** Has the server itself ask idle connections for a sign of life, so that a router does not forget them. */
    const val SERVER_SIDE_KEEPALIVE =
        "printf 'ClientAliveInterval 60\\nClientAliveCountMax 3\\n' | sudo tee /etc/ssh/sshd_config.d/99-opsdeck-keepalive.conf >/dev/null && (sudo sshd -t || { sudo rm -f /etc/ssh/sshd_config.d/99-opsdeck-keepalive.conf; exit 1; }) && (sudo systemctl reload sshd 2>/dev/null || sudo systemctl reload ssh)"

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

    /** Many small systems have only root and no sudo. There `sudo -n x` runs x itself. */
    private const val ROOT_WITHOUT_SUDO =
        "[ \"\$(id -u)\" = 0 ] && ! command -v sudo >/dev/null 2>&1 && sudo() { shift; \"\$@\"; }; "

    /**
     * Finds the container of the service `NAME` into `CN`, by its name or image, because Compose calls it
     * for example `litellm-litellm-1`. A running one comes first, a database, an exporter or a web page beside it never counts
     * (`open-webui:ollama` has Ollama inside).
     * `CN` stays empty when the service is a system service instead. `ASKED` is empty when Docker did not answer.
     */
    private const val FIND_SERVICE =
        ROOT_WITHOUT_SUDO +
            "dk() { if [ -n \"\$AS\" ]; then sudo -n docker \"\$@\"; else docker \"\$@\"; fi; }; " +
            "AS=; ASKED=; if sudo -n docker ps -q >/dev/null 2>&1; then AS=1; ASKED=1; elif docker ps -q >/dev/null 2>&1; then ASKED=1; fi; " +
            "CN=\$(dk ps -a --format '{{.Names}}|{{.Image}}|{{.Status}}' 2>/dev/null | awk -F'|' -v n=\"\$NAME\" '{ " +
            "split(\$1, a, \",\"); c = tolower(a[1]); i = tolower(\$2); b = index(i, \":\" n) > 0; " +
            "if (!b && (c \" \" i) ~ /exporter|postgres|mysql|mariadb|mongo|redis|webui|[-_]db([-_ ]|\$)/) next; " +
            "sub(/^.*\\//, \"\", i); sub(/[:@].*\$/, \"\", i); " +
            "same = (b || c == n || c ~ (\"[-_]\" n \"[-_][0-9]+\$\") || index(i, n) > 0); if (!same && index(c, n) == 0) next; " +
            "s = 1 + (same ? 10 : 0) + (\$3 ~ /^Up/ ? 4 : 0) + (c == n ? 1 : 0); " +
            "if (s > best) { best = s; r = (s > 14 ? \"+\" : \"\") a[1] } } END { print r }'); " +
            "UNIT=\$(systemctl is-active \"\$NAME\" 2>/dev/null); " +
            "case \"\$CN\" in +*) CN=\${CN#+};; ?*) case \"\$UNIT\" in active|activating|reloading|failed) CN=;; esac;; esac; "

    private const val DOCKER_NOTE =
        "[ -n \"\$ASKED\" ] || [ \"\$UNIT\" = active ] || ! command -v docker >/dev/null 2>&1 || echo 'Docker did not answer. This login may not be allowed to use it.'; "

    private const val SERVICE_LOGS =
        FIND_SERVICE +
            "if [ -n \"\$CN\" ]; then dk logs --tail \"\$N\" \"\$CN\" 2>&1; else " + DOCKER_NOTE +
            "sudo -n journalctl -u \"\$NAME\" -n \"\$N\" --no-pager 2>/dev/null || journalctl -u \"\$NAME\" -n \"\$N\" --no-pager 2>&1; fi"

    private const val RESTART_SERVICE =
        FIND_SERVICE +
            "if [ -n \"\$CN\" ]; then dk restart \"\$CN\" 2>&1; else " + DOCKER_NOTE +
            "{ sudo -n systemctl restart \"\$NAME\" 2>&1 || { [ \"\$(id -u)\" != 0 ] && systemctl restart \"\$NAME\" 2>&1; }; } && systemctl is-active \"\$NAME\"; fi"

    /** Sets `ST`. "unknown" when neither Docker nor systemd could say it. */
    private const val SERVICE_STATE =
        FIND_SERVICE +
            "if [ \"\$UNIT\" = active ]; then ST=active; " +
            "elif [ -n \"\$CN\" ]; then ST=\$(dk inspect -f '{{.State.Status}}' \"\$CN\" 2>/dev/null); ST=\${ST:-unknown}; " +
            "elif [ \"\$UNIT\" = failed ] || [ -n \"\$ASKED\" ]; then ST=stopped; " +
            "elif [ -z \"\$UNIT\" ] || command -v docker >/dev/null 2>&1; then ST=unknown; else ST=stopped; fi; "

    const val XRAY_LOGS: String = "NAME=xray; N=60; " + SERVICE_LOGS

    const val RESTART_XRAY: String = "NAME=xray; " + RESTART_SERVICE

    const val RESTART_LITELLM: String = "NAME=litellm; " + RESTART_SERVICE

    const val RESTART_OLLAMA: String = "NAME=ollama; " + RESTART_SERVICE

    /** Prints `AI_STATUS|<service>|<state>` for LiteLLM and Ollama. */
    const val AI_STATUS: String =
        "NAME=litellm; " + SERVICE_STATE + "echo \"AI_STATUS|LiteLLM|\$ST\"; " +
            "NAME=ollama; " + SERVICE_STATE + "echo \"AI_STATUS|Ollama|\$ST\""

    const val CERT_STATUS: String =
        ROOT_WITHOUT_SUDO + "sudo -n certbot certificates 2>&1 || certbot certificates 2>&1 || echo 'certbot not available'"

    const val RENEW_CERTS: String =
        ROOT_WITHOUT_SUDO + "sudo -n certbot renew --no-random-sleep-on-renew 2>&1 || { " +
            "if sudo -n true 2>/dev/null; then echo 'certbot renew failed'; else echo 'certbot renew failed (needs passwordless sudo)'; fi; false; }"

    const val CLEAR_KERNEL_CACHE: String =
        "sudo -n sync && sudo -n sysctl -w vm.drop_caches=3 || (sync && sysctl -w vm.drop_caches=3)"

    /** `du` stops after 35 seconds, before the task runs into its own time limit and loses everything it printed. */
    const val DISK_USAGE: String =
        ROOT_WITHOUT_SUDO +
            "df -h / 2>/dev/null; echo; " +
            "S='if command -v timeout >/dev/null 2>&1; then exec timeout 35 du -xh -d 1 \"\$1\"; else exec du -xh -d 1 \"\$1\"; fi'; " +
            "if sudo -n true 2>/dev/null; then OUT=\$(sudo -n sh -c \"\$S\" _ / 2>/dev/null); else OUT=\$(sh -c \"\$S\" _ ~ 2>/dev/null); fi; RC=\$?; " +
            "printf '%s\\n' \"\$OUT\" | sort -rh | head -n 8; " +
            "case \"\$RC\" in 124|143) echo 'Stopped after 35 seconds, so this list is not complete.';; esac"

    /** `ufw reload` also succeeds when ufw is off and nothing was loaded, so its text decides. */
    const val RELOAD_UFW: String =
        ROOT_WITHOUT_SUDO +
            "OUT=\$(export LC_ALL=C; sudo -n ufw reload 2>&1); RC=\$?; echo \"\$OUT\"; case \"\$OUT\" in *'not enabled'*) RC=1;; esac; [ \"\$RC\" -eq 0 ]"

    /**
     * Reboot detached from the SSH channel: the session dies mid-reboot, so a foreground `reboot` reports
     * failure (and could be re-run by the dead-session retry). Pre-checks root / passwordless sudo instead.
     */
    const val SAFE_REBOOT: String =
        "if [ \"\$(id -u)\" = \"0\" ]; then nohup sh -c 'sleep 1; reboot || shutdown -r now' >/dev/null 2>&1 & echo REBOOT_SCHEDULED; " +
            "elif sudo -n true 2>/dev/null; then nohup sh -c 'sleep 1; sudo -n reboot || sudo -n shutdown -r now' >/dev/null 2>&1 & echo REBOOT_SCHEDULED; " +
            "else echo 'Reboot requires root or passwordless sudo (sudo -n)' >&2; exit 1; fi"

    /** The `ps` of small systems (busybox) cannot sort, their `top` does. */
    private const val BUSY_PROCESSES =
        "if OUT=\$(ps -eo pid,pcpu,pmem,comm --sort=-pcpu 2>/dev/null); then printf '%s\\n' \"\$OUT\" | head -n 6; else top -b -n 1 | head -n 12; fi"

    fun processesOrFailedUnits(isFailedServiceAlert: Boolean): String =
        if (isFailedServiceAlert) {
            "if OUT=\$(systemctl --failed --no-pager 2>/dev/null); then printf '%s\\n' \"\$OUT\" | head -n 10; " +
                "else echo 'This system does not use systemd, so failed services cannot be listed. The busiest processes:'; $BUSY_PROCESSES; fi"
        } else {
            BUSY_PROCESSES
        }

    const val TAILSCALE_STATUS: String =
        ROOT_WITHOUT_SUDO + "tailscale status 2>/dev/null || sudo -n tailscale status 2>&1"

    const val TAILSCALE_RELAY_STATUS: String =
        ROOT_WITHOUT_SUDO + "echo '=== TAILSCALE ==='; (tailscale status 2>/dev/null || sudo -n tailscale status 2>&1 | head -n 25); echo '=== DERP / EXIT ==='; (sudo -n docker ps --filter name=derp --format '{{.Names}} {{.Status}}' 2>/dev/null || true); tailscale netcheck 2>/dev/null | head -n 15 || true"

    const val UFW_STATUS: String =
        ROOT_WITHOUT_SUDO +
            "sudo -n ufw status verbose 2>/dev/null || { OUT=\$(sudo -n iptables -L -n --line-numbers 2>&1); RC=\$?; printf '%s\\n' \"\$OUT\" | head -n 40; [ \"\$RC\" -eq 0 ]; }"

    const val OLLAMA_MODELS: String =
        "ollama list 2>/dev/null || { NAME=ollama; " + FIND_SERVICE + "if [ -n \"\$CN\" ]; then dk exec \"\$CN\" ollama list 2>&1; else " + DOCKER_NOTE + "ollama list 2>&1; fi; }"

    const val LITELLM_LOGS: String = "NAME=litellm; N=50; " + SERVICE_LOGS
}

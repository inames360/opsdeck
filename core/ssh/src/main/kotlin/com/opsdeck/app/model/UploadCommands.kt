package com.opsdeck.app.model

/**
 * The shell side of an upload, for servers without SFTP and for folders the login may only change with sudo:
 * [prepare] finds a place for the temporary file, [receive] fills it from the standard input, [finish] puts it in place.
 */
object UploadCommands {
    /** Where the data goes first. [target] is the file behind a link. */
    data class Place(val temp: String, val target: String, val withSudo: Boolean)

    const val DISK_FULL = "Not enough free space on the server. Nothing was changed."
    const val IS_FOLDER = "A folder with this name is already there."
    const val INCOMPLETE = "Not all data arrived on the server. Nothing was changed."

    private const val PLACE_OWN = "od_upload_own"
    private const val PLACE_SUDO = "od_upload_sudo"
    private const val PLACE_TARGET = "od_upload_target"
    private const val REFUSED = "od_upload_refused"

    fun tempName(uploadId: String): String = ".od_upload_$uploadId"

    private fun quote(path: String): String = SshRoutingPolicy.shellQuote(path)

    /**
     * The temporary file is beside the target, so that the last step is only a rename. Where neither this login nor sudo
     * may write to the folder, but the file itself is writable, it goes to /tmp. Redirections are tried in a subshell,
     * because a failed one ends some shells.
     */
    fun prepare(path: String, uploadId: String, sizeBytes: Long): String {
        val beside = "\"\$d/${tempName(uploadId)}\""
        val neededKb = (sizeBytes.coerceAtLeast(0L) + 1023L) / 1024L
        return "f=${quote(path)}; if [ -L \"\$f\" ]; then r=\$(readlink -f \"\$f\") && [ -n \"\$r\" ] && f=\$r; fi; " +
            "if [ -d \"\$f\" ]; then echo '$IS_FOLDER' >&2; echo $REFUSED; else " +
            "d=\$(dirname \"\$f\"); t=$beside; w=; umask 077; rm -f \"\$t\" 2>/dev/null; " +
            "if ( : > \"\$t\" ) 2>/dev/null; then w=$PLACE_OWN; " +
            "elif sudo -n sh -c 'umask 077; rm -f \"\$1\"; : > \"\$1\"' sh \"\$t\" 2>/dev/null; then w=$PLACE_SUDO; " +
            "elif [ -w \"\$f\" ] && t=/tmp/.od_stage_$uploadId && ( : > \"\$t\" ) 2>/dev/null; then w=$PLACE_OWN; " +
            "else ( : > $beside ); echo $REFUSED; fi; " +
            "if [ -n \"\$w\" ]; then free=\$(df -Pk \"\$(dirname \"\$t\")\" 2>/dev/null | awk 'NR==2 && \$2>0 {print \$4}' 2>/dev/null); " +
            "case \"\$free\" in ''|*[!0-9]*) free=$neededKb;; esac; " +
            "if [ \"\$free\" -lt $neededKb ]; then rm -f \"\$t\" 2>/dev/null || sudo -n rm -f \"\$t\"; echo '$DISK_FULL' >&2; echo $REFUSED; " +
            "else printf '%s\\n%s\\n%s\\n%s\\n' \"\$w\" \"\$t\" $PLACE_TARGET \"\$f\"; fi; fi; fi"
    }

    /** Null when the server did not give a place. Then [wasRefused] tells a refusal from a login without a shell. */
    fun placeOf(output: String): Place? {
        val withSudo = output.contains("$PLACE_SUDO\n")
        val answer = output.substringAfter(if (withSudo) "$PLACE_SUDO\n" else "$PLACE_OWN\n", "")
        val temp = answer.substringBefore("\n$PLACE_TARGET\n", "")
        val target = answer.substringAfter("\n$PLACE_TARGET\n", "").removeSuffix("\n")
        return if (temp.isEmpty() || target.isEmpty()) null else Place(temp, target, withSudo)
    }

    fun wasRefused(output: String): Boolean = output.contains(REFUSED)

    fun receive(place: Place): String =
        if (place.withSudo) "sudo -n sh -c 'cat > \"\$1\"' sh ${quote(place.temp)}" else "cat > ${quote(place.temp)}"

    /**
     * A rename keeps the old file whole until the new one is complete. Mode and owner are copied first. Where that is not
     * allowed, the content is copied into the old file like after an edit. The temporary file is gone afterwards.
     * The answer is that of [RemoteFiles.stagedCopyOutcome].
     */
    fun finish(place: Place, sizeBytes: Long): String {
        val temp = quote(place.temp)
        val target = quote(place.target)
        val rename = "'if [ -e \"\$2\" ]; then m=\$(stat -c %a \"\$2\") && o=\$(stat -c %u:%g \"\$2\") && " +
            "{ [ \"\$(stat -c %u:%g \"\$1\")\" = \"\$o\" ] || chown \"\$o\" \"\$1\"; } && chmod \"\${m#\${m%???}}\" \"\$1\"; " +
            "else chmod \"\$(printf %o \$((0666 & ~\$(umask))))\" \"\$1\"; fi && mv -f \"\$1\" \"\$2\"' sh $temp $target"
        val isBeside = place.temp.substringBeforeLast('/') == place.target.substringBeforeLast('/')
        val replace = if (isBeside) "{ sh -c $rename || sudo -n sh -c $rename; } 2>/dev/null" else "false"
        val copy = RemoteFiles.stagedCopyCommand(place.temp, place.target)
        return "n=\$({ wc -c < $temp || sudo -n sh -c 'wc -c < \"\$1\"' sh $temp; } 2>/dev/null); " +
            "if [ \"\${n:-0}\" -ne $sizeBytes ]; then echo '$INCOMPLETE' >&2; echo ${RemoteFiles.COPY_FAILED}; " +
            "elif $replace; then echo ${RemoteFiles.COPY_DONE}; else $copy; fi; ${remove(place.temp)}"
    }

    fun remove(temp: String): String = "rm -f ${quote(temp)} 2>/dev/null || sudo -n rm -f ${quote(temp)}"
}

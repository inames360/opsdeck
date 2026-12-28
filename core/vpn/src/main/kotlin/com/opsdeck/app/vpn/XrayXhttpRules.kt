package com.opsdeck.app.vpn

import com.google.gson.JsonElement
import com.google.gson.JsonObject

/** The checks Xray-core 26.12 makes on the `extra` settings of XHTTP. It reads names in any case, but types strictly. */
internal object XrayXhttpRules {
    private val TEXTS = setOf(
        "xpaddingkey", "xpaddingheader", "xpaddingplacement", "xpaddingmethod", "uplinkhttpmethod", "sessionidplacement", "sessionidkey",
        "sessionidtable", "seqplacement", "seqkey", "uplinkdataplacement", "uplinkdatakey", "host", "path", "mode"
    )
    private val SWITCHES = setOf("xpaddingobfsmode", "nogrpcheader", "nosseheader")
    private val NUMBERS = setOf("scmaxbufferedposts", "servermaxheaderbytes")
    private val RANGES = setOf(
        "xpaddingbytes", "sessionidlength", "uplinkchunksize", "scmaxeachpostbytes", "scminpostsintervalms", "scstreamupserversecs"
    )
    private val REUSE_RANGES = setOf("maxconcurrency", "maxconnections", "cmaxreusetimes", "hmaxrequesttimes", "hmaxreusablesecs")
    private val PLACES = setOf("", "path", "cookie", "header", "query")
    private val ONE_RANGE = Regex("^(-?\\d+)(?:-(-?\\d+))?$")

    /** [mode]: of the link itself, which wins over one in [extra]. */
    fun isAccepted(extra: JsonObject, mode: String): Boolean {
        val fields = fieldsOf(extra)
        fun text(name: String) = fields[name]?.asString.orEmpty()
        return fields.all { (name, value) -> hasRightType(name, value) } &&
            // Xray takes the host from its own field only
            fields["headers"]?.asJsonObject?.keySet().orEmpty().none { it.equals("host", ignoreCase = true) } &&
            isAcceptedPadding(fields["xpaddingbytes"]) &&
            text("xpaddingplacement") in setOf("", "cookie", "header", "query", "queryInHeader") &&
            text("xpaddingmethod") in setOf("", "repeat-x", "tokenish") &&
            text("sessionidplacement") in PLACES && text("seqplacement") in PLACES &&
            (text("uplinkdataplacement") in setOf("", "auto", "body") || (mode == "packet-up" && text("uplinkdataplacement") in setOf("cookie", "header"))) &&
            (mode == "packet-up" || !text("uplinkhttpmethod").equals("GET", ignoreCase = true)) &&
            (number(fields["servermaxheaderbytes"]) ?: 0L) >= 0L &&
            isAcceptedPostSize(fields["scmaxeachpostbytes"]) &&
            isAcceptedReuse(fields["xmux"]?.asJsonObject) &&
            isAcceptedDownload(fields["downloadsettings"]?.asJsonObject, mode)
    }

    private fun fieldsOf(json: JsonObject): Map<String, JsonElement> =
        json.entrySet().filterNot { it.value.isJsonNull }.associate { it.key.lowercase() to it.value }

    private fun hasRightType(name: String, value: JsonElement): Boolean = when (name) {
        in TEXTS -> isText(value)
        in SWITCHES -> value.isJsonPrimitive && value.asJsonPrimitive.isBoolean
        in NUMBERS -> number(value) != null
        in RANGES -> range(value) != null
        "headers" -> value.isJsonObject && value.asJsonObject.entrySet().all { it.value.isJsonNull || isText(it.value) }
        "xmux", "downloadsettings" -> value.isJsonObject
        else -> true
    }

    private fun isText(value: JsonElement) = value.isJsonPrimitive && value.asJsonPrimitive.isString

    private fun number(value: JsonElement?): Long? =
        value?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asString?.toLongOrNull()

    /** "8-16", "8" or 8; an empty text is 0. The smaller one comes first, as in Xray. */
    private fun range(value: JsonElement): LongRange? {
        number(value)?.let { return it..it }
        if (!isText(value)) return null
        if (value.asString.isEmpty()) return 0L..0L
        val (from, to) = ONE_RANGE.matchEntire(value.asString)?.destructured ?: return null
        val first = from.toLongOrNull() ?: return null
        val second = if (to.isEmpty()) first else to.toLongOrNull() ?: return null
        return minOf(first, second)..maxOf(first, second)
    }

    private fun isAcceptedPadding(value: JsonElement?): Boolean {
        val bytes = value?.let(::range) ?: return value == null
        return bytes.first > 0 || (bytes.first == 0L && bytes.last == 0L)
    }

    private fun isAcceptedPostSize(value: JsonElement?): Boolean {
        val bytes = value?.let(::range) ?: return value == null
        return bytes.first >= 0 && (bytes.last == 0L || bytes.first > 0)
    }

    /** Reuse is limited by the number of connections or by the requests on each, not by both. */
    private fun isAcceptedReuse(xmux: JsonObject?): Boolean {
        val fields = fieldsOf(xmux ?: return true)
        if (fields.any { (name, value) -> (name in REUSE_RANGES && range(value) == null) || (name == "hkeepaliveperiod" && number(value) == null) }) return false
        fun most(name: String) = fields[name]?.let(::range)?.last ?: 0L
        return most("maxconnections") <= 0L || most("maxconcurrency") <= 0L
    }

    private fun isAcceptedDownload(download: JsonObject?, mode: String): Boolean {
        if (download == null) return true
        if (mode == "stream-one") return false
        val fields = fieldsOf(download)
        if (listOf("tlssettings", "realitysettings").any { fields[it]?.isJsonObject == false }) return false
        fun section(name: String) = fields[name]?.let { fieldsOf(it.asJsonObject) }.orEmpty()
        val tls = section("tlssettings")
        if (tls["allowinsecure"]?.let { it.toString() != "false" } == true) return false
        if (fields["security"]?.takeIf(::isText)?.asString?.lowercase() != "reality") return true
        val reality = section("realitysettings")
        fun text(name: String) = reality[name]?.takeIf(::isText)?.asString.orEmpty()
        val key = text("password").ifEmpty { text("publickey") }
        val spider = text("spiderx")
        return XrayServerRules.urlBase64Size(key) == 32 &&
            text("shortid").let { it.length <= 16 && it.length % 2 == 0 && it.all(XrayServerRules::isHex) } &&
            (spider.isEmpty() || XrayServerRules.isSafeSpiderPath(spider))
    }
}

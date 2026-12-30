package com.opsdeck.app.vpn

/** What a share link says about a server. Every setting that is a parameter of the link has its entry in [LinkSettings]. */
data class ParsedVlessConfig(
    val uuid: String,
    val address: String,
    val port: Int,
    val network: String,
    val security: String,
    val sni: String,
    val fingerprint: String,
    val publicKey: String,
    val shortId: String,
    val flow: String,
    val path: String,
    val hostHeader: String,
    val serviceName: String,
    val remark: String,
    /** Normalized protocol: "vless", "vmess", "trojan", or "shadowsocks". */
    val protocol: String = "vless",
    /** Cipher/encryption method (used for Shadowsocks / VMess security). */
    val method: String = "",
    /** VLESS encryption parameter (default "none"). */
    val encryption: String = "none",
    /** TCP/RAW header type ("none" or "http"). */
    val headerType: String = "none",
    /** REALITY spiderX path. */
    val spiderX: String = "",
    /** REALITY post-quantum ML-DSA-65 verify key (`pqv`). */
    val mldsa65Verify: String = "",
    /** Optional Xray FinalMask JSON object (`fm`). */
    val finalMaskJson: String = "",
    /** Optional comma-separated ALPN list (e.g. "h2,http/1.1"). */
    val alpn: String = "",
    /** Optional XHTTP mode ("auto", "packet-up", "stream-up", "stream-one"). */
    val xhttpMode: String = "",
    /** Optional gRPC mode ("gun" or "multi"). */
    val grpcMode: String = "gun",
    /** Optional gRPC :authority header override. */
    val authority: String = "",
    /** `allowInsecure` from the share link. Kept for round trips only: Xray no longer supports skipping verification. */
    val allowInsecure: Boolean = false,
    /** Comma-separated SHA-256 pins of the server certificate (`pcs`); accepts a self-signed certificate. */
    val pinnedCertSha256: String = "",
    /** Comma-separated names to verify the certificate against instead of the SNI (`vcn`). */
    val verifyCertName: String = "",
    /** Shadowsocks SIP003 plugin (`plugin=`). Kept so the user is told: Xray has no plugin support. */
    val plugin: String = "",
    /** More XHTTP settings as a JSON object (`extra`), needed by servers with their own padding or download path. */
    val xhttpExtraJson: String = "",
    /** Encrypted Client Hello: the keys in Base64, or the DNS server to ask for them (`ech`). */
    val echConfigList: String = ""
)

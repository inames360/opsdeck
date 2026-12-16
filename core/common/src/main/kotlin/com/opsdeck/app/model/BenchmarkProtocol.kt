package com.opsdeck.app.model

data class NodeBenchmarkResult(
    val appToServerMbps: Double?, // Upload
    val serverToAppMbps: Double?, // Download
    val errors: List<String>
)

data class BenchmarkRecord(
    val timestamp: Long,
    val appToServerMbps: Double,
    val serverToAppMbps: Double,
    val pingMs: Int,
    val hopCount: Int,
    val city: String
)

object BenchmarkProtocol {
    const val WIFI_DEFAULT_BYTES = 100_000_000L
    const val CELLULAR_DEFAULT_BYTES = 20_000_000L
    const val MIN_CUSTOM_BYTES = 1_000_000L
    const val MAX_CUSTOM_BYTES = 500_000_000L

    fun bytesPerSecondToMbps(bytesPerSecond: Double): Double {
        if (!bytesPerSecond.isFinite() || bytesPerSecond <= 0.0 || bytesPerSecond > 1e12) {
            throw IllegalStateException("Non-finite or zero benchmark speed: $bytesPerSecond")
        }
        return (bytesPerSecond * 8.0) / 1_000_000.0
    }

    fun remoteCommand(targetBytes: Long): String {
        return "LC_ALL=C curl -L -sS --fail -o /dev/null -w 'SB_BENCH|%{http_code}|%{size_download}|%{speed_download}\\n' 'https://speed.cloudflare.com/__down?bytes=$targetBytes'"
    }

    fun parseRemoteResult(output: String, expectedBytes: Long): Double {
        if (output.startsWith("ERROR:")) {
            throw IllegalStateException(output)
        }
        val benchLine = output.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("SB_BENCH|") }
            ?: throw IllegalStateException("Missing SB_BENCH telemetry line in output: $output")

        val parts = benchLine.split("|")
        if (parts.size < 4) {
            throw IllegalStateException("Malformed SB_BENCH line: $benchLine")
        }

        val httpCode = parts[1].trim()
        if (httpCode != "200") {
            throw IllegalStateException("Benchmark HTTP request failed with status $httpCode")
        }

        val downloadedBytes = parts[2].trim().replace(',', '.').toDoubleOrNull()?.toLong()
            ?: throw IllegalStateException("Invalid downloaded size: ${parts[2]}")
        if (downloadedBytes < expectedBytes) {
            throw IllegalStateException("Incomplete benchmark payload: $downloadedBytes of $expectedBytes bytes")
        }

        val bytesPerSecond = parts[3].trim().replace(',', '.').toDoubleOrNull()
            ?: throw IllegalStateException("Invalid benchmark speed: ${parts[3]}")
        return bytesPerSecondToMbps(bytesPerSecond)
    }
}

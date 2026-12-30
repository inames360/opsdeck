package com.opsdeck.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.HealthStatus
import com.opsdeck.app.model.SslCertificateInfo
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Let's Encrypt certificates are issued for 90 days; used to scale the validity bar. */
private const val CERT_LIFETIME_DAYS = 90f

private fun SslCertificateInfo.level(): StatusLevel = when (status) {
    HealthStatus.HEALTHY -> StatusLevel.OK
    HealthStatus.DEGRADED -> StatusLevel.WARNING
    HealthStatus.UNAVAILABLE -> StatusLevel.CRITICAL
}

@Composable
fun SslCertificateSheet(
    sslCerts: List<SslCertificateInfo>,
    isRefreshing: Boolean = false,
    onRefresh: () -> Unit = {},
    onDismiss: () -> Unit,
    /** False when no node has a DNS name, so there is nothing to check. */
    hasDomains: Boolean = true,
    isCheckedInBackground: Boolean = false
) {
    // Most urgent first: unreachable, then untrusted, then soonest expiry
    val sorted = remember(sslCerts) { sslCerts.sortedWith(compareBy({ it.isReachable }, { it.isTrustedChain }, { it.remainingDays })) }
    val expiring = remember(sslCerts) { sslCerts.count { it.isReachable && it.remainingDays < 14 } }
    val soon = remember(sslCerts) { sslCerts.count { it.isReachable && it.remainingDays in 14..30 } }
    val untrusted = remember(sslCerts) { sslCerts.count { it.isReachable && !it.isTrustedChain } }
    val unreachable = remember(sslCerts) { sslCerts.count { !it.isReachable } }
    val dateFormat = remember { SimpleDateFormat("MMM d, yyyy", Locale.US) }

    AppBottomSheet(onDismiss = onDismiss) {
        SheetHeader(
            title = "Certificates",
            // The worker runs every 6 hours. While the VPN saves battery and the screen is off it waits up to a day
            subtitle = "${sslCerts.size} domains · " +
                if (isCheckedInBackground) "background check every 6 to 24 hours" else "checked only when you refresh",
            icon = Icons.Default.Lock,
            iconTint = StatusLevel.worstOf(sslCerts.map { it.level() }).color(),
            onClose = onDismiss,
            actions = {
                IconButton(onClick = onRefresh, enabled = !isRefreshing && (hasDomains || sslCerts.isNotEmpty())) {
                    if (isRefreshing) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(imageVector = Icons.Default.Refresh, contentDescription = "Re-check certificates")
                    }
                }
            }
        )

        if (sslCerts.isEmpty() && !hasDomains) {
            EmptyState(
                icon = Icons.Default.Lock,
                title = "No domain to check",
                message = "Add a DNS name to a node to check its certificate."
            )
        } else if (sslCerts.isEmpty()) {
            EmptyState(
                icon = Icons.Default.Lock,
                title = if (isRefreshing) "Checking certificates…" else "No certificates checked yet",
                message = "Shows who issued the certificate of each domain and when it expires.",
                actionLabel = if (isRefreshing) null else "Check now",
                onAction = if (isRefreshing) null else onRefresh
            )
        } else {
            Row(
                modifier = Modifier.padding(horizontal = Spacing.lg),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                if (expiring > 0) StatusChip(text = "$expiring expire within 14 days", level = StatusLevel.CRITICAL)
                if (soon > 0) StatusChip(text = "$soon within 30 days", level = StatusLevel.WARNING)
                if (untrusted > 0) StatusChip(text = "$untrusted untrusted", level = StatusLevel.CRITICAL)
                if (unreachable > 0) StatusChip(text = "$unreachable unreachable", level = StatusLevel.CRITICAL)
                if (expiring + soon + untrusted + unreachable == 0) StatusChip(text = "All valid for 30 days or more", level = StatusLevel.OK)
            }
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
                contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.lg, top = Spacing.md, bottom = Spacing.xl),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                items(sorted, key = { it.domain }) { cert -> CertificateRow(cert, dateFormat) }
            }
        }
        Spacer(Modifier.height(Spacing.md))
    }
}

@Composable
private fun CertificateRow(cert: SslCertificateInfo, dateFormat: SimpleDateFormat) {
    val level = cert.level()
    val expiry = remember(cert.expiryTimestamp) {
        if (cert.expiryTimestamp > 0) dateFormat.format(Date(cert.expiryTimestamp)) else null
    }
    AppCard(contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.md)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = cert.domain, style = MaterialTheme.typography.titleSmall.merge(AppTextStyles.mono), color = AppColors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    text = when {
                        !cert.isReachable -> cert.errorMessage ?: "Unreachable"
                        !cert.isTrustedChain -> cert.trustWarning ?: "Untrusted TLS certificate chain"
                        else -> "${cert.issuer} · expires ${expiry ?: "--"}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (cert.isReachable && cert.isTrustedChain) AppColors.textSecondary else AppColors.danger,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            StatusChip(
                text = when {
                    !cert.isReachable -> "Failed"
                    !cert.isTrustedChain -> "Untrusted"
                    else -> "${cert.remainingDays} days"
                },
                level = level
            )
        }
        if (cert.isReachable) {
            Column(modifier = Modifier.padding(top = Spacing.sm)) {
                UsageBar(fraction = cert.remainingDays / CERT_LIFETIME_DAYS, level = level, height = 4.dp)
            }
        }
    }
}

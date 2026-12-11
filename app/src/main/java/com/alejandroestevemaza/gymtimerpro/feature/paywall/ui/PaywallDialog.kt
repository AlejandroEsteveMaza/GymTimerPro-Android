package com.alejandroestevemaza.gymtimerpro.feature.paywall.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.alejandroestevemaza.gymtimerpro.R
import com.alejandroestevemaza.gymtimerpro.core.designsystem.component.GymComponentState
import com.alejandroestevemaza.gymtimerpro.core.designsystem.component.PaywallPlanCard
import com.alejandroestevemaza.gymtimerpro.core.designsystem.component.PrimaryCtaButton
import com.alejandroestevemaza.gymtimerpro.core.designsystem.theme.GymTheme
import com.alejandroestevemaza.gymtimerpro.core.model.BillingPeriod
import com.alejandroestevemaza.gymtimerpro.core.model.BillingPeriodUnit
import com.alejandroestevemaza.gymtimerpro.core.model.PremiumCatalogStatus
import com.alejandroestevemaza.gymtimerpro.core.model.PremiumPlanKind
import com.alejandroestevemaza.gymtimerpro.core.model.PremiumProduct
import com.alejandroestevemaza.gymtimerpro.core.model.PremiumPurchaseError
import com.alejandroestevemaza.gymtimerpro.core.model.annualSavingsPercent
import com.alejandroestevemaza.gymtimerpro.data.preferences.AppContainer
import com.alejandroestevemaza.gymtimerpro.feature.paywall.model.PaywallConfig
import com.alejandroestevemaza.gymtimerpro.feature.paywall.model.PaywallCopySpec
import com.alejandroestevemaza.gymtimerpro.feature.paywall.model.PaywallPresentationRequest
import com.alejandroestevemaza.gymtimerpro.feature.paywall.model.PaywallSecondaryAction
import com.alejandroestevemaza.gymtimerpro.feature.paywall.model.copySpec
import com.alejandroestevemaza.gymtimerpro.feature.paywall.model.loadPaywallConfig
import java.text.NumberFormat
import java.util.Locale

@Composable
fun PaywallDialog(
    appContainer: AppContainer,
    request: PaywallPresentationRequest,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val config = remember(context) { loadPaywallConfig(context) }
    val paywallViewModel: PaywallViewModel = viewModel(
        key = request.toString(),
        factory = PaywallViewModel.factory(
            premiumStateRepository = appContainer.premiumStateRepository,
            request = request,
        )
    )
    val uiState by paywallViewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        paywallViewModel.refresh()
    }
    LaunchedEffect(uiState.isPro) {
        if (uiState.isPro) {
            onDismiss()
        }
    }

    PaywallDialogContent(
        uiState = uiState,
        config = config,
        onDismiss = onDismiss,
        onSelectProduct = paywallViewModel::onSelectProduct,
        onDismissError = paywallViewModel::onDismissError,
        onDismissInfo = paywallViewModel::onDismissInfo,
        onPurchase = { activity ->
            paywallViewModel.onPurchase(activity, uiState.products.firstOrNull { it.id == uiState.selectedProductId })
        },
        onRestore = paywallViewModel::onRestore,
        onRetry = paywallViewModel::refresh,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PaywallDialogContent(
    uiState: PaywallUiState,
    config: PaywallConfig,
    onDismiss: () -> Unit,
    onSelectProduct: (String) -> Unit,
    onDismissError: () -> Unit,
    onDismissInfo: () -> Unit,
    onPurchase: (Activity) -> Unit,
    onRestore: () -> Unit,
    onRetry: () -> Unit,
) {
    val copySpec = uiState.request.infoLevel.copySpec()

    uiState.modalPurchaseError?.let { error ->
        AlertDialog(
            onDismissRequest = onDismissError,
            title = {
                val info = error in setOf(
                    PremiumPurchaseError.Reconciling, PremiumPurchaseError.Pending,
                )
                Text(stringResource(if (info) R.string.paywall_info_title else R.string.paywall_error_title))
            },
            text = { Text(text = stringResource(error.messageRes())) },
            confirmButton = {
                TextButton(onClick = onDismissError) {
                    Text(text = stringResource(R.string.common_ok))
                }
            },
        )
    }

    if (uiState.showRestoreInfo) {
        AlertDialog(
            onDismissRequest = onDismissInfo,
            title = { Text(text = stringResource(R.string.paywall_info_title)) },
            text = { Text(text = stringResource(R.string.paywall_restore_no_purchases)) },
            confirmButton = {
                TextButton(onClick = onDismissInfo) {
                    Text(text = stringResource(R.string.common_ok))
                }
            },
        )
    }

    Dialog(
        onDismissRequest = {
            if (!uiState.isProcessing) {
                onDismiss()
            }
        },
        properties = DialogProperties(
            dismissOnBackPress = !uiState.isProcessing,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
        ),
    ) {
        PaywallScreenContent(
            uiState = uiState,
            config = config,
            copySpec = copySpec,
            onDismiss = onDismiss,
            onSelectProduct = onSelectProduct,
            onPurchase = onPurchase,
            onRestore = onRestore,
            onRetry = onRetry,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PaywallScreenContent(
    uiState: PaywallUiState,
    config: PaywallConfig,
    copySpec: PaywallCopySpec,
    onDismiss: () -> Unit,
    onSelectProduct: (String) -> Unit,
    onPurchase: (Activity) -> Unit,
    onRestore: () -> Unit,
    onRetry: () -> Unit = {},
) {
    val locale = remember { Locale.getDefault() }
    val uriHandler = LocalUriHandler.current
    val activity = LocalContext.current.findActivity()

    Surface(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = GymTheme.layout.contentMaxWidthExpanded)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = GymTheme.spacing.s20)
                    .padding(top = GymTheme.spacing.s12, bottom = GymTheme.spacing.s24),
                verticalArrangement = Arrangement.spacedBy(GymTheme.spacing.s20),
            ) {
                // Close button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Box(
                        modifier = Modifier
                            .size(GymTheme.layout.minTapHeight)
                            .background(
                                color = GymTheme.colors.secondaryButtonFill,
                                shape = CircleShape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        IconButton(
                            onClick = onDismiss,
                            enabled = !uiState.isProcessing,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.common_cancel),
                                tint = GymTheme.colors.textPrimary,
                            )
                        }
                    }
                }

                // Hero: icon + badge + title + benefits merged into one card
                PaywallHero(
                    copySpec = copySpec,
                    uiState = uiState,
                )

                // Plans section
                PaywallPlansSection(
                    uiState = uiState,
                    copySpec = copySpec,
                    locale = locale,
                    onSelectProduct = onSelectProduct,
                    onRetry = onRetry,
                )

                // CTA + secondary + trust
                PaywallActions(
                    uiState = uiState,
                    copySpec = copySpec,
                    locale = locale,
                    onPurchase = {
                        if (activity != null) {
                            onPurchase(activity)
                        }
                    },
                    onDismiss = onDismiss,
                )

                // Restore + legal + links — single consolidated section
                PaywallFooter(
                    config = config,
                    isProcessing = uiState.isProcessing,
                    onRestore = onRestore,
                    onOpenUrl = uriHandler::openUri,
                )
            }
        }
    }
}

// ── Hero ─────────────────────────────────────────────────────────────────────
// Merges the old header card and benefits card into a single tinted section.

@Composable
private fun PaywallHero(
    copySpec: PaywallCopySpec,
    uiState: PaywallUiState,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(GymTheme.radii.r20),
        colors = CardDefaults.cardColors(
            containerColor = GymTheme.colors.iconTint.copy(alpha = 0.06f),
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(GymTheme.spacing.s20),
            verticalArrangement = Arrangement.spacedBy(GymTheme.spacing.s16),
        ) {
            // Icon + PRO badge
            Row(
                horizontalArrangement = Arrangement.spacedBy(GymTheme.spacing.s8),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = GymTheme.colors.iconTint,
                    modifier = Modifier.size(GymTheme.spacing.s20),
                )
                Text(
                    text = stringResource(R.string.paywall_badge_pro),
                    style = GymTheme.type.captionSemibold,
                    color = GymTheme.colors.iconTint,
                    modifier = Modifier
                        .background(
                            color = GymTheme.colors.iconTint.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(GymTheme.radii.capsule),
                        )
                        .padding(
                            horizontal = GymTheme.spacing.s10,
                            vertical = GymTheme.spacing.s4,
                        ),
                )
            }

            // Title + subtitle + optional limit counter
            Column(
                verticalArrangement = Arrangement.spacedBy(GymTheme.spacing.s6),
            ) {
                Text(
                    text = stringResource(R.string.pro_verified_title),
                    style = GymTheme.type.title2Bold,
                    color = GymTheme.colors.textPrimary,
                )
                Text(
                    text = stringResource(R.string.pro_verified_description, uiState.request.dailyLimit),
                    style = GymTheme.type.subheadlineRegular,
                    color = GymTheme.colors.textSecondary,
                )
                if (uiState.request.consumedToday >= uiState.request.dailyLimit) {
                    Text(
                        text = stringResource(
                            R.string.paywall_subtitle_limit_format,
                            uiState.request.consumedToday,
                            uiState.request.dailyLimit,
                        ),
                        style = GymTheme.type.footnoteSemibold,
                        color = GymTheme.colors.error,
                    )
                }
            }

            // Tinted divider — visually separates pitch from benefits
            HorizontalDivider(
                color = GymTheme.colors.iconTint.copy(alpha = 0.15f),
                thickness = GymTheme.borders.card,
            )

            // Benefits
            Column(
                verticalArrangement = Arrangement.spacedBy(GymTheme.spacing.s10),
            ) {
                Text(
                    text = stringResource(copySpec.benefitsTitleRes),
                    style = GymTheme.type.footnoteSemibold,
                    color = GymTheme.colors.textSecondary,
                )
                listOf(R.string.pro_verified_benefit).forEach { bulletRes ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(GymTheme.spacing.s10),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = GymTheme.colors.iconTint,
                            modifier = Modifier.size(GymTheme.spacing.s20),
                        )
                        Text(
                            text = stringResource(bulletRes),
                            style = GymTheme.type.subheadlineRegular,
                            color = GymTheme.colors.textPrimary,
                        )
                    }
                }
            }
        }
    }
}

// ── Include section ───────────────────────────────────────────────────────────
// Uses CheckCircle icons (consistent with benefits) instead of small dots.

@Composable
private fun PaywallIncludeSection(
    copySpec: PaywallCopySpec,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(GymTheme.radii.r20),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(GymTheme.spacing.s16),
            verticalArrangement = Arrangement.spacedBy(GymTheme.spacing.s10),
        ) {
            SectionTitle(title = stringResource(copySpec.includeSectionTitleRes!!))
            copySpec.includeItemRes.forEach { includeRes ->
                Row(
                    horizontalArrangement = Arrangement.spacedBy(GymTheme.spacing.s8),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = GymTheme.colors.iconTint,
                        modifier = Modifier.size(GymTheme.layout.icon18),
                    )
                    Text(
                        text = stringResource(includeRes),
                        style = GymTheme.type.footnoteRegular,
                        color = GymTheme.colors.textPrimary,
                    )
                }
            }
        }
    }
}

// ── Plans section ─────────────────────────────────────────────────────────────
// Wrapped in a Card for visual consistency with Include section.

@Composable
private fun PaywallPlansSection(
    uiState: PaywallUiState,
    copySpec: PaywallCopySpec,
    locale: Locale,
    onSelectProduct: (String) -> Unit,
    onRetry: () -> Unit,
) {
    val genericPeriodText = stringResource(R.string.paywall_period_generic)
    val selectedOffer = uiState.products.firstOrNull { it.id == uiState.selectedProductId }?.offer
    val trialText = selectedOffer?.freeTrialPeriod?.let { period ->
        stringResource(R.string.paywall_trial_incentive_format, formatFullPeriod(locale, period).orEmpty())
    }?.takeUnless { uiState.isLoadingProducts }
    val offers = uiState.products.mapNotNull(PremiumProduct::offer)
    val savings = if (offers.size == 2) annualSavingsPercent(offers[1], offers[0]) else null

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(GymTheme.radii.r20),
    ) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(GymTheme.spacing.s16),
        verticalArrangement = Arrangement.spacedBy(GymTheme.spacing.s10),
    ) {
        SectionTitle(title = stringResource(copySpec.plansTitleRes))

        if (trialText != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        color = GymTheme.colors.iconTint.copy(alpha = 0.10f),
                        shape = RoundedCornerShape(GymTheme.radii.r12),
                    )
                    .padding(
                        horizontal = GymTheme.spacing.s12,
                        vertical = GymTheme.spacing.s10,
                    ),
                horizontalArrangement = Arrangement.spacedBy(GymTheme.spacing.s8),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = GymTheme.colors.iconTint,
                    modifier = Modifier.size(GymTheme.layout.icon18),
                )
                Text(
                    text = trialText,
                    style = GymTheme.type.subheadlineSemibold,
                    color = GymTheme.colors.textPrimary,
                )
            }
        }

        val catalogMessage = when {
            uiState.isLoadingProducts || (uiState.catalogStatus == PremiumCatalogStatus.Loading && uiState.products.isEmpty()) ->
                R.string.paywall_price_loading
            uiState.catalogStatus == PremiumCatalogStatus.ConnectionError -> R.string.pro_connection_error
            uiState.catalogStatus == PremiumCatalogStatus.Unavailable -> R.string.paywall_error_product_unavailable
            uiState.catalogStatus == PremiumCatalogStatus.Partial -> R.string.pro_catalog_partial
            else -> null
        }
        if (catalogMessage != null) {
            Text(
                text = stringResource(catalogMessage),
                style = GymTheme.type.subheadlineRegular,
                color = GymTheme.colors.textSecondary,
            )
            if (!uiState.isLoadingProducts && uiState.catalogStatus != PremiumCatalogStatus.Loading) {
                TextButton(onClick = onRetry, enabled = !uiState.isProcessing) {
                    Text(stringResource(R.string.pro_retry))
                }
            }
        }
        if (uiState.products.isNotEmpty()) {
            uiState.products.forEach { product ->
                val label = when (product.planKind) {
                    PremiumPlanKind.Yearly -> stringResource(copySpec.annualLabelRes)
                    PremiumPlanKind.Monthly -> stringResource(copySpec.monthlyLabelRes)
                    PremiumPlanKind.Other -> product.title
                }
                val badge = when (product.planKind) {
                    PremiumPlanKind.Yearly -> savings?.let {
                        stringResource(R.string.pro_annual_savings, NumberFormat.getPercentInstance(locale).format(it / 100.0))
                    }
                    PremiumPlanKind.Monthly -> copySpec.monthlyBadgeRes?.let { stringResource(it) }
                    PremiumPlanKind.Other -> null
                }
                val priceLine = remember(product, locale, genericPeriodText) {
                    priceLine(
                        product = product,
                        locale = locale,
                        genericPeriodText = genericPeriodText,
                    )
                }
                PaywallPlanCard(
                    title = label,
                    price = priceLine,
                    badge = badge,
                    selected = uiState.selectedProductId == product.id,
                    onClick = { onSelectProduct(product.id) },
                    state = if (uiState.isProcessing) GymComponentState.Disabled else GymComponentState.Normal,
                )
            }
        }
    }
    }
}

// ── Actions ───────────────────────────────────────────────────────────────────

@Composable
private fun PaywallActions(
    uiState: PaywallUiState,
    copySpec: PaywallCopySpec,
    locale: Locale,
    onPurchase: () -> Unit,
    onDismiss: () -> Unit,
) {
    val selected = uiState.products.firstOrNull { it.id == uiState.selectedProductId }
    val offer = selected?.offer
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(GymTheme.spacing.s10),
    ) {
        PrimaryCtaButton(
            text = stringResource(
                if (offer?.freeTrialPeriod != null && !uiState.isLoadingProducts)
                    R.string.pro_start_trial else R.string.pro_subscribe,
            ),
            onClick = onPurchase,
            state = when {
                uiState.isProcessing -> GymComponentState.Loading
                uiState.isLoadingProducts || selected == null || uiState.checkoutBlocked -> GymComponentState.Disabled
                else -> GymComponentState.Normal
            },
        )

        if (offer != null && !uiState.isLoadingProducts) {
            offer.phases.dropLast(1).forEach { phase ->
                val duration = formatFullPeriod(locale, phase.period).orEmpty()
                val text = if (phase.amountMicros == 0L) {
                    stringResource(R.string.paywall_trial_incentive_format, duration)
                } else {
                    stringResource(R.string.pro_intro_price, phase.formattedPrice, duration, phase.cycles)
                }
                PaywallTermsLine(text)
            }
            val period = formatFullPeriod(locale, offer.recurringPhase.period).orEmpty()
            PaywallTermsLine(stringResource(R.string.pro_renewal, offer.recurringPhase.formattedPrice, period))
        }
        if (uiState.checkoutBlocked && !uiState.isProcessing) {
            PaywallTermsLine(stringResource(R.string.pro_purchase_reconciling))
        }
        if (uiState.purchaseError == PremiumPurchaseError.UserCancelled) {
            PaywallTermsLine(stringResource(R.string.paywall_error_user_cancelled))
        }

        if (copySpec.ctaSecondaryRes != null) {
            TextButton(
                onClick = {
                    if (copySpec.ctaSecondaryAction == PaywallSecondaryAction.Dismiss && !uiState.isProcessing) {
                        onDismiss()
                    }
                },
                enabled = !uiState.isProcessing,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            ) {
                Text(text = stringResource(copySpec.ctaSecondaryRes))
            }
        }

    }
}

@Composable
private fun PaywallTermsLine(text: String) {
    Text(text, Modifier.fillMaxWidth(), style = GymTheme.type.footnoteRegular,
        color = GymTheme.colors.textSecondary, textAlign = TextAlign.Center)
}

// ── Footer ────────────────────────────────────────────────────────────────────
// Merges the old PaywallLegal + PaywallLinks into a single consolidated section.
// Restore button is the primary secondary action; legal lines and utility links
// (Terms, Privacy, Manage) follow in compact caption style.

@Composable
private fun PaywallFooter(
    config: PaywallConfig,
    isProcessing: Boolean,
    onRestore: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(GymTheme.spacing.s4),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        TextButton(
            onClick = onRestore,
            enabled = !isProcessing,
        ) {
            Text(text = stringResource(R.string.paywall_button_restore))
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(GymTheme.spacing.s8),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (config.manageSubscriptionUri != null) {
                TextButton(
                    onClick = { onOpenUrl(config.manageSubscriptionUri.toString()) },
                    enabled = !isProcessing,
                ) {
                    Text(
                        text = stringResource(R.string.paywall_button_manage),
                        style = GymTheme.type.captionRegular,
                    )
                }
            }
            if (config.termsUri != null) {
                TextButton(
                    onClick = { onOpenUrl(config.termsUri.toString()) },
                    enabled = !isProcessing,
                ) {
                    Text(
                        text = stringResource(R.string.paywall_button_terms),
                        style = GymTheme.type.captionRegular,
                    )
                }
            }
            if (config.privacyUri != null) {
                TextButton(
                    onClick = { onOpenUrl(config.privacyUri.toString()) },
                    enabled = !isProcessing,
                ) {
                    Text(
                        text = stringResource(R.string.paywall_button_privacy),
                        style = GymTheme.type.captionRegular,
                    )
                }
            }
        }
    }
}

// ── Shared ────────────────────────────────────────────────────────────────────

@Composable
private fun SectionTitle(title: String) {
    Text(
        text = title,
        style = GymTheme.type.subheadlineSemibold,
        color = GymTheme.colors.textSecondary,
    )
}

// ── Error mapping ─────────────────────────────────────────────────────────────

private fun PremiumPurchaseError.messageRes(): Int = when (this) {
    PremiumPurchaseError.ProductUnavailable -> R.string.paywall_error_product_unavailable
    PremiumPurchaseError.FailedVerification -> R.string.paywall_error_failed_verification
    PremiumPurchaseError.UserCancelled -> R.string.paywall_error_user_cancelled
    PremiumPurchaseError.Pending -> R.string.paywall_error_pending
    PremiumPurchaseError.Reconciling -> R.string.pro_purchase_reconciling
    PremiumPurchaseError.ConnectionUnavailable -> R.string.pro_connection_error
    PremiumPurchaseError.Unknown -> R.string.paywall_error_unknown
}

// ── Price / trial formatting ──────────────────────────────────────────────────

private fun priceLine(
    product: PremiumProduct,
    locale: Locale,
    genericPeriodText: String,
): String {
    val periodText = product.recurringPeriod?.let { recurringPeriod ->
        formatPeriodUnit(locale = locale, period = recurringPeriod)
    } ?: genericPeriodText
    return "${product.formattedPrice}/$periodText"
}

private fun formatPeriodUnit(
    locale: Locale,
    period: BillingPeriod,
): String {
    val fullPeriod = formatFullPeriod(locale = locale, period = period) ?: return ""
    if (period.value != 1) {
        return fullPeriod
    }

    val one = NumberFormat.getIntegerInstance(locale).format(1)
    val trimmed = fullPeriod.trim()
    return trimmed.removePrefix(one).trim().ifEmpty { fullPeriod }
}

private fun formatFullPeriod(
    locale: Locale,
    period: BillingPeriod,
): String? {
    val measureUnit = when (period.unit) {
        BillingPeriodUnit.Day -> MeasureUnit.DAY
        BillingPeriodUnit.Week -> MeasureUnit.WEEK
        BillingPeriodUnit.Month -> MeasureUnit.MONTH
        BillingPeriodUnit.Year -> MeasureUnit.YEAR
    }
    return MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.WIDE)
        .format(Measure(period.value, measureUnit))
}

private fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

package com.uniroot.app.ui

import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.uniroot.app.BuildConfig
import com.uniroot.app.R
import com.uniroot.app.engine.AppUpdateUiState
import com.uniroot.app.engine.CompatibilityLevel
import com.uniroot.app.engine.DeviceInfoPanel
import com.uniroot.app.engine.ExploitMethod
import com.uniroot.app.engine.SuManager
import com.uniroot.app.engine.TimerProfile
import com.uniroot.app.newmethod.KsudUpdateCheckState
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Close
import top.yukonga.miuix.kmp.icon.extended.Copy
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlaySpinnerPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical

@Composable
internal fun UniHomeTab(
    state: UniUiState,
    actions: UniActions,
    scrollBehavior: ScrollBehavior,
    onOpenProfileSheet: () -> Unit,
    onAddProfile: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        val wide = maxWidth >= 600.dp
        val horizPad = if (maxWidth < 360.dp) 12.dp else 16.dp
        if (wide) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 1080.dp)
                    .padding(horizontal = horizPad),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                LazyColumn(
                    modifier = Modifier
                        .weight(0.47f)
                        .fillMaxSize()
                        .overScrollVertical()
                        .nestedScroll(scrollBehavior.nestedScrollConnection),
                    contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item(key = "app_update") {
                        AppUpdateHomeBanner(state = state, actions = actions)
                    }
                    item(key = "hero") {
                        HeroStatusCard(state = state, actions = actions)
                    }
                    item(key = "device") {
                        DeviceTelemetryCard(
                            state = state,
                            actions = actions,
                            defaultExpanded = true,
                        )
                    }
                }
                LazyColumn(
                    modifier = Modifier
                        .weight(0.53f)
                        .fillMaxSize()
                        .overScrollVertical()
                        .nestedScroll(scrollBehavior.nestedScrollConnection),
                    contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item(key = "deck") {
                        ControlDeckCard(state = state, actions = actions)
                    }
                    item(key = "cta") {
                        PrimaryActionBlock(state = state, actions = actions)
                    }
                    item(key = "method_cfg") {
                        ActiveMethodConfigSection(
                            state = state,
                            actions = actions,
                            onOpenProfileSheet = onOpenProfileSheet,
                            onAddProfile = onAddProfile,
                        )
                    }
                    item(key = "footer") { HomeFooter() }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 600.dp)
                    .overScrollVertical()
                    .nestedScroll(scrollBehavior.nestedScrollConnection),
                contentPadding = PaddingValues(start = horizPad, end = horizPad, top = 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "app_update") {
                    AppUpdateHomeBanner(state = state, actions = actions)
                }
                item(key = "hero") {
                    HeroStatusCard(state = state, actions = actions)
                }
                item(key = "device") {
                    DeviceTelemetryCard(
                        state = state,
                        actions = actions,
                        defaultExpanded = false,
                    )
                }
                item(key = "deck") {
                    ControlDeckCard(state = state, actions = actions)
                }
                item(key = "cta") {
                    PrimaryActionBlock(state = state, actions = actions)
                }
                item(key = "method_cfg") {
                    ActiveMethodConfigSection(
                        state = state,
                        actions = actions,
                        onOpenProfileSheet = onOpenProfileSheet,
                        onAddProfile = onAddProfile,
                    )
                }
                item(key = "footer") { HomeFooter() }
            }
        }
    }
}

@Composable
private fun AppUpdateHomeBanner(
    state: UniUiState,
    actions: UniActions,
) {
    val u = LocalUniColors.current
    val avail = state.appUpdateState as? AppUpdateUiState.Available
    val visible = avail != null && state.appUpdateBannerDismissedTag != avail.release.tag

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(220)) + expandVertically(tween(240)),
        exit = fadeOut(tween(160)) + shrinkVertically(tween(200)),
    ) {
        val release = avail?.release ?: return@AnimatedVisibility
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(u.indigoContainer)
                .border(1.dp, u.indigoBorder, RoundedCornerShape(16.dp))
                .clickable { actions.onOpenAppUpdateSheet() }
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(u.indigo.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SystemUpdateAlt,
                        contentDescription = null,
                        tint = u.indigo,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Update available · ${release.tag}",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = u.onIndigoContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "Tap to inspect release notes & install",
                        fontSize = 12.sp,
                        color = u.onIndigoContainer.copy(alpha = 0.78f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(MiuixTheme.colorScheme.primary)
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.app_update_inspect),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                }
                Box(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(CircleShape)
                        .clickable { actions.onDismissAppUpdateBanner(release.tag) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = MiuixIcons.Close,
                        contentDescription = "Dismiss",
                        tint = u.onIndigoContainer.copy(alpha = 0.72f),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeroStatusCard(
    state: UniUiState,
    actions: UniActions,
) {
    val u = LocalUniColors.current
    val verdict = state.compatibility
    val isRooted = state.rooted || state.telemetry.rootedLive
    val isRunning = state.running

    val (targetWashStart, targetWashEnd, targetBorder, targetAccent, targetChipBg, targetChipFg) = when {
        isRunning -> HeroPalette(u.skyContainer, MiuixTheme.colorScheme.surface, u.skyBorder, u.sky, u.sky.copy(alpha = 0.16f), u.onSkyContainer)
        isRooted -> HeroPalette(u.emeraldContainer, u.emeraldWashEnd, u.emeraldBorder, u.emerald, u.emerald.copy(alpha = 0.16f), u.onEmeraldContainer)
        verdict.level == CompatibilityLevel.COMPATIBLE -> HeroPalette(u.indigoContainer, u.indigoWashEnd, u.indigoBorder, u.indigo, u.indigo.copy(alpha = 0.14f), u.onIndigoContainer)
        verdict.level == CompatibilityLevel.CAUTION -> HeroPalette(u.amberContainer, u.amberWashEnd, u.amberBorder, u.amber, u.amber.copy(alpha = 0.16f), u.onAmberContainer)
        else -> HeroPalette(u.roseContainer, u.roseWashEnd, u.roseBorder, u.rose, u.rose.copy(alpha = 0.16f), u.onRoseContainer)
    }

    val washStart by animateColorAsState(targetWashStart, tween(320), label = "hero_ws")
    val washEnd by animateColorAsState(targetWashEnd, tween(320), label = "hero_we")
    val border by animateColorAsState(targetBorder, tween(320), label = "hero_bd")
    val accent by animateColorAsState(targetAccent, tween(320), label = "hero_ac")

    val statusPill = when {
        isRunning -> "ROOTING"
        isRooted -> "ROOTED"
        verdict.level == CompatibilityLevel.COMPATIBLE -> "READY"
        verdict.level == CompatibilityLevel.CAUTION -> if (state.method == ExploitMethod.Legacy) "ACTION NEEDED" else "CAUTION"
        else -> "UNSUPPORTED"
    }
    val pulseMode = when {
        isRunning || isRooted -> PulseMode.RADAR
        verdict.level == CompatibilityLevel.COMPATIBLE -> PulseMode.BREATHE
        else -> PulseMode.STATIC
    }
    val usesStepper = state.method != ExploitMethod.Legacy
    val headline = when {
        isRunning -> if (usesStepper) (state.newMethodStage.ifBlank { "Running exploit…" }) else "Running Exploit…"
        isRooted -> stringResource(R.string.status_rooted)
        else -> verdict.headline
    }
    val subtitle = when {
        isRunning -> if (usesStepper) "Progress ${state.newMethodProgress}% · Tap progress bar to view console" else "Executing legacy pipeline…"
        isRooted -> buildString {
            append(state.telemetry.rootDetail.ifBlank { "su uid=0 active" })
            val mgrLabel = when (state.method) {
                ExploitMethod.Wacom, ExploitMethod.Timer -> state.selectedManager()?.let { "${it.label} ${it.versionName}" }
                else -> null
            }
            if (mgrLabel != null) {
                append(" · $mgrLabel")
            } else {
                val mgr = state.telemetry.managerForFlavor(state.ksuNextMode) ?: state.telemetry.installedManagers.firstOrNull()
                if (mgr != null) append(" · ${mgr.label} ${mgr.versionName}")
            }
            if (state.telemetry.selinuxState.isNotBlank() && state.telemetry.selinuxState != "Checking…") {
                append(" · SELinux ${state.telemetry.selinuxState}")
            }
        }
        else -> verdict.reason
    }
    val methodTag = when (state.method) {
        ExploitMethod.DirtyFrag -> "DirtyFrag · ${state.telemetry.kmi ?: "Non-GKI"}"
        ExploitMethod.Legacy -> state.selectedProfileName ?: "Old Exploit"
        ExploitMethod.Wacom -> "Wacom HID · Beta"
        ExploitMethod.Timer -> "Timer · Beta"
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(Brush.linearGradient(listOf(washStart, washEnd)))
            .border(1.dp, border, RoundedCornerShape(20.dp)),
    ) {
        // Subtle ambient watermark anchored bottom-end
        Icon(
            imageVector = if (isRooted) Icons.Rounded.VerifiedUser else Icons.Rounded.Shield,
            contentDescription = null,
            tint = accent.copy(alpha = 0.08f),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 10.dp, bottom = 6.dp)
                .size(86.dp),
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    UniPulseBeacon(color = accent, mode = pulseMode, size = 16.dp)
                    Text(
                        text = statusPill,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.9.sp,
                        color = accent,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.weight(1f))
                UniStatusBadge(
                    text = methodTag,
                    containerColor = targetChipBg,
                    contentColor = targetChipFg,
                    monospace = usesStepper,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = headline,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.3).sp,
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = MiuixTheme.colorScheme.onSurfaceSecondary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Quick rooted actions (wraps gracefully on narrow screens / large font scales)
            if (isRooted && !isRunning) {
                val bootActive = !state.method.needsShizuku &&
                    (state.newMethodBootEnabled || state.instantRootEnabled || state.autoRootOnBoot)
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val mgrLabel = when (state.method) {
                        ExploitMethod.Wacom, ExploitMethod.Timer ->
                            state.selectedManager()?.let { "Open ${it.label}" } ?: "Open KernelSU"
                        else -> if (state.ksuNextMode) "Open KSU Next" else "Open KernelSU"
                    }
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(u.emerald.copy(alpha = 0.16f))
                            .border(0.75.dp, u.emeraldBorder, RoundedCornerShape(10.dp))
                            .clickable { actions.onOpenActiveManager() }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                            contentDescription = null,
                            tint = u.onEmeraldContainer,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = mgrLabel,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = u.onEmeraldContainer,
                            maxLines = 1,
                        )
                    }
                    if (bootActive) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(MiuixTheme.colorScheme.surface.copy(alpha = 0.7f))
                                .border(0.75.dp, u.cardBorder, RoundedCornerShape(10.dp))
                                .clickable { actions.onDisableRoot() }
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PowerSettingsNew,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.onSurfaceSecondary,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "Disable boot root",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = MiuixTheme.colorScheme.onSurfaceSecondary,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class HeroPalette(
    val washStart: Color,
    val washEnd: Color,
    val border: Color,
    val accent: Color,
    val chipBg: Color,
    val chipFg: Color,
)

@Composable
private fun DeviceTelemetryCard(
    state: UniUiState,
    actions: UniActions,
    defaultExpanded: Boolean,
) {
    val u = LocalUniColors.current
    val t = state.telemetry
    val verdict = state.compatibility
    var expanded by rememberSaveable(defaultExpanded) { mutableStateOf(defaultExpanded) }
    val chevronAngle by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(240, easing = FastOutSlowInEasing),
        label = "chev",
    )

    val (badgeBg, badgeFg) = when (verdict.level) {
        CompatibilityLevel.COMPATIBLE -> u.emeraldContainer to u.onEmeraldContainer
        CompatibilityLevel.CAUTION -> u.amberContainer to u.onAmberContainer
        CompatibilityLevel.UNSUPPORTED -> u.roseContainer to u.onRoseContainer
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, u.cardBorder, RoundedCornerShape(20.dp)),
        cornerRadius = 20.dp,
        colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.surface),
        insideMargin = PaddingValues(0.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Clickable Glanceable Header
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = t.marketingName,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MiuixTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (t.modelCode.isNotBlank() && !t.marketingName.contains(t.modelCode, ignoreCase = true)) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(MiuixTheme.colorScheme.surfaceVariant)
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        text = t.modelCode,
                                        fontSize = 10.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Medium,
                                        color = MiuixTheme.colorScheme.onSurfaceSecondary,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        val osLine = listOfNotNull(
                            t.socName.takeIf { it.isNotBlank() },
                            t.oneUiVersion?.let { "One UI $it" },
                            "Android ${t.androidVersion}",
                        ).joinToString(" · ")
                        Text(
                            text = osLine,
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    UniStatusBadge(
                        text = verdict.badge,
                        containerColor = badgeBg,
                        contentColor = badgeFg,
                        modifier = Modifier.widthIn(max = 156.dp),
                    )
                    Icon(
                        imageVector = Icons.Rounded.ExpandMore,
                        contentDescription = if (expanded) "Collapse" else "Expand",
                        tint = MiuixTheme.colorScheme.onSurfaceSecondary,
                        modifier = Modifier
                            .size(20.dp)
                            .graphicsLayer { rotationZ = chevronAngle },
                    )
                }

                // 5-Chip Scannable Compatibility Matrix
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val kmiSupported = t.kmi != null && t.kmi in DeviceInfoPanel.BUNDLED_DF_KMIS &&
                        !DeviceInfoPanel.DF_UNSUPPORTED_MODELS.any { t.modelCode.startsWith(it, true) }
                    UniCompatChip(
                        label = "KMI",
                        value = t.kmi ?: "Non-GKI",
                        accentColor = if (kmiSupported) u.emerald else u.rose,
                        containerColor = if (kmiSupported) u.emeraldContainer else u.roseContainer,
                    )
                    UniCompatChip(
                        label = "ABI",
                        value = t.abi,
                        accentColor = if (t.is64Bit) MiuixTheme.colorScheme.onSurface else u.rose,
                        containerColor = MiuixTheme.colorScheme.surfaceVariant,
                    )
                    t.knoxState?.let {
                        val tripped = t.knoxTripped == true
                        UniCompatChip(
                            label = "Knox",
                            value = if (tripped) "0x1" else "0x0",
                            accentColor = if (tripped) u.amber else u.emerald,
                            containerColor = if (tripped) u.amberContainer else u.emeraldContainer,
                        )
                    }
                    UniCompatChip(
                        label = "SELinux",
                        value = t.selinuxState,
                        accentColor = when (t.selinuxState) {
                            "Permissive" -> u.amber
                            "Enforcing" -> MiuixTheme.colorScheme.onSurface
                            else -> MiuixTheme.colorScheme.onSurfaceSecondary
                        },
                        containerColor = MiuixTheme.colorScheme.surfaceVariant,
                    )
                    val managerChipValue = if (state.method.needsShizuku) {
                        state.selectedManager()?.let { "${it.label} ${it.versionName}".trim() }
                    } else {
                        val activeMgr = t.managerForFlavor(state.ksuNextMode) ?: t.installedManagers.firstOrNull()
                        activeMgr?.let { "${if (it.isNext) "Next" else "Classic"} ${it.versionName}" }
                    }
                    UniCompatChip(
                        label = "Manager",
                        value = managerChipValue ?: "Missing",
                        accentColor = if (managerChipValue != null) u.emerald else u.amber,
                        containerColor = if (managerChipValue != null) u.emeraldContainer else u.amberContainer,
                    )
                }
            }

            // Expanded Diagnostic Drawer
            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn(tween(200)) + expandVertically(spring(dampingRatio = 0.88f, stiffness = 400f)),
                exit = fadeOut(tween(150)) + shrinkVertically(tween(200)),
            ) {
                SelectionContainer {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        HorizontalDivider(thickness = 0.5.dp, color = MiuixTheme.colorScheme.dividerLine)

                        // OS & Security 2-column grid
                        UniSectionEyebrow("OS & Security")
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            UniInfoRow(
                                label = "Android / One UI",
                                value = listOfNotNull("Android ${t.androidVersion}", t.oneUiVersion?.let { "One UI $it" }).joinToString(" · "),
                                modifier = Modifier.weight(1f),
                            )
                            UniInfoRow(
                                label = "Security Patch",
                                value = t.securityPatch,
                                monospace = true,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            UniInfoRow(
                                label = "Bootloader",
                                value = t.bootloaderState,
                                modifier = Modifier.weight(1f),
                            )
                            UniInfoRow(
                                label = "Knox / SELinux",
                                value = listOfNotNull(t.knoxState?.let { "Knox $it" }, t.selinuxState).joinToString(" · "),
                                modifier = Modifier.weight(1f),
                            )
                        }
                        UniInfoRow(
                            label = "Kernel Release",
                            value = t.kernelRelease + (t.kmi?.let { "  [$it]" } ?: "  [Non-GKI]"),
                            monospace = true,
                        )

                        HorizontalDivider(thickness = 0.5.dp, color = MiuixTheme.colorScheme.dividerLine)

                        // Root & Managers
                        UniSectionEyebrow("Root & Managers")
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            UniInfoRow(
                                label = "Live Root",
                                value = t.rootState,
                                valueColor = if (t.rootedLive) u.emerald else MiuixTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            UniInfoRow(
                                label = "Installed Manager",
                                value = t.installedManagers
                                    .joinToString("\n") { "${it.label} ${it.versionName} (${it.versionCode})" }
                                    .ifEmpty { "None detected" },
                                modifier = Modifier.weight(1f),
                            )
                        }

                        HorizontalDivider(thickness = 0.5.dp, color = MiuixTheme.colorScheme.dividerLine)

                        // Hardware & Runtime
                        UniSectionEyebrow("Hardware & Runtime")
                        if (t.ramTotalBytes > 0L) {
                            val ramFrac = t.ramUsedBytes.toFloat() / t.ramTotalBytes.toFloat()
                            UniCapacityBar(
                                label = "Memory (RAM)",
                                detail = "${DeviceInfoPanel.fmtBytesGb(t.ramAvailBytes)} free / ${DeviceInfoPanel.fmtBytesGb(t.ramTotalBytes)}",
                                fraction = ramFrac,
                                barColor = u.indigo,
                            )
                        }
                        if (t.storageTotalBytes > 0L) {
                            val stFrac = t.storageUsedBytes.toFloat() / t.storageTotalBytes.toFloat()
                            UniCapacityBar(
                                label = "Internal Storage",
                                detail = "${DeviceInfoPanel.fmtBytesGb(t.storageUsedBytes)} / ${DeviceInfoPanel.fmtBytesGb(t.storageTotalBytes)}",
                                fraction = stFrac,
                                barColor = u.sky,
                            )
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            UniInfoRow("Display", t.displaySummary, modifier = Modifier.weight(1f))
                            UniInfoRow("Battery / Uptime", "${t.batterySummary} · ${t.uptimeSummary}", modifier = Modifier.weight(1f))
                        }
                        UniInfoRow(
                            label = "Build Fingerprint",
                            value = t.fingerprint,
                            monospace = true,
                        )

                        // Action Footer
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MiuixTheme.colorScheme.surfaceContainerHigh)
                                    .clickable { actions.onCopyDiagnostics() }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(
                                    imageVector = MiuixIcons.Copy,
                                    contentDescription = null,
                                    tint = MiuixTheme.colorScheme.onSurfaceContainerHigh,
                                    modifier = Modifier.size(15.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "Copy Diagnostics",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MiuixTheme.colorScheme.onSurfaceContainerHigh,
                                )
                            }
                            val spin = rememberSpinAngle(state.telemetryRefreshing)
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MiuixTheme.colorScheme.surfaceContainerHigh)
                                    .clickable(enabled = !state.telemetryRefreshing) { actions.onRefreshTelemetry() }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "Refresh",
                                    tint = MiuixTheme.colorScheme.onSurfaceContainerHigh,
                                    modifier = Modifier
                                        .size(16.dp)
                                        .graphicsLayer { rotationZ = spin },
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = "Refresh",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MiuixTheme.colorScheme.onSurfaceContainerHigh,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Unified Exploit & Flavor Control Deck:
 * - Exploit Method: 2x2 selector (DirtyFrag, Legacy, Wacom HID, POSIX Timer)
 * - KernelSU Flavor: shown for DirtyFrag / Legacy only
 */
@Composable
private fun ControlDeckCard(
    state: UniUiState,
    actions: UniActions,
) {
    val u = LocalUniColors.current
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, u.cardBorder, RoundedCornerShape(20.dp)),
        cornerRadius = 20.dp,
        colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.surface),
        insideMargin = PaddingValues(14.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            UniSectionEyebrow("Exploit Method")
            Spacer(Modifier.height(8.dp))
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MethodChoiceTile(
                        title = "DirtyFrag",
                        subtitle = stringResource(R.string.method_dirtyfrag_subtitle),
                        selected = state.method == ExploitMethod.DirtyFrag,
                        enabled = !state.running,
                        onClick = { actions.onRootMethodChanged(ExploitMethod.DirtyFrag) },
                        modifier = Modifier.weight(1f),
                    )
                    MethodChoiceTile(
                        title = "Legacy",
                        subtitle = stringResource(R.string.method_legacy_subtitle),
                        selected = state.method == ExploitMethod.Legacy,
                        enabled = !state.running,
                        onClick = { actions.onRootMethodChanged(ExploitMethod.Legacy) },
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MethodChoiceTile(
                        title = "Wacom HID",
                        subtitle = stringResource(R.string.method_wacom_subtitle),
                        selected = state.method == ExploitMethod.Wacom,
                        enabled = !state.running,
                        onClick = { actions.onRootMethodChanged(ExploitMethod.Wacom) },
                        modifier = Modifier.weight(1f),
                    )
                    MethodChoiceTile(
                        title = "Timer",
                        subtitle = stringResource(R.string.method_timer_subtitle),
                        selected = state.method == ExploitMethod.Timer,
                        enabled = !state.running,
                        onClick = { actions.onRootMethodChanged(ExploitMethod.Timer) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            if (state.method == ExploitMethod.DirtyFrag || state.method == ExploitMethod.Legacy) {
                Spacer(Modifier.height(14.dp))
                HorizontalDivider(thickness = 0.5.dp, color = MiuixTheme.colorScheme.dividerLine)
                Spacer(Modifier.height(14.dp))

                UniSectionEyebrow("KernelSU Flavor")
                Spacer(Modifier.height(8.dp))
                UniSlidingSegmentedControl(
                    options = listOf(
                        SegmentedOption("KernelSU Next"),
                        SegmentedOption("KernelSU"),
                    ),
                    selectedIndex = if (state.ksuNextMode) 0 else 1,
                    onSelect = { idx -> actions.onKsuFlavorChanged(idx == 0) },
                    enabled = !state.running,
                )
            } else {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = when (state.method) {
                        ExploitMethod.Wacom -> "Runs through Shizuku (shell UID 2000) with your selected KernelSU manager · CVE-2026-99491\nBeta / experimental — not yet tested on real devices. Report issues on GitHub."
                        else -> "Runs through Shizuku (shell UID 2000) · kernel profile resolved from uname -r · CVE-2026-98260\nBeta / experimental — not yet tested on real devices. Report issues on GitHub."
                    },
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    color = MiuixTheme.colorScheme.onSurfaceSecondary,
                )
            }
        }
    }
}

@Composable
private fun MethodChoiceTile(
    title: String,
    subtitle: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val u = LocalUniColors.current
    val container = if (selected) u.indigoContainer else MiuixTheme.colorScheme.surfaceVariant
    val borderColor = if (selected) u.indigoBorder else u.cardBorder
    val titleColor = if (selected) u.onIndigoContainer else MiuixTheme.colorScheme.onSurface
    val subColor = if (selected) u.indigo else MiuixTheme.colorScheme.onSurfaceSecondary
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(container)
            .border(if (selected) 1.2.dp else 0.75.dp, borderColor, RoundedCornerShape(12.dp))
            .semantics { this.selected = selected }
            .clickable(enabled = enabled, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        Text(
            text = title,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
            color = titleColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = subtitle,
            fontSize = 10.5.sp,
            fontFamily = if (subtitle.contains("CVE-")) FontFamily.Monospace else FontFamily.Default,
            color = subColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PrimaryActionBlock(
    state: UniUiState,
    actions: UniActions,
) {
    val u = LocalUniColors.current
    val isRooted = state.rooted || state.telemetry.rootedLive
    val verdict = state.compatibility
    val usesStepper = state.method != ExploitMethod.Legacy
    val canRun = when (state.method) {
        ExploitMethod.DirtyFrag -> !state.running && !isRooted && state.telemetry.loaded &&
            verdict.level != CompatibilityLevel.UNSUPPORTED
        ExploitMethod.Legacy -> !state.running && !isRooted && state.selectedProfileName != null
        ExploitMethod.Wacom, ExploitMethod.Timer -> !state.running && !isRooted && state.telemetry.loaded &&
            verdict.level == CompatibilityLevel.COMPATIBLE
    }
    val needsShizukuAction = state.method.needsShizuku && !state.running && !isRooted &&
        verdict.badge == "Shizuku Required"
    val blockedLabel = when {
        state.method.needsShizuku && verdict.badge == "Shizuku Required" ->
            if (state.shizukuActive) "Grant Shizuku Access" else "Start Shizuku First"
        state.method.needsShizuku && verdict.badge == "Manager Required" -> "Select KernelSU Manager"
        state.method.needsShizuku && verdict.badge == "Samsung Manager Required" -> "Install Samsung Manager"
        state.method.needsShizuku && verdict.badge == "No Profile Matched" -> "No Kernel Profile"
        state.method.needsShizuku && verdict.level == CompatibilityLevel.UNSUPPORTED -> "Not Supported"
        state.method == ExploitMethod.DirtyFrag && !state.telemetry.loaded -> "Scanning device…"
        !canRun -> "Not Supported"
        else -> null
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AnimatedContent(
            targetState = state.running,
            transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
            label = "cta_morph",
        ) { running ->
            if (running) {
                val frac by animateFloatAsState(
                    targetValue = (state.newMethodProgress / 100f).coerceIn(0.05f, 1f),
                    animationSpec = tween(260, easing = FastOutSlowInEasing),
                    label = "run_bar",
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(u.skyContainer)
                        .border(1.dp, u.skyBorder, RoundedCornerShape(16.dp))
                        .clickable { actions.onReopenExecutionSheet() }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (usesStepper) state.newMethodStage.ifBlank { "Rooting…" } else "Running legacy exploit…",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = u.onSkyContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (usesStepper) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "${state.newMethodProgress}%",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = u.sky,
                            )
                        }
                    }
                    LinearProgressIndicator(
                        progress = if (usesStepper) frac else null,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
                val (label, icon) = when {
                    isRooted -> stringResource(R.string.action_already_root) to Icons.Rounded.CheckCircle
                    blockedLabel != null -> blockedLabel to Icons.Rounded.WarningAmber
                    else -> stringResource(R.string.action_run) to Icons.Rounded.Bolt
                }
                val ctaEnabled = canRun || needsShizukuAction
                val ctaAction: () -> Unit = if (needsShizukuAction) {
                    actions::onShizukuPermissionRequest
                } else {
                    actions::onRun
                }
                UniTactilePrimaryButton(
                    text = label,
                    onClick = ctaAction,
                    enabled = ctaEnabled,
                    icon = icon,
                    containerColor = if (needsShizukuAction) u.amber else MiuixTheme.colorScheme.primary,
                    contentColor = Color.White,
                    disabledContainerColor = when {
                        isRooted -> u.emeraldContainer
                        blockedLabel != null -> u.amberContainer
                        else -> MiuixTheme.colorScheme.disabledPrimaryButton
                    },
                    disabledContentColor = when {
                        isRooted -> u.onEmeraldContainer
                        blockedLabel != null -> u.onAmberContainer
                        else -> MiuixTheme.colorScheme.disabledOnPrimaryButton
                    },
                )
            }
        }

        if (needsShizukuAction) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (state.shizukuActive) u.indigoContainer else u.amberContainer)
                    .border(
                        1.dp,
                        if (state.shizukuActive) u.indigoBorder else u.amberBorder,
                        RoundedCornerShape(12.dp),
                    )
                    .clickable(enabled = !state.running) { actions.onShizukuPermissionRequest() }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (state.shizukuActive) "Grant Shizuku permission to UniRoot Next →"
                    else "Shizuku is not running — start Shizuku (Wireless Debugging)",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (state.shizukuActive) u.onIndigoContainer else u.onAmberContainer,
                    textAlign = TextAlign.Center,
                )
            }
        } else if (state.method == ExploitMethod.Timer && !state.running && !isRooted &&
            state.timerEffectiveSamsung() && state.timerSamsungManagerProblem != null
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(u.amberContainer)
                    .border(1.dp, u.amberBorder, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
            ) {
                Text(
                    text = state.timerSamsungManagerProblem,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    color = u.onAmberContainer,
                )
            }
        }

        if (!isRooted && !state.running && state.method == ExploitMethod.DirtyFrag && verdict.suggestOldExploit) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MiuixTheme.colorScheme.surfaceVariant)
                    .clickable { actions.onRootMethodChanged(ExploitMethod.Legacy) }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Switch to Old Exploit profiles →",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = u.indigo,
                )
            }
        }
    }
}

@Composable
private fun ActiveMethodConfigSection(
    state: UniUiState,
    actions: UniActions,
    onOpenProfileSheet: () -> Unit,
    onAddProfile: () -> Unit,
) {
    AnimatedContent(
        targetState = state.method,
        transitionSpec = {
            (fadeIn(tween(180)) + slideInVertically(tween(220)) { it / 18 }) togetherWith
                fadeOut(tween(120)) using SizeTransform(clip = false)
        },
        label = "method_cfg",
    ) { method ->
        when (method) {
            ExploitMethod.DirtyFrag -> NewMethodConfigCards(state = state, actions = actions)
            ExploitMethod.Legacy -> OldMethodConfigCards(
                state = state,
                actions = actions,
                onOpenProfileSheet = onOpenProfileSheet,
                onAddProfile = onAddProfile,
            )
            ExploitMethod.Wacom -> WacomConfigCards(state = state, actions = actions)
            ExploitMethod.Timer -> TimerConfigCards(state = state, actions = actions)
        }
    }
}

@Composable
private fun NewMethodConfigCards(
    state: UniUiState,
    actions: UniActions,
) {
    val u = LocalUniColors.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Card A: ksud Profile + Calm Smart Update Strip (NO loud blue button when up to date!)
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, u.cardBorder, RoundedCornerShape(20.dp)),
            cornerRadius = 20.dp,
            colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.surface),
            insideMargin = PaddingValues(0.dp),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (state.ksuNextMode && state.ksudNextProfiles.isNotEmpty()) {
                    OverlaySpinnerPreference(
                        title = stringResource(R.string.ksud_next_profile_label),
                        items = state.ksudNextProfiles.map { DropdownItem(icon = null, title = it.label) },
                        selectedIndex = state.ksudNextProfiles
                            .indexOfFirst { it.id == state.ksudNextProfileId }
                            .coerceAtLeast(0),
                        showValue = true,
                        onSelectedIndexChange = { idx ->
                            state.ksudNextProfiles.getOrNull(idx)?.let { actions.onKsudNextProfileChanged(it.id) }
                        },
                    )
                } else if (!state.ksuNextMode && state.ksudClassicProfiles.isNotEmpty()) {
                    OverlaySpinnerPreference(
                        title = stringResource(R.string.ksud_next_profile_label),
                        items = state.ksudClassicProfiles.map { DropdownItem(icon = null, title = it.label) },
                        selectedIndex = state.ksudClassicProfiles
                            .indexOfFirst { it.id == state.ksudClassicProfileId }
                            .coerceAtLeast(0),
                        showValue = true,
                        onSelectedIndexChange = { idx ->
                            state.ksudClassicProfiles.getOrNull(idx)?.let { actions.onKsudClassicProfileChanged(it.id) }
                        },
                    )
                }

                HorizontalDivider(thickness = 0.5.dp, color = MiuixTheme.colorScheme.dividerLine)

                SmartKsudUpdateStrip(
                    ksuNextMode = state.ksuNextMode,
                    checkState = state.ksudCheckState,
                    updating = state.ksudUpdateRunning,
                    onRefreshCheck = { actions.onCheckKsudUpdates(forceRefresh = true) },
                    onUpdateNow = { actions.onUpdateKsud(forceRepatch = false) },
                )
            }
        }

        // Card B: Boot & Soft-Reboot Behavior
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, u.cardBorder, RoundedCornerShape(20.dp)),
            cornerRadius = 20.dp,
            colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.surface),
            insideMargin = PaddingValues(0.dp),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                SwitchPreference(
                    checked = state.newMethodBootEnabled,
                    onCheckedChange = actions::onNewMethodBootChanged,
                    title = stringResource(R.string.new_method_boot_title),
                    summary = stringResource(R.string.new_method_boot_summary),
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    thickness = 0.5.dp,
                    color = MiuixTheme.colorScheme.dividerLine,
                )
                SwitchPreference(
                    checked = state.newMethodAutoSoftReboot,
                    onCheckedChange = actions::onNewMethodSoftRebootChanged,
                    title = stringResource(R.string.new_method_soft_reboot_title),
                    summary = stringResource(R.string.new_method_soft_reboot_summary),
                )
            }
        }
    }
}

/**
 * Calm-by-default ksud update strip:
 * - Up to date: subtle emerald check + version + quiet refresh button (NO loud blue CTA!).
 * - Update available: expands cleanly into an Indigo update row with an "Update & Patch" button.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SmartKsudUpdateStrip(
    ksuNextMode: Boolean,
    checkState: KsudUpdateCheckState,
    updating: Boolean,
    onRefreshCheck: () -> Unit,
    onUpdateNow: () -> Unit,
) {
    val u = LocalUniColors.current
    val flavorLabel = if (ksuNextMode) "ksud Next" else "ksud Classic"

    AnimatedContent(
        targetState = checkState,
        transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) using SizeTransform(clip = false) },
        label = "ksud_strip",
    ) { st ->
        when (st) {
            is KsudUpdateCheckState.UpdateAvailable -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(u.indigoContainer)
                        .border(1.dp, u.indigoBorder, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "$flavorLabel update",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = u.onIndigoContainer,
                                maxLines = 1,
                            )
                            Text(
                                text = "v${st.localVersion} → ${st.remoteTag}",
                                fontSize = 11.5.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                color = u.indigo,
                                maxLines = 1,
                            )
                        }
                        Text(
                            text = "Patch upstream binary with 8 Samsung KDP+DEFEX modules",
                            fontSize = 11.5.sp,
                            color = u.onIndigoContainer.copy(alpha = 0.78f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(MiuixTheme.colorScheme.primary)
                            .clickable(enabled = !updating) { onUpdateNow() }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = if (updating) "Patching…" else "Update",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            maxLines = 1,
                        )
                    }
                }
            }
            is KsudUpdateCheckState.Checking -> {
                val spin = rememberSpinAngle(true)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.onSurfaceSecondary,
                        modifier = Modifier
                            .size(16.dp)
                            .graphicsLayer { rotationZ = spin },
                    )
                    Text(
                        text = "Checking upstream $flavorLabel (local v${st.localVersion})…",
                        fontSize = 12.5.sp,
                        color = MiuixTheme.colorScheme.onSurfaceSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            is KsudUpdateCheckState.UpToDate -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = u.emerald,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "$flavorLabel up to date · v${st.localVersion}",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onSurfaceSecondary,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    IconButton(onClick = onRefreshCheck) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Check for ksud update",
                            tint = u.textTertiary,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
            }
            is KsudUpdateCheckState.Error -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CloudOff,
                        contentDescription = null,
                        tint = u.textTertiary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "$flavorLabel v${st.localVersion} · ${st.message}",
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceSecondary,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "Retry",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = u.indigo,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onRefreshCheck() }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
            KsudUpdateCheckState.Idle -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Tap to check latest $flavorLabel release",
                        fontSize = 12.5.sp,
                        color = MiuixTheme.colorScheme.onSurfaceSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onRefreshCheck) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Check for ksud update",
                            tint = u.indigo,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OldMethodConfigCards(
    state: UniUiState,
    actions: UniActions,
    onOpenProfileSheet: () -> Unit,
    onAddProfile: () -> Unit,
) {
    val u = LocalUniColors.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Card A: Device Profile Picker + Add/Manage
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, u.cardBorder, RoundedCornerShape(20.dp)),
            cornerRadius = 20.dp,
            colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.surface),
            insideMargin = PaddingValues(0.dp),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (state.profiles.isNotEmpty()) {
                    OverlaySpinnerPreference(
                        title = stringResource(R.string.profile_label),
                        items = state.profiles.map { DropdownItem(icon = null, title = it.name) },
                        selectedIndex = state.profiles.indexOfFirst { it.name == state.selectedProfileName }.coerceAtLeast(0),
                        showValue = true,
                        onSelectedIndexChange = actions::onProfileSelected,
                    )
                } else {
                    Text(
                        text = stringResource(R.string.no_profile_selected),
                        fontSize = 13.5.sp,
                        color = MiuixTheme.colorScheme.onSurfaceSecondary,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                HorizontalDivider(thickness = 0.5.dp, color = MiuixTheme.colorScheme.dividerLine)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MiuixTheme.colorScheme.surfaceContainerHigh)
                            .clickable { onAddProfile() }
                            .padding(vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            tint = MiuixTheme.colorScheme.onSurfaceContainerHigh,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = stringResource(R.string.action_add_profile),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.onSurfaceContainerHigh,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MiuixTheme.colorScheme.surfaceContainerHigh)
                            .clickable { onOpenProfileSheet() }
                            .padding(vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = null,
                            tint = MiuixTheme.colorScheme.onSurfaceContainerHigh,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = "Manage",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.onSurfaceContainerHigh,
                        )
                    }
                }
            }
        }

        // Card B: Shizuku Toggle + Live Binder Status
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, u.cardBorder, RoundedCornerShape(20.dp)),
            cornerRadius = 20.dp,
            colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.surface),
            insideMargin = PaddingValues(0.dp),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                SwitchPreference(
                    checked = state.shizukuEnabled,
                    onCheckedChange = actions::onShizukuChanged,
                    title = stringResource(R.string.shizuku_label),
                    summary = stringResource(R.string.shizuku_summary),
                )
                HorizontalDivider(thickness = 0.5.dp, color = MiuixTheme.colorScheme.dividerLine)
                val (shizText, shizColor, shizBg) = when {
                    state.shizukuActive && state.shizukuPermitted ->
                        Triple("Shizuku binder active · Permission granted", u.onEmeraldContainer, u.emeraldContainer)
                    state.shizukuActive ->
                        Triple("Shizuku running · Permission required", u.onAmberContainer, u.amberContainer)
                    else ->
                        Triple("Shizuku not running", MiuixTheme.colorScheme.onSurfaceSecondary, MiuixTheme.colorScheme.surfaceVariant)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    UniStatusBadge(text = shizText, containerColor = shizBg, contentColor = shizColor)
                }
            }
        }

        // Card C: Legacy Tools Jump Link
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, u.cardBorder, RoundedCornerShape(20.dp)),
            cornerRadius = 20.dp,
            colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.surface),
            insideMargin = PaddingValues(0.dp),
        ) {
            ArrowPreference(
                title = "Legacy Exploit Tools",
                summary = "Root My Galaxy feed, Instant Root, Auto-root & Latest KSU",
                onClick = actions::onJumpToLegacySettings,
            )
        }
    }
}

// ---------------------------------------------------------------------
// Wacom HID (CVE-2026-99491) / POSIX timer (CVE-2026-98260) config
// ---------------------------------------------------------------------

@Composable
private fun ShizukuStatusCard(
    state: UniUiState,
    actions: UniActions,
    subtitle: String,
) {
    val u = LocalUniColors.current
    val (label, bg, fg) = when {
        !state.shizukuActive -> Triple("Not running", MiuixTheme.colorScheme.surfaceVariant, MiuixTheme.colorScheme.onSurfaceSecondary)
        !state.shizukuPermitted -> Triple("Permission required", u.amberContainer, u.onAmberContainer)
        else -> Triple("Ready · shell UID 2000", u.emeraldContainer, u.onEmeraldContainer)
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, u.cardBorder, RoundedCornerShape(20.dp)),
        cornerRadius = 20.dp,
        colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.surface),
        insideMargin = PaddingValues(14.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Shizuku Shell",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = subtitle,
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                        color = MiuixTheme.colorScheme.onSurfaceSecondary,
                    )
                }
                UniStatusBadge(text = label, containerColor = bg, contentColor = fg)
            }
            if (!state.shizukuActive || !state.shizukuPermitted) {
                if (!state.shizukuActive) {
                    Text(
                        text = "Start Shizuku from Wireless Debugging (or the Shizuku app), then refresh. UniRoot cannot run this exploit without Shizuku's shell permission.",
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                        color = u.onAmberContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(u.amberContainer)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (state.shizukuActive && !state.shizukuPermitted) {
                        ConfigActionButton(
                            text = "Grant Shizuku permission",
                            onClick = actions::onShizukuPermissionRequest,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    ConfigActionButton(
                        text = "Refresh status",
                        onClick = actions::onRefreshTelemetry,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun ConfigCard(
    content: @Composable () -> Unit,
) {
    val u = LocalUniColors.current
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, u.cardBorder, RoundedCornerShape(20.dp)),
        cornerRadius = 20.dp,
        colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.surface),
        insideMargin = PaddingValues(0.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) { content() }
    }
}

@Composable
private fun ConfigActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
) {
    val u = LocalUniColors.current
    val bg = if (primary) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.surfaceContainerHigh
    val fg = if (primary) Color.White else MiuixTheme.colorScheme.onSurfaceContainerHigh
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (enabled) bg else MiuixTheme.colorScheme.surfaceVariant)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) fg else MiuixTheme.colorScheme.onSurfaceSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun managerItemTitle(m: SuManager): String {
    val ver = m.versionName.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()
    return "${m.label}$ver (${m.packageName})"
}

@Composable
private fun ManagerPickerRows(
    state: UniUiState,
    actions: UniActions,
    note: String,
) {
    val u = LocalUniColors.current
    if (state.suManagers.isNotEmpty()) {
        val selectedIdx = state.suManagers
            .indexOfFirst { it.packageName == (state.selectedManager()?.packageName) }
            .coerceAtLeast(0)
        OverlaySpinnerPreference(
            title = "KernelSU Manager",
            items = state.suManagers.map { DropdownItem(icon = null, title = managerItemTitle(it)) },
            selectedIndex = selectedIdx,
            showValue = true,
            onSelectedIndexChange = { idx ->
                state.suManagers.getOrNull(idx)?.let { actions.onSuManagerSelected(it.packageName) }
            },
        )
    } else {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(u.amberContainer)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = "No KernelSU-family manager detected",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = u.onAmberContainer,
            )
            Text(
                text = note,
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                color = u.onAmberContainer,
            )
        }
    }
    HorizontalDivider(thickness = 0.5.dp, color = MiuixTheme.colorScheme.dividerLine)
    SwitchPreference(
        checked = state.disableModules,
        onCheckedChange = actions::onDisableModulesChanged,
        title = "Disable modules during exploit",
        summary = "Passes CVE_KSU_DISABLE_MODULES=1 so the late-load starts without user modules",
    )
    if (state.suManagers.isEmpty()) {
        Text(
            text = "Install KernelSU, KernelSU-Next, SukiSU or another libksud manager, then refresh the device scan.",
            fontSize = 11.sp,
            color = MiuixTheme.colorScheme.onSurfaceSecondary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        )
    }
}

private const val ISSUES_URL = "https://github.com/MahanYTT/UniRoot-Next/issues"

@Composable
private fun ExperimentalNoticeCard(backend: String) {
    val u = LocalUniColors.current
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, u.cardBorder, RoundedCornerShape(20.dp)),
        cornerRadius = 20.dp,
        colors = CardDefaults.defaultColors(color = u.amberContainer),
        insideMargin = PaddingValues(14.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = u.onAmberContainer,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "$backend · Beta / Experimental",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = u.onAmberContainer,
                )
            }
            Text(
                text = "This backend is new and has not been tested on real devices yet. Expect rough edges, and a failed attempt may require a reboot. If it fails or misbehaves, please report it on GitHub Issues with your device model, kernel release and run log.",
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                color = u.onAmberContainer,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MiuixTheme.colorScheme.surface)
                    .clickable {
                        runCatching { uriHandler.openUri(ISSUES_URL) }
                            .onFailure { Toast.makeText(context, "No browser app available", Toast.LENGTH_SHORT).show() }
                    }
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Report issues on GitHub",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = u.indigo,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                    contentDescription = null,
                    tint = u.indigo,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun WacomConfigCards(
    state: UniUiState,
    actions: UniActions,
) {
    val u = LocalUniColors.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ExperimentalNoticeCard("Wacom HID (CVE-2026-99491)")

        ShizukuStatusCard(
            state = state,
            actions = actions,
            subtitle = "Wacom HID (CVE-2026-99491) stages its payload through the Shizuku shell user (UID 2000).",
        )

        ConfigCard {
            ManagerPickerRows(
                state = state,
                actions = actions,
                note = "Wacom HID needs an installed manager's libksud.so to supply the KernelSU late-load module.",
            )
        }

        ConfigCard {
            val options = ArrayList<String>()
            options.add("Auto (match kernel release)")
            state.wacomProfiles.forEach { options.add(it.label) }
            val selectedIdx = if (state.wacomProfileOverride.isBlank() || state.wacomProfileOverride == "auto") 0
            else (state.wacomProfiles.indexOfFirst { it.id == state.wacomProfileOverride } + 1).coerceAtLeast(0)
            OverlaySpinnerPreference(
                title = "Wacom kernel profile",
                items = options.map { DropdownItem(icon = null, title = it) },
                selectedIndex = selectedIdx.coerceIn(0, options.lastIndex),
                showValue = true,
                onSelectedIndexChange = { idx ->
                    if (idx <= 0) actions.onWacomProfileChanged("auto")
                    else state.wacomProfiles.getOrNull(idx - 1)?.let { actions.onWacomProfileChanged(it.id) }
                },
            )
            HorizontalDivider(thickness = 0.5.dp, color = MiuixTheme.colorScheme.dividerLine)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Stages run.sh, run_99491.sh, s26u_99491, symbol tables, 6 KernelSU modules and ${state.wacomProfiles.size} profiles to /data/local/tmp/cve98260. Deploy runs automatically before the exploit.",
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    color = MiuixTheme.colorScheme.onSurfaceSecondary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ConfigActionButton(
                        text = "Prepare payload",
                        onClick = actions::onDeployWacom,
                        enabled = !state.running,
                        modifier = Modifier.weight(1f),
                    )
                    ConfigActionButton(
                        text = "Clean staged files",
                        onClick = actions::onCleanWacom,
                        enabled = !state.running,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        ConfigCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = "CVE-2026-99491 · ARM64 GKI 2.0 · BETA / EXPERIMENTAL",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = u.indigo,
                )
                Text(
                    text = "A parked exploit is deliberately left running (killing it can panic the kernel). Reboot before retrying. On success UniRoot restarts the selected manager and, when available, LSPosed.",
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    color = MiuixTheme.colorScheme.onSurfaceSecondary,
                )
                Text(
                    text = "Backend: 1Root-S26 (MIT License).",
                    fontSize = 10.5.sp,
                    color = u.textTertiary,
                )
            }
        }
    }
}

@Composable
private fun TimerConfigCards(
    state: UniUiState,
    actions: UniActions,
) {
    val u = LocalUniColors.current
    val catalog = state.timerCatalog
    val pin = state.timerProfileOverride.trim()
    val pinnedProfile = catalog?.profiles?.firstOrNull { it.name == pin && pin.isNotEmpty() }
    val effectiveSamsung = pinnedProfile?.samsung ?: state.timerSamsungMode
    val profileOptions = catalog?.profiles.orEmpty()
        .filter { it.samsung == effectiveSamsung }
        .sortedWith(compareBy({ it.kind }, { it.name }))
    val autoProfile = catalog?.automatic()
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ExperimentalNoticeCard("POSIX CPU Timer (CVE-2026-98260)")

        ShizukuStatusCard(
            state = state,
            actions = actions,
            subtitle = "POSIX CPU timer (CVE-2026-98260) stages and runs timer, kernel profiles and ksud through the Shizuku shell user (UID 2000).",
        )

        // Mode + kernel profile
        ConfigCard {
            SwitchPreference(
                checked = state.timerSamsungMode,
                onCheckedChange = actions::onTimerSamsungModeChanged,
                title = "Samsung chain (diabl0w/KernelSU)",
                summary = "Runs timer --samsung fake with the bundled Samsung ksud. Requires the samsung-v* KernelSU build.",
            )
            if (effectiveSamsung && state.timerSamsungManagerProblem != null) {
                Text(
                    text = state.timerSamsungManagerProblem,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    color = u.onAmberContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(u.amberContainer)
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                )
            }
            HorizontalDivider(thickness = 0.5.dp, color = MiuixTheme.colorScheme.dividerLine)
            val optionTitles = ArrayList<String>()
            val autoTitle = if (autoProfile != null && autoProfile.samsung == effectiveSamsung) {
                "Auto — ${autoProfile.label} [${autoProfile.banner()}]"
            } else {
                "Auto — no matching ${if (effectiveSamsung) "Samsung" else "generic"} profile"
            }
            optionTitles.add(autoTitle)
            profileOptions.forEach { p ->
                val kindTag = when (p.kind) {
                    "samsung" -> "Samsung"
                    "dirty" -> "Device"
                    else -> "Generic"
                }
                optionTitles.add("${p.label} · ${p.banner()} · $kindTag")
            }
            val selectedIdx = if (pin.isEmpty()) 0
            else (profileOptions.indexOfFirst { it.name == pin } + 1).coerceAtLeast(0)
            OverlaySpinnerPreference(
                title = "Kernel profile",
                items = optionTitles.map { DropdownItem(icon = null, title = it) },
                selectedIndex = selectedIdx.coerceIn(0, optionTitles.lastIndex),
                showValue = true,
                onSelectedIndexChange = { idx ->
                    if (idx <= 0) actions.onTimerProfileSelected("")
                    else profileOptions.getOrNull(idx - 1)?.let { actions.onTimerProfileSelected(it.name) }
                },
            )
            val runningLine = if (catalog != null) {
                "Running uname -r: ${catalog.runningRelease} · page ${catalog.runningPageSize} · ${state.telemetry.modelCode.ifBlank { state.telemetry.marketingName }} / Android ${state.telemetry.androidVersion}"
            } else {
                "Loading packaged timer profiles…"
            }
            val chosen = state.timerSelectedProfile()
            Text(
                text = runningLine + if (chosen != null) "\nSelected: ${chosen.label} (${chosen.name})${if (pin.isNotEmpty()) " · pinned" else " · automatic"}" else "\nNo matching profile — pick one manually.",
                fontSize = 11.sp,
                lineHeight = 15.sp,
                fontFamily = FontFamily.Monospace,
                color = MiuixTheme.colorScheme.onSurfaceSecondary,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            )
            HorizontalDivider(thickness = 0.5.dp, color = MiuixTheme.colorScheme.dividerLine)
            SwitchPreference(
                checked = state.timerForceProfile,
                onCheckedChange = actions::onTimerForceProfileChanged,
                title = "Force profile",
                summary = "Append --force when the timer binary supports it (logs profile mismatches instead of refusing)",
            )
        }

        // Options (Timer binary auto-discovers a manager in generic mode and uses
        // diabl0w/KernelSU in Samsung mode; it does not read Wacom's picker/disable flag.)
        ConfigCard {
            if (!effectiveSamsung && state.suManagers.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(u.amberContainer)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = "No KernelSU-family manager detected",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = u.onAmberContainer,
                    )
                    Text(
                        text = "Generic timer late-load discovers a manager's libksud.so automatically, but a supported manager must be installed.",
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                        color = u.onAmberContainer,
                    )
                }
                HorizontalDivider(thickness = 0.5.dp, color = MiuixTheme.colorScheme.dividerLine)
            }
            SwitchPreference(
                checked = state.timerKeepPermissive && !effectiveSamsung,
                onCheckedChange = actions::onTimerKeepPermissiveChanged,
                enabled = !effectiveSamsung,
                title = "Keep SELinux permissive",
                summary = if (effectiveSamsung) "Samsung mode leaves SELinux to ksud"
                else "Retries setenforce 0 for 12s after KernelSU late-load (writes /data/local/tmp/ksu_enforce.log)",
            )
            HorizontalDivider(thickness = 0.5.dp, color = MiuixTheme.colorScheme.dividerLine)
            SwitchPreference(
                checked = state.timerSoftRestart,
                onCheckedChange = actions::onTimerSoftRestartChanged,
                title = "Soft restart Android after root",
                summary = "Runs ksud soft-reboot once per boot after KernelSU is active (best-effort)",
            )
        }

        // Timer status + maintenance
        ConfigCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "Timer status",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                val info = state.timerInfo
                if (info != null) {
                    Text(
                        text = "KernelSU: ${if (info.ksu) "active" else "not loaded"} · SELinux: ${info.selinux}\nseccomp: ${info.seccomp} · ksud: ${info.ksud}",
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MiuixTheme.colorScheme.onSurfaceSecondary,
                    )
                } else {
                    Text(
                        text = if (state.shizukuActive && state.shizukuPermitted) "Reading timer status…"
                        else "Connect Shizuku to read KernelSU / SELinux / seccomp status.",
                        fontSize = 11.5.sp,
                        color = MiuixTheme.colorScheme.onSurfaceSecondary,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ConfigActionButton(
                        text = "Prepare timer",
                        onClick = { actions.onDeployTimer(false) },
                        enabled = !state.running,
                        modifier = Modifier.weight(1f),
                    )
                    ConfigActionButton(
                        text = "Reinstall timer",
                        onClick = { actions.onDeployTimer(true) },
                        enabled = !state.running,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ConfigActionButton(
                        text = "Clean staged files",
                        onClick = actions::onCleanTimer,
                        enabled = !state.running,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "One exploit chain per boot. A parked attempt or parked KernelSU stage is never killed — reboot before retrying. Profile/device mismatch logs are advisory.",
                    fontSize = 11.sp,
                    lineHeight = 14.5.sp,
                    color = u.textTertiary,
                )
                Text(
                    text = "Backend: Chillet's Laboratory (MIT License). Samsung ksud: diabl0w/KernelSU.",
                    fontSize = 10.5.sp,
                    color = u.textTertiary,
                )
            }
        }
    }
}

@Composable
private fun HomeFooter() {
    Text(
        text = "UniRoot Next v${BuildConfig.VERSION_NAME} · ${stringResource(R.string.made_by)}",
        fontSize = 11.5.sp,
        color = LocalUniColors.current.textTertiary,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 4.dp),
    )
}

package dev.herdwatch.ui

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.herdwatch.R
import dev.herdwatch.data.AppPreferences
import dev.herdwatch.data.LanguageMode
import dev.herdwatch.data.ThemeMode
import dev.herdwatch.data.UpdateChecker
import dev.herdwatch.model.HostRuntime
import dev.herdwatch.ui.design.DsElev
import dev.herdwatch.ui.design.DsMotion
import dev.herdwatch.ui.design.DsRadius
import dev.herdwatch.ui.design.DsSpace
import dev.herdwatch.ui.design.DsTypography
import dev.herdwatch.ui.design.NeoButton
import dev.herdwatch.ui.design.NeoDialog
import dev.herdwatch.ui.design.neoInset
import dev.herdwatch.ui.design.NeoPageHeader
import dev.herdwatch.ui.design.NeoButtonTone
import dev.herdwatch.ui.design.NeoCard
import dev.herdwatch.ui.design.NeoGlyph
import dev.herdwatch.ui.design.NeoIcon
import dev.herdwatch.ui.design.NeoIconButton
import dev.herdwatch.ui.design.NeoSection
import dev.herdwatch.ui.design.NeoSegmented
import dev.herdwatch.ui.design.NeoSpinner
import dev.herdwatch.ui.design.NeoWell
import dev.herdwatch.ui.design.ds
import kotlin.math.roundToInt
import dev.herdwatch.ui.design.spacing

/**
 * Settings is a control panel, not a manual: four groups of real switches, one danger action, and
 * a folded help shelf at the bottom. Documentation that used to occupy its own cards is now either
 * a one-line fact next to the thing it explains, or folded into "about".
 *
 * Every control here is bound to a [dev.herdwatch.data.PreferencesStore] value, so what the page
 * shows is exactly what the app will do on the next launch.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun SettingsScreen(
    hosts: List<HostRuntime>,
    scrollToTopTick: Int = 0,
    preferences: AppPreferences = AppPreferences(),
    storeError: String? = null,
    onLanguage: (LanguageMode) -> Unit = {},
    onTheme: (ThemeMode) -> Unit = {},
    onFontSize: (Float) -> Unit = {},
    onResetFingerprints: () -> Unit = {},
    version: String = "",
    update: UpdateUi = UpdateUi(),
    onCheckUpdate: () -> Unit = {},
    onDismissUpdate: () -> Unit = {},
    onInstallUpdate: () -> Unit = {},
    onOpenInstallPermission: () -> Unit = {},
) {
    var confirmReset by remember { mutableStateOf(false) }
    val colors = ds()
    val scrollState = rememberScrollState()
    var handledScrollTick by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(scrollToTopTick) {
        if (scrollToTopTick > handledScrollTick) {
            handledScrollTick = scrollToTopTick
            scrollState.animateScrollTo(0)
        }
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(scrollState),
    ) {
        // Settings is a root tab, so it shows no back chevron: the tab bar is the way out, and a
        // chevron here was the reason this page's header was 12dp shorter than the other two roots.
        NeoPageHeader(
            title = stringResource(R.string.settings_title),
            subtitle = stringResource(R.string.settings_subtitle),
            // Same root header chassis as the inbox and hosts.
            leading = ({ BrandMark(mark = 28.dp) }),
            compact = true,
        )

        // The credential store can fail independently of any host (a lost Keystore entry). Say so
        // where the user comes to fix configuration, instead of showing an empty fleet as if the
        // machines had never been added.
        if (!storeError.isNullOrBlank()) {
            NeoWell(
                Modifier
                    .fillMaxWidth()
                    .padding(start = spacing().gutter, end = spacing().gutter, top = spacing().block),
                corner = DsRadius.control,
            ) {
                Row(
                    Modifier.padding(horizontal = DsSpace.l, vertical = DsSpace.m),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NeoIcon(NeoGlyph.Warning, modifier = Modifier.size(18.dp), tint = colors.warn)
                    Spacer(Modifier.width(DsSpace.m))
                    Text(storeError, style = DsTypography.body, color = colors.warn)
                }
            }
        }

        SettingsGroup(stringResource(R.string.settings_group_appearance)) {
            LanguageRow(preferences.language, onLanguage)
            OptionRow(
                title = stringResource(R.string.settings_theme_title),
                subtitle = stringResource(R.string.settings_theme_summary),
                options = listOf(
                    stringResource(R.string.settings_theme_system),
                    stringResource(R.string.settings_theme_light),
                    stringResource(R.string.settings_theme_dark),
                ),
                modes = listOf(ThemeMode.SYSTEM, ThemeMode.LIGHT, ThemeMode.DARK),
                selected = preferences.theme,
                onSelect = onTheme,
            )
        }

        // One habit: how big the text is. Everything else that used to live here (输入模式, 按键栏
        // 行数, 长按连发) was a switch for a decision the app should have made itself.
        SettingsGroup(stringResource(R.string.settings_group_terminal)) {
            FontSizeRow(preferences.terminalFontSize, onFontSize)
        }

        // Only interactive rows here. The three static statements that used to live in this group
        // (foreground-only, credentials stay local, no telemetry) were unclickable text taking a
        // row each; they are now one caption at the very bottom of the page.
        SettingsGroup(stringResource(R.string.settings_group_security)) {
            DangerRow(
                title = stringResource(R.string.settings_reset_fp_title),
                subtitle = stringResource(R.string.settings_reset_fp_summary),
                action = stringResource(R.string.settings_reset_fp_action),
                onClick = { confirmReset = true },
            )
        }

        // Updating lives here rather than behind a website link: the release page is a download
        // button, and a phone that opens a browser to fetch an APK has already lost the user.
        SettingsGroup(stringResource(R.string.settings_group_about)) {
            UpdatePanel(
                update = update,
                onCheck = onCheckUpdate,
                onInstall = onInstallUpdate,
                onPermission = onOpenInstallPermission,
                onDismiss = onDismissUpdate,
            )
        }

        Text(
            stringResource(R.string.settings_version_footnote, version),
            style = DsTypography.micro,
            color = colors.textFaint,
            // Same gutter as every other block: 24dp here aligned the footnote with neither the
            // card edge (16) nor the card content (32), so it read as a stray indent.
            modifier = Modifier.fillMaxWidth().padding(horizontal = spacing().gutter, vertical = DsSpace.l),
        )
        Spacer(Modifier.height(DsSpace.xxl))
    }

    if (confirmReset) {
        ResetFingerprintDialog(
            onDismiss = { confirmReset = false },
            onConfirm = {
                confirmReset = false
                onResetFingerprints()
            },
        )
    }
}

// ---------------------------------------------------------------- groups and rows

/** Section label plus one raised panel: the only two levels this page needs. */
@Composable
private fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(start = spacing().gutter, end = spacing().gutter, top = spacing().block)) {
        NeoSection(title)
        NeoCard(Modifier.fillMaxWidth(), depth = DsElev.rest) {
            Column(
                Modifier.padding(horizontal = DsSpace.l, vertical = DsSpace.s),
                content = content,
            )
        }
    }
}

/**
 * Title/subtitle on the left, a control on the right. Used for toggles and steppers where the
 * control has a fixed width; segmented controls get their own full-width layout below.
 */
@Composable
private fun SettingRow(
    title: String,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val colors = ds()
    val clickable = if (onClick == null) {
        Modifier
    } else {
        Modifier.clickable(role = Role.Button, onClick = onClick)
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).then(clickable).padding(vertical = DsSpace.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Deliberate 2dp between the two lines, same as every other two-line row in the app.
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(DsSpace.xxs)) {
            Text(
                title,
                style = DsTypography.bodyStrong,
                color = colors.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = DsTypography.caption,
                    color = colors.textSoft,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(DsSpace.m))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DsSpace.xs),
                content = trailing,
            )
        }
    }
}

/** Read-only fact: no control, so it reads as a statement rather than an affordance. */
@Composable
private fun InfoRow(title: String, subtitle: String) {
    SettingRow(title = title, subtitle = subtitle)
}

/**
 * Segmented choice. The track takes the full row width under the label instead of sitting on the
 * right: three English options plus a label do not fit side by side at 360dp.
 */
@Composable
private fun <T> OptionRow(
    title: String,
    subtitle: String,
    options: List<String>,
    modes: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    val colors = ds()
    val index = modes.indexOf(selected).coerceAtLeast(0)
    // Label above, control below — always. The earlier side-by-side variant looked tidier on paper
    // but squeezed English titles into "Snapshot li…" and subtitles into three clipped lines, and
    // it changed shape again at 1.3x font. One shape at every size beats a conditional layout.
    Column(Modifier.fillMaxWidth().padding(vertical = DsSpace.s)) {
        Text(title, style = DsTypography.bodyStrong, color = colors.text)
        Spacer(Modifier.height(DsSpace.xxs))
        Text(
            subtitle,
            style = DsTypography.caption,
            color = colors.textSoft,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(DsSpace.s))
        NeoSegmented(
            options = options,
            selectedIndex = index,
            onSelect = { i -> modes.getOrNull(i)?.let(onSelect) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Font size as a segmented choice, like every other setting on this page.
 *
 * It was a pair of `−` / `+` keys around a readout — the terminal's own grammar, which reads well
 * on a terminal page and poorly here. This page's other two settings are segmented tracks, so the
 * reader had to learn a second control for the third one, and the stepper hid both of the facts a
 * bounded choice should show: which sizes exist, and which end of the range you are at. Both are
 * visible on the track, and the track is the same width as the two above it.
 */
@Composable
private fun FontSizeRow(size: Float, onFontSize: (Float) -> Unit) {
    val min = AppPreferences.MIN_FONT.toInt()
    val max = AppPreferences.MAX_FONT.toInt()
    val sizes = (min..max).toList()
    val current = size.roundToInt().coerceIn(min, max)
    val colors = ds()
    Column(Modifier.fillMaxWidth().padding(vertical = DsSpace.s)) {
        Text(stringResource(R.string.settings_font_title), style = DsTypography.bodyStrong, color = colors.text)
        Spacer(Modifier.height(DsSpace.xxs))
        Text(
            stringResource(R.string.settings_font_summary),
            style = DsTypography.caption,
            color = colors.textSoft,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(DsSpace.s))
        // A track divides its width by the option count, so 14 sizes in one row would be 24dp of
        // text each. Two rows of seven keep every option readable and still show the whole range
        // at once, which is the thing the stepper could not do.
        sizes.chunked(7).forEach { row ->
            // `NeoSegmented` clamps a negative index up to 0 so its thumb has somewhere to sit,
            // which made the row that does NOT hold the current size light up its first option.
            // Only the row that holds the size gets a track; the other row is a plain list of
            // choices, so nothing on screen claims a selection it does not have.
            val local = row.indexOf(current)
            if (local >= 0) {
                NeoSegmented(
                    options = row.map { "$it" },
                    selectedIndex = local,
                    onSelect = { i -> row.getOrNull(i)?.let { onFontSize(it.toFloat()) } },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                ChosenRow(options = row, onSelect = { it -> onFontSize(it.toFloat()) })
            }
            Spacer(Modifier.height(DsSpace.xs))
        }
    }
}

/**
 * A second row of choices under a segmented track, with no selection of its own.
 *
 * It shares the track's metrics — same height, same inset well, same 4dp thumb footprint — so the
 * two rows read as one control split in two, but it draws no thumb, because the selection it would
 * show lives in the other row.
 */
@Composable
private fun ChosenRow(options: List<Int>, onSelect: (Int) -> Unit) {
    val colors = ds()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .neoInset(DsRadius.control, DsElev.inset, colors.well, colors)
            .clip(RoundedCornerShape(DsRadius.control)),
    ) {
        options.forEach { size ->
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(DsRadius.control - 3.dp))
                    .clickable(role = Role.Tab) { onSelect(size) },
                contentAlignment = Alignment.Center,
            ) {
                Text("$size", style = DsTypography.mono, color = colors.textSoft, maxLines = 1)
            }
        }
    }
}

/**
 * Destructive *entry*, not a destructive button: the row opens a confirmation dialog, so it uses
 * the same grammar as other rows (danger-tinted label + warning glyph) instead of a red slab that
 * would out-shout every real action on the page.
 */
@Composable
private fun DangerRow(title: String, subtitle: String, action: String, onClick: () -> Unit) {
    val colors = ds()
    // Press feedback is the chassis sinking into a wash (same pattern as the structure pane row),
    // never a Material ripple: a ripple is a second press language on the matte surface.
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressWash by animateColorAsState(
        targetValue = if (pressed) colors.well else Color.Transparent,
        animationSpec = tween(motionMillis(DsMotion.press)),
        label = "danger-row-press",
    )
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(DsRadius.control))
            .background(pressWash)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClickLabel = action,
                onClick = onClick,
            )
            .heightIn(min = 48.dp)
            .padding(vertical = DsSpace.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NeoIcon(
            NeoGlyph.Warning,
            modifier = Modifier.size(18.dp),
            tint = colors.danger,
            contentDescription = null,
        )
        Spacer(Modifier.width(DsSpace.s))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(DsSpace.xxs)) {
            Text(title, style = DsTypography.bodyStrong, color = colors.danger, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                subtitle,
                style = DsTypography.caption,
                color = colors.textSoft,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(DsSpace.s))
        RowChevron()
    }
}

/** Drill-in affordance: the row opens a dialog, so it points forward, not down (expand). */
@Composable
private fun RowChevron() {
    NeoIcon(
        NeoGlyph.ChevronRight,
        modifier = Modifier.size(18.dp),
        tint = ds().textSoft,
        contentDescription = null,
    )
}

/**
 * The whole update flow on one panel.
 *
 * The left medallion carries the state at a glance (idle, checking, available, current, failed),
 * the body says what can happen next, and the controls stay in one stable column so a check never
 * rearranges the page under the reader's finger.
 */
@Composable
private fun UpdatePanel(
    update: UpdateUi,
    onCheck: () -> Unit,
    onInstall: () -> Unit,
    onPermission: () -> Unit,
    onDismiss: () -> Unit = {},
) {
    val colors = ds()
    val newer = update.result as? UpdateChecker.Result.Newer
    val current = update.result as? UpdateChecker.Result.Current
    val failed = update.result as? UpdateChecker.Result.Failed
    val downloading = update.downloading
    val busy = update.checking || downloading || update.installing
    val hasError = update.error != null || failed != null
    val available = newer != null || update.readyVersion != null
    val notes = newer?.release?.notes.orEmpty()
        .lineSequence()
        .map(String::trim)
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .take(4)
        .joinToString(" ")

    val icon = when {
        hasError -> NeoGlyph.AlertTriangle
        update.needsPermission -> NeoGlyph.Warning
        newer != null && update.readyVersion == null -> NeoGlyph.ArrowDownToLine
        update.readyVersion != null -> NeoGlyph.CheckCircle
        current != null -> NeoGlyph.CheckCircle
        else -> NeoGlyph.Refresh
    }
    val iconColor = when {
        hasError -> colors.danger
        update.needsPermission -> colors.warn
        available -> colors.accent
        current != null -> colors.ok
        else -> colors.textSoft
    }
    val title = when {
        update.readyVersion != null -> stringResource(R.string.settings_update_ready, update.readyVersion)
        newer != null -> stringResource(R.string.settings_update_available, newer.release.version)
        else -> stringResource(R.string.settings_update_title)
    }
    val detail: String? = when {
        update.error != null -> update.error
        update.installing -> stringResource(R.string.settings_update_installing)
        downloading -> stringResource(R.string.settings_update_downloading, update.progress)
        update.needsPermission -> stringResource(R.string.settings_update_permission)
        update.readyVersion != null -> stringResource(R.string.settings_update_ready, update.readyVersion)
        newer != null -> stringResource(R.string.settings_update_summary)
        current != null -> stringResource(R.string.settings_update_current, current.version)
        failed != null -> failureText(failed.reason)
        update.checking -> stringResource(R.string.settings_update_checking)
        else -> stringResource(R.string.settings_update_summary)
    }
    val detailColor = when {
        hasError -> colors.danger
        update.needsPermission -> colors.warn
        else -> colors.textSoft
    }

    Column(Modifier.fillMaxWidth().padding(vertical = DsSpace.m)) {
        Row(verticalAlignment = Alignment.Top) {
            NeoWell(
                Modifier.size(44.dp),
                corner = DsRadius.control,
                fill = if (available || update.needsPermission) colors.accentWash else colors.well,
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (update.checking) {
                        NeoSpinner(size = 20.dp, color = iconColor)
                    } else {
                        NeoIcon(icon, modifier = Modifier.size(22.dp), tint = iconColor)
                    }
                }
            }
            Spacer(Modifier.width(DsSpace.m))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(DsSpace.xxs)) {
                Text(
                    title,
                    style = DsTypography.bodyStrong,
                    color = if (available) colors.accent else colors.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (detail != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (downloading) {
                            NeoSpinner(size = 13.dp, color = colors.accent)
                            Spacer(Modifier.width(DsSpace.s))
                        }
                        Text(
                            detail,
                            style = DsTypography.caption,
                            color = detailColor,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (update.result != null || update.error != null || update.readyVersion != null) {
                Spacer(Modifier.width(DsSpace.xs))
                NeoIconButton(
                    glyph = NeoGlyph.Close,
                    onClick = onDismiss,
                    contentDescription = stringResource(R.string.settings_update_dismiss),
                    enabled = !busy,
                )
            }
        }

        if (newer != null && notes.isNotBlank()) {
            Spacer(Modifier.height(DsSpace.m))
            NeoWell(Modifier.fillMaxWidth(), corner = DsRadius.control) {
                Column(
                    Modifier.padding(horizontal = DsSpace.m, vertical = DsSpace.s),
                    verticalArrangement = Arrangement.spacedBy(DsSpace.xxs),
                ) {
                    Text(
                        stringResource(R.string.settings_update_notes),
                        style = DsTypography.micro,
                        color = colors.textFaint,
                    )
                    Text(
                        notes,
                        style = DsTypography.caption,
                        color = colors.textSoft,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (downloading) {
            Spacer(Modifier.height(DsSpace.m))
            val fraction by animateFloatAsState(
                targetValue = update.progress.coerceIn(0, 100) / 100f,
                animationSpec = tween(DsMotion.quick),
                label = "updateProgress",
            )
            NeoWell(
                Modifier.fillMaxWidth().height(DsSpace.s),
                corner = DsRadius.pill,
            ) {
                Box(
                    Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxSize()
                        .background(colors.accent, RoundedCornerShape(DsRadius.pill)),
                )
            }
        }

        Spacer(Modifier.height(DsSpace.m))
        when {
            update.needsPermission -> NeoButton(
                label = stringResource(R.string.settings_update_permission_action),
                onClick = onPermission,
                modifier = Modifier.fillMaxWidth(),
                tone = NeoButtonTone.Primary,
                icon = NeoGlyph.Key,
            )

            update.readyVersion != null -> NeoButton(
                label = stringResource(R.string.settings_update_install),
                onClick = onInstall,
                modifier = Modifier.fillMaxWidth(),
                tone = NeoButtonTone.Primary,
                enabled = !busy,
                icon = NeoGlyph.ArrowDownToLine,
            )

            newer != null -> NeoButton(
                label = stringResource(R.string.settings_update_download),
                onClick = onInstall,
                modifier = Modifier.fillMaxWidth(),
                tone = NeoButtonTone.Primary,
                enabled = !busy,
                icon = NeoGlyph.ArrowDownToLine,
            )

            else -> NeoButton(
                label = stringResource(R.string.settings_update_check),
                onClick = onCheck,
                modifier = Modifier.fillMaxWidth(),
                tone = NeoButtonTone.Quiet,
                enabled = !busy,
                icon = NeoGlyph.Refresh,
            )
        }
    }
}

@Composable
private fun failureText(reason: String): String = when {
    reason.contains("rate limited", ignoreCase = true) ->
        stringResource(R.string.settings_update_failed_rate)

    reason.contains("no release", ignoreCase = true) ->
        stringResource(R.string.settings_update_failed_none)

    reason.startsWith("http", ignoreCase = true) ->
        stringResource(R.string.settings_update_failed_http, reason)

    else -> stringResource(R.string.settings_update_failed_network)
}

/** Language: a preference, but on Android 12 and below it is the system's, so say so. */
@Composable
private fun LanguageRow(language: LanguageMode, onLanguage: (LanguageMode) -> Unit) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        InfoRow(
            title = stringResource(R.string.settings_language_title),
            subtitle = stringResource(R.string.settings_language_legacy),
        )
        return
    }
    OptionRow(
        title = stringResource(R.string.settings_language_title),
        subtitle = stringResource(R.string.settings_language_summary),
        options = listOf(
            stringResource(R.string.settings_language_system),
            stringResource(R.string.settings_language_zh),
            stringResource(R.string.settings_language_en),
        ),
        modes = listOf(LanguageMode.SYSTEM, LanguageMode.ZH, LanguageMode.EN),
        selected = language,
        onSelect = onLanguage,
    )
}

@Composable
private fun ResetFingerprintDialog(onDismiss: () -> Unit, onConfirm: () -> Unit) {
    NeoDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.settings_reset_fp_confirm_title),
        subtitle = stringResource(R.string.settings_reset_fp_confirm_body),
        confirmLabel = stringResource(R.string.settings_reset_fp_action),
        onConfirm = onConfirm,
        dismissLabel = stringResource(R.string.common_cancel),
        destructive = true,
    )
}

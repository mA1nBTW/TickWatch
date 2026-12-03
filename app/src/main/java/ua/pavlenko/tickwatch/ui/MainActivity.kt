package ua.pavlenko.tickwatch.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.InlineSlider
import androidx.wear.compose.material.InlineSliderDefaults
import androidx.wear.compose.material.ListHeader
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.RadioButton
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Switch
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import androidx.wear.compose.material.ToggleChip
import androidx.wear.compose.material.Vignette
import androidx.wear.compose.material.VignettePosition
import ua.pavlenko.tickwatch.R
import ua.pavlenko.tickwatch.audio.TickPreview
import ua.pavlenko.tickwatch.data.Rhythm
import ua.pavlenko.tickwatch.data.TickConfig
import ua.pavlenko.tickwatch.data.TickSettings
import ua.pavlenko.tickwatch.data.TickSound
import ua.pavlenko.tickwatch.service.TickController
import ua.pavlenko.tickwatch.service.TickLog
import ua.pavlenko.tickwatch.service.TickReason
import ua.pavlenko.tickwatch.service.TickState
import ua.pavlenko.tickwatch.service.TickStatus
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {

    private lateinit var settings: TickSettings
    private val tickState = mutableStateOf(TickStatus.current)
    private val log = mutableStateOf(TickLog.snapshot())
    private val batteryUnrestricted = mutableStateOf(true)
    private val batteryHelp = mutableStateOf(false)
    private val statusListener: (TickState) -> Unit = { tickState.value = it }
    private val logListener: (List<String>) -> Unit = { log.value = it }

    private var batteryRequested = false
    private var pausedSinceRequest = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = TickSettings(this)
        TickController.syncState(this)
        setContent {
            MaterialTheme(colors = TickColors) {
                SettingsScreen(
                    settings = settings,
                    state = tickState.value,
                    log = log.value,
                    batteryOk = batteryUnrestricted.value,
                    batteryHelp = batteryHelp.value,
                    onFixBattery = ::requestBatteryExemption,
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        TickStatus.addListener(statusListener)
        TickLog.addListener(logListener)
        tickState.value = TickStatus.current
        log.value = TickLog.snapshot()
    }

    override fun onResume() {
        super.onResume()
        batteryUnrestricted.value = isBatteryUnrestricted()
        if (batteryRequested && !batteryUnrestricted.value) batteryHelp.value = true
        batteryRequested = false
    }

    override fun onPause() {
        pausedSinceRequest = true
        super.onPause()
    }

    override fun onStop() {
        TickStatus.removeListener(statusListener)
        TickLog.removeListener(logListener)
        TickPreview.stop()
        super.onStop()
    }

    private fun isBatteryUnrestricted(): Boolean =
        getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName) ?: true

    /**
     * Many watches (including Galaxy Watch) do not implement the system dialog for this
     * request: the intent either resolves to nothing or silently does nothing. We detect
     * both cases and show an explanation instead of leaving the user with a dead button.
     */
    private fun requestBatteryExemption() {
        if (isBatteryUnrestricted()) {
            batteryUnrestricted.value = true
            Toast.makeText(this, R.string.battery_already_ok, Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
        if (intent.resolveActivity(packageManager) == null) {
            batteryHelp.value = true
            return
        }
        try {
            batteryRequested = true
            pausedSinceRequest = false
            startActivity(intent)
            // If no screen appeared within 1.5 s, the watch ignored the request
            window.decorView.postDelayed({
                if (!pausedSinceRequest && !isBatteryUnrestricted()) batteryHelp.value = true
            }, 1500)
        } catch (e: Exception) {
            batteryRequested = false
            batteryHelp.value = true
        }
    }
}

@Composable
private fun SettingsScreen(
    settings: TickSettings,
    state: TickState,
    log: List<String>,
    batteryOk: Boolean,
    batteryHelp: Boolean,
    onFixBattery: () -> Unit,
) {
    val context = LocalContext.current
    var config by remember { mutableStateOf(settings.config()) }
    var showLog by remember { mutableStateOf(false) }
    var afterScreen by remember { mutableStateOf(settings.afterScreenOffS) }
    var guardPct by remember { mutableStateOf(settings.batteryGuardPct) }
    var guardSaver by remember { mutableStateOf(settings.batteryGuardSaver) }

    // Optimistic switch value while the service is starting/stopping
    var pendingOn by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(state) { pendingOn = null }
    // The service may also run for the stopwatch alone, so ticking is on only if enabled
    val isOn = pendingOn ?: (state.serviceRunning && settings.enabled)

    // If ticking is already audible, changes are heard live; otherwise play a short preview
    fun preview(c: TickConfig) {
        val audible = state.reason == TickReason.PLAYING || state.reason == TickReason.STOPWATCH ||
            state.reason == TickReason.TIMER || state.reason == TickReason.TIMER_RINGING
        if (!(state.serviceRunning && audible)) TickPreview.play(context, c)
    }

    val statusText = when {
        !isOn -> stringResource(R.string.status_tap_to_enable)
        !state.serviceRunning -> stringResource(R.string.status_starting)
        state.reason == TickReason.PLAYING || state.reason == TickReason.SCREEN_OFF ||
            state.reason == TickReason.STOPWATCH || state.reason == TickReason.TIMER ||
            state.reason == TickReason.TIMER_RINGING ->
            stringResource(R.string.status_ticking, stringResource(config.rhythm.title), stringResource(config.sound.title))
        else -> stringResource(state.reason.text)
    }

    val listState = rememberScalingLazyListState()
    Scaffold(
        timeText = { TimeText() },
        vignette = { Vignette(vignettePosition = VignettePosition.TopAndBottom) },
        positionIndicator = { PositionIndicator(scalingLazyListState = listState) },
    ) {
        ScalingLazyColumn(modifier = Modifier.fillMaxSize(), state = listState) {
            item { ListHeader { Text(stringResource(R.string.header_ticking), color = Gold) } }
            item {
                ToggleChip(
                    modifier = Modifier.fillMaxWidth(),
                    checked = isOn,
                    onCheckedChange = { want ->
                        TickPreview.stop()
                        if (TickController.setEnabled(context, want)) {
                            pendingOn = want
                        } else {
                            Toast.makeText(context, R.string.toast_failed, Toast.LENGTH_SHORT).show()
                        }
                    },
                    label = { Text(stringResource(if (isOn) R.string.switch_on else R.string.switch_off)) },
                    secondaryLabel = { Text(statusText, maxLines = 2) },
                    toggleControl = { Switch(checked = isOn) },
                )
            }
            item {
                Chip(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { context.startActivity(Intent(context, StopwatchActivity::class.java)) },
                    label = { Text(stringResource(R.string.stopwatch_title)) },
                    secondaryLabel = { Text(stringResource(R.string.stopwatch_chip_sub), maxLines = 2) },
                    icon = { Icon(painterResource(R.drawable.ic_stopwatch), contentDescription = null) },
                    colors = ChipDefaults.secondaryChipColors(),
                )
            }
            item {
                Chip(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { context.startActivity(Intent(context, TimerActivity::class.java)) },
                    label = { Text(stringResource(R.string.timer_title)) },
                    secondaryLabel = { Text(stringResource(R.string.timer_chip_sub), maxLines = 2) },
                    icon = { Icon(painterResource(R.drawable.ic_timer), contentDescription = null) },
                    colors = ChipDefaults.secondaryChipColors(),
                )
            }

            item { ListHeader { Text(stringResource(R.string.header_rhythm)) } }
            items(Rhythm.entries.size) { i ->
                val r = Rhythm.entries[i]
                ToggleChip(
                    modifier = Modifier.fillMaxWidth(),
                    checked = config.rhythm == r,
                    onCheckedChange = {
                        settings.rhythm = r
                        config = config.copy(rhythm = r)
                        preview(config)
                    },
                    label = { Text(stringResource(r.title)) },
                    secondaryLabel = { Text(stringResource(r.subtitle), maxLines = 2) },
                    toggleControl = { RadioButton(selected = config.rhythm == r) },
                )
            }

            item { ListHeader { Text(stringResource(R.string.header_sound)) } }
            items(TickSound.entries.size) { i ->
                val s = TickSound.entries[i]
                ToggleChip(
                    modifier = Modifier.fillMaxWidth(),
                    checked = config.sound == s,
                    onCheckedChange = {
                        settings.sound = s
                        config = config.copy(sound = s)
                        preview(config)
                    },
                    label = { Text(stringResource(s.title)) },
                    secondaryLabel = { Text(stringResource(s.subtitle), maxLines = 2) },
                    toggleControl = { RadioButton(selected = config.sound == s) },
                )
            }

            item { ListHeader { Text(stringResource(R.string.header_volume, config.volume)) } }
            item {
                InlineSlider(
                    modifier = Modifier.fillMaxWidth(),
                    value = config.volume.toFloat(),
                    onValueChange = { v ->
                        val vol = v.roundToInt()
                        settings.volume = vol
                        config = config.copy(volume = vol)
                        preview(config)
                    },
                    steps = 19,
                    valueRange = 0f..100f,
                    segmented = false,
                    decreaseIcon = { Icon(InlineSliderDefaults.Decrease, contentDescription = stringResource(R.string.cd_quieter)) },
                    increaseIcon = { Icon(InlineSliderDefaults.Increase, contentDescription = stringResource(R.string.cd_louder)) },
                )
            }
            item { Hint(stringResource(R.string.hint_volume)) }

            item { ListHeader { Text(stringResource(R.string.header_options)) } }
            item {
                ToggleChip(
                    modifier = Modifier.fillMaxWidth(),
                    checked = config.syncToSeconds,
                    onCheckedChange = { v ->
                        settings.syncToSeconds = v
                        config = config.copy(syncToSeconds = v)
                    },
                    label = { Text(stringResource(R.string.sync_title)) },
                    secondaryLabel = {
                        Text(stringResource(if (config.syncToSeconds) R.string.sync_on_sub else R.string.sync_off_sub), maxLines = 2)
                    },
                    toggleControl = { Switch(checked = config.syncToSeconds) },
                )
            }

            item { ListHeader { Text(stringResource(R.string.after_screen_header, afterScreenLabel(afterScreen))) } }
            item {
                InlineSlider(
                    modifier = Modifier.fillMaxWidth(),
                    value = afterScreenToPosition(afterScreen).toFloat(),
                    onValueChange = { v ->
                        val secs = afterScreenFromPosition(v.roundToInt())
                        settings.afterScreenOffS = secs
                        afterScreen = secs
                    },
                    steps = AFTER_SCREEN_POSITIONS - 2,
                    valueRange = 0f..(AFTER_SCREEN_POSITIONS - 1).toFloat(),
                    segmented = false,
                    decreaseIcon = { Icon(InlineSliderDefaults.Decrease, contentDescription = stringResource(R.string.cd_shorter)) },
                    increaseIcon = { Icon(InlineSliderDefaults.Increase, contentDescription = stringResource(R.string.cd_longer)) },
                )
            }
            item { Hint(stringResource(R.string.after_screen_hint)) }

            item { ListHeader { Text(stringResource(R.string.guard_header, guardLabel(guardPct))) } }
            item {
                InlineSlider(
                    modifier = Modifier.fillMaxWidth(),
                    value = TickSettings.GUARD_STEPS.indexOf(guardPct).coerceAtLeast(0).toFloat(),
                    onValueChange = { v ->
                        val pct = TickSettings.GUARD_STEPS[v.roundToInt().coerceIn(0, TickSettings.GUARD_STEPS.lastIndex)]
                        settings.batteryGuardPct = pct
                        guardPct = pct
                    },
                    steps = TickSettings.GUARD_STEPS.size - 2,
                    valueRange = 0f..TickSettings.GUARD_STEPS.lastIndex.toFloat(),
                    segmented = true,
                    decreaseIcon = { Icon(InlineSliderDefaults.Decrease, contentDescription = stringResource(R.string.cd_lower)) },
                    increaseIcon = { Icon(InlineSliderDefaults.Increase, contentDescription = stringResource(R.string.cd_higher)) },
                )
            }
            item {
                ToggleChip(
                    modifier = Modifier.fillMaxWidth(),
                    checked = guardSaver,
                    onCheckedChange = { v ->
                        settings.batteryGuardSaver = v
                        guardSaver = v
                    },
                    label = { Text(stringResource(R.string.guard_saver_title)) },
                    secondaryLabel = { Text(stringResource(R.string.guard_saver_sub), maxLines = 2) },
                    toggleControl = { Switch(checked = guardSaver) },
                )
            }
            item { Hint(stringResource(R.string.guard_hint)) }

            // The offset only matters when beats are aligned with the second hand
            if (config.syncToSeconds) {
                item { ListHeader { Text(stringResource(R.string.header_offset, signed(config.offsetMs))) } }
                item {
                    InlineSlider(
                        modifier = Modifier.fillMaxWidth(),
                        value = config.offsetMs.toFloat(),
                        onValueChange = { v ->
                            val off = v.roundToInt()
                            settings.offsetMs = off
                            config = config.copy(offsetMs = off)
                        },
                        steps = 29,
                        valueRange = -TickSettings.MAX_OFFSET_MS.toFloat()..TickSettings.MAX_OFFSET_MS.toFloat(),
                        segmented = false,
                        decreaseIcon = { Icon(InlineSliderDefaults.Decrease, contentDescription = stringResource(R.string.cd_earlier)) },
                        increaseIcon = { Icon(InlineSliderDefaults.Increase, contentDescription = stringResource(R.string.cd_later)) },
                    )
                }
                item { Hint(stringResource(R.string.hint_offset)) }
            }

            item { ListHeader { Text(stringResource(R.string.header_battery)) } }
            item {
                Chip(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onFixBattery,
                    label = { Text(stringResource(if (batteryOk) R.string.battery_ok else R.string.battery_fix)) },
                    secondaryLabel = {
                        Text(stringResource(if (batteryOk) R.string.battery_ok_sub else R.string.battery_fix_sub), maxLines = 2)
                    },
                    colors = ChipDefaults.secondaryChipColors(),
                )
            }
            if (batteryHelp && !batteryOk) {
                item { Hint(stringResource(R.string.battery_unsupported, context.packageName)) }
            }
            item { Hint(stringResource(R.string.hint_behaviour)) }

            item { ListHeader { Text(stringResource(R.string.header_diagnostics)) } }
            item {
                Chip(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { showLog = !showLog },
                    label = { Text(stringResource(R.string.diag_log)) },
                    secondaryLabel = { Text(stringResource(R.string.diag_log_sub), maxLines = 2) },
                    colors = ChipDefaults.secondaryChipColors(),
                )
            }
            if (showLog) {
                if (log.isEmpty()) {
                    item { Hint(stringResource(R.string.diag_empty)) }
                } else {
                    items(log.size) { i -> LogLine(log[i]) }
                }
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text = text,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp),
        style = MaterialTheme.typography.caption3,
        color = MaterialTheme.colors.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun LogLine(text: String) {
    Text(
        text = text,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 1.dp),
        style = MaterialTheme.typography.caption3,
        color = MaterialTheme.colors.onSurfaceVariant,
    )
}

private fun signed(v: Int): String = if (v > 0) "+$v" else "$v"

/** Slider positions: 0, 5, 10 ... 60 s, then "always". */
private const val AFTER_SCREEN_POSITIONS = TickSettings.MAX_AFTER_SCREEN_S / TickSettings.AFTER_SCREEN_STEP_S + 2

private fun afterScreenToPosition(secs: Int): Int =
    if (secs == TickSettings.ALWAYS) AFTER_SCREEN_POSITIONS - 1 else secs / TickSettings.AFTER_SCREEN_STEP_S

private fun afterScreenFromPosition(pos: Int): Int =
    if (pos >= AFTER_SCREEN_POSITIONS - 1) TickSettings.ALWAYS else pos.coerceAtLeast(0) * TickSettings.AFTER_SCREEN_STEP_S

@Composable
private fun guardLabel(pct: Int): String =
    if (pct <= 0) stringResource(R.string.guard_off) else stringResource(R.string.guard_pct, pct)

@Composable
private fun afterScreenLabel(secs: Int): String = when (secs) {
    TickSettings.ALWAYS -> stringResource(R.string.after_screen_always)
    0 -> stringResource(R.string.after_screen_none)
    else -> stringResource(R.string.after_screen_seconds, secs)
}

package ua.pavlenko.tickwatch.ui

import android.content.ActivityNotFoundException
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.Colors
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
import ua.pavlenko.tickwatch.service.TickReason
import ua.pavlenko.tickwatch.service.TickState
import ua.pavlenko.tickwatch.service.TickStatus
import kotlin.math.roundToInt

private val Gold = Color(0xFFE8C36A)
private val TickColors = Colors(
    primary = Gold,
    primaryVariant = Color(0xFFB8963F),
    secondary = Gold,
    onPrimary = Color(0xFF1A1A1A),
    onSecondary = Color(0xFF1A1A1A),
)

class MainActivity : ComponentActivity() {

    private lateinit var settings: TickSettings
    private val tickState = mutableStateOf(TickStatus.current)
    private val batteryUnrestricted = mutableStateOf(true)
    private val statusListener: (TickState) -> Unit = { tickState.value = it }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = TickSettings(this)
        TickController.syncState(this)
        setContent {
            MaterialTheme(colors = TickColors) {
                SettingsScreen(
                    settings = settings,
                    state = tickState.value,
                    batteryOk = batteryUnrestricted.value,
                    onFixBattery = ::requestBatteryExemption,
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        TickStatus.addListener(statusListener)
        tickState.value = TickStatus.current
    }

    override fun onResume() {
        super.onResume()
        batteryUnrestricted.value =
            getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName) ?: true
    }

    override fun onStop() {
        TickStatus.removeListener(statusListener)
        TickPreview.stop()
        super.onStop()
    }

    private fun requestBatteryExemption() {
        if (batteryUnrestricted.value) {
            Toast.makeText(this, R.string.battery_already_ok, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            )
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, R.string.battery_use_adb, Toast.LENGTH_LONG).show()
        }
    }
}

@Composable
private fun SettingsScreen(
    settings: TickSettings,
    state: TickState,
    batteryOk: Boolean,
    onFixBattery: () -> Unit,
) {
    val context = LocalContext.current
    var config by remember { mutableStateOf(settings.config()) }

    // Оптимистичное значение переключателя, пока сервис стартует/останавливается
    var pendingOn by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(state) { pendingOn = null }
    val isOn = pendingOn ?: state.serviceRunning

    // Если тиканье уже звучит - изменения слышны сразу, иначе даём прослушать
    fun preview(c: TickConfig) {
        if (!(isOn && state.reason == TickReason.PLAYING)) TickPreview.play(context, c)
    }

    val statusText = when {
        !isOn -> "Нажми, чтобы включить"
        !state.serviceRunning -> "Запускается…"
        state.reason == TickReason.PLAYING || state.reason == TickReason.SCREEN_OFF ->
            "Тикает · ${config.rhythm.short} · ${config.sound.title}"
        else -> state.reason.text
    }

    val listState = rememberScalingLazyListState()
    Scaffold(
        timeText = { TimeText() },
        vignette = { Vignette(vignettePosition = VignettePosition.TopAndBottom) },
        positionIndicator = { PositionIndicator(scalingLazyListState = listState) },
    ) {
        ScalingLazyColumn(modifier = Modifier.fillMaxSize(), state = listState) {
            item { ListHeader { Text("Тиканье", color = Gold) } }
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
                    label = { Text(if (isOn) "Включено" else "Выключено") },
                    secondaryLabel = { Text(statusText, maxLines = 2) },
                    toggleControl = { Switch(checked = isOn) },
                )
            }

            item { ListHeader { Text("Ритм") } }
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
                    label = { Text(r.title) },
                    secondaryLabel = { Text(r.subtitle, maxLines = 2) },
                    toggleControl = { RadioButton(selected = config.rhythm == r) },
                )
            }

            item { ListHeader { Text("Звук") } }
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
                    label = { Text(s.title) },
                    secondaryLabel = { Text(s.subtitle, maxLines = 2) },
                    toggleControl = { RadioButton(selected = config.sound == s) },
                )
            }

            item { ListHeader { Text("Громкость: ${config.volume}%") } }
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
                    decreaseIcon = { Icon(InlineSliderDefaults.Decrease, contentDescription = "Тише") },
                    increaseIcon = { Icon(InlineSliderDefaults.Increase, contentDescription = "Громче") },
                )
            }
            item { Hint("Общая громкость - ползунок «Медиа» в настройках звука часов") }

            item { ListHeader { Text("Сдвиг: ${signed(config.offsetMs)} мс") } }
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
                    decreaseIcon = { Icon(InlineSliderDefaults.Decrease, contentDescription = "Раньше") },
                    increaseIcon = { Icon(InlineSliderDefaults.Increase, contentDescription = "Позже") },
                )
            }
            item { Hint("Звук опережает секундную стрелку - сдвигай в плюс, отстаёт - в минус") }

            item { ListHeader { Text("Батарея") } }
            item {
                Chip(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onFixBattery,
                    label = { Text(if (batteryOk) "Без ограничений" else "Снять ограничения") },
                    secondaryLabel = {
                        Text(if (batteryOk) "Система не усыпит тиканье" else "Чтобы система не усыпляла тиканье", maxLines = 2)
                    },
                    colors = if (batteryOk) ChipDefaults.secondaryChipColors() else ChipDefaults.primaryChipColors(),
                )
            }
            item { Hint("Тикает только при включённом экране. В режиме AOD, «Не беспокоить», «Сон», «Театр», «Без звука» и во время звонка - молчит.") }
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

private fun signed(v: Int): String = if (v > 0) "+$v" else "$v"

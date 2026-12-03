package ua.pavlenko.tickwatch.ui

import android.content.SharedPreferences
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Picker
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import androidx.wear.compose.material.rememberPickerState
import ua.pavlenko.tickwatch.R
import ua.pavlenko.tickwatch.audio.TimerGrid
import ua.pavlenko.tickwatch.data.TickSettings
import ua.pavlenko.tickwatch.data.TimerState
import ua.pavlenko.tickwatch.data.TimerStore
import ua.pavlenko.tickwatch.service.TickController
import java.util.Locale

/**
 * Full-screen countdown timer: pick minutes and seconds, start; while it runs - the time
 * left, a ring that empties towards zero and the current beat rate; at zero - Stop.
 * The state lives in TimerStore, so the tile and this screen always agree.
 */
class TimerActivity : ComponentActivity() {

    private lateinit var store: TimerStore
    private lateinit var settings: TickSettings
    private val state = mutableStateOf(TimerState())

    // SharedPreferences holds listeners weakly - keep a strong reference in a field
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in TimerStore.KEYS) state.value = store.state()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = TimerStore(this)
        settings = TickSettings(this)
        TickController.syncState(this)
        state.value = store.state()
        setContent {
            MaterialTheme(colors = TickColors) {
                TimerScreen(
                    tm = state.value,
                    onStart = { durationNs ->
                        TickController.timerSetDuration(this, durationNs)
                        state.value = TickController.timerMain(this)
                    },
                    onMain = { state.value = TickController.timerMain(this) },
                    onStop = { state.value = TickController.timerStop(this) },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        settings.prefs.registerOnSharedPreferenceChangeListener(prefListener)
        state.value = store.state()
    }

    override fun onStop() {
        settings.prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        super.onStop()
    }
}

private val Dim = Color(0xFFB0B0B0)
private val Track = Color(0x33FFFFFF)
private const val SEC = 1_000_000_000L

@Composable
private fun TimerScreen(
    tm: TimerState,
    onStart: (Long) -> Unit,
    onMain: () -> Unit,
    onStop: () -> Unit,
) {
    var nowNs by remember { mutableLongStateOf(SystemClock.elapsedRealtimeNanos()) }
    LaunchedEffect(tm) {
        nowNs = SystemClock.elapsedRealtimeNanos()
        while (tm.running) {
            withFrameNanos { nowNs = SystemClock.elapsedRealtimeNanos() }
        }
    }
    Scaffold(timeText = { TimeText() }) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            when (val stage = tm.stage(nowNs)) {
                TimerState.Stage.IDLE, TimerState.Stage.EXPIRED -> Setup(tm.durationNs, onStart)
                TimerState.Stage.RINGING -> Ringing(onStop)
                TimerState.Stage.RUNNING, TimerState.Stage.PAUSED ->
                    Countdown(tm, nowNs, stage == TimerState.Stage.RUNNING, onMain, onStop)
            }
        }
    }
}

@Composable
private fun Setup(durationNs: Long, onStart: (Long) -> Unit) {
    val totalS = (durationNs / SEC).toInt()
    val minutes = rememberPickerState(initialNumberOfOptions = 100, initiallySelectedOption = totalS / 60)
    val seconds = rememberPickerState(initialNumberOfOptions = 60, initiallySelectedOption = totalS % 60)
    val digits = TextStyle(fontFeatureSettings = "tnum")
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(modifier = Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Picker(
                state = minutes,
                contentDescription = stringResource(R.string.timer_cd_minutes),
                modifier = Modifier.size(width = 64.dp, height = 96.dp),
            ) { m ->
                Text("%02d".format(Locale.ROOT, m), style = digits, fontSize = 34.sp, fontWeight = FontWeight.Medium)
            }
            Text(":", fontSize = 34.sp, modifier = Modifier.padding(horizontal = 2.dp))
            Picker(
                state = seconds,
                contentDescription = stringResource(R.string.timer_cd_seconds),
                modifier = Modifier.size(width = 64.dp, height = 96.dp),
            ) { s ->
                Text("%02d".format(Locale.ROOT, s), style = digits, fontSize = 34.sp, fontWeight = FontWeight.Medium)
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Button(
            onClick = {
                val ns = (minutes.selectedOption * 60L + seconds.selectedOption) * SEC
                onStart(ns.coerceAtLeast(TimerState.MIN_DURATION_NS))
            },
            colors = ButtonDefaults.primaryButtonColors(),
        ) {
            Icon(painter = painterResource(R.drawable.ic_play), contentDescription = stringResource(R.string.timer_start))
        }
    }
}

@Composable
private fun Countdown(tm: TimerState, nowNs: Long, running: Boolean, onMain: () -> Unit, onStop: () -> Unit) {
    val remaining = tm.remainingNs(nowNs)
    val shownS = (remaining + SEC - 1) / SEC // whole seconds, counted up like any countdown
    val digits = TextStyle(fontFeatureSettings = "tnum")
    val tempo = remember(tm.durationNs) { TimerGrid(tm.durationNs) }.tempoAt(tm.elapsedNs(nowNs))
    Box(modifier = Modifier.fillMaxSize()) {
        RemainingRing(
            fraction = if (tm.durationNs > 0) remaining.toFloat() / tm.durationNs else 0f,
            modifier = Modifier.fillMaxSize().padding(3.dp),
        )
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "%d:%02d".format(Locale.ROOT, shownS / 60, shownS % 60),
                style = digits,
                fontSize = 44.sp,
                fontWeight = FontWeight.Medium,
                color = if (running) Color.White else Dim,
            )
            Text(
                text = if (running) {
                    stringResource(R.string.timer_tempo, String.format(Locale.ROOT, "%.1f", tempo))
                } else {
                    stringResource(R.string.timer_hint_paused)
                },
                fontSize = 12.sp,
                color = Dim,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Button(onClick = onMain, colors = ButtonDefaults.primaryButtonColors()) {
                    Icon(
                        painter = painterResource(if (running) R.drawable.ic_pause else R.drawable.ic_play),
                        contentDescription = stringResource(if (running) R.string.timer_pause else R.string.timer_resume),
                    )
                }
                Button(onClick = onStop, colors = ButtonDefaults.secondaryButtonColors()) {
                    Icon(painter = painterResource(R.drawable.ic_reset), contentDescription = stringResource(R.string.timer_reset))
                }
            }
        }
    }
}

@Composable
private fun Ringing(onStop: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = stringResource(R.string.timer_done),
            fontSize = 30.sp,
            fontWeight = FontWeight.Medium,
            color = Gold,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(14.dp))
        Button(
            onClick = onStop,
            colors = ButtonDefaults.primaryButtonColors(),
            modifier = Modifier.size(ButtonDefaults.LargeButtonSize),
        ) {
            Icon(painter = painterResource(R.drawable.ic_stop), contentDescription = stringResource(R.string.timer_stop))
        }
    }
}

/** Time left as a ring around the screen edge, emptying towards zero. */
@Composable
private fun RemainingRing(fraction: Float, modifier: Modifier) {
    Canvas(modifier = modifier) {
        val stroke = 4.dp.toPx()
        val inset = stroke / 2
        val arc = Size(size.width - stroke, size.height - stroke)
        drawArc(
            color = Track, startAngle = -90f, sweepAngle = 360f, useCenter = false,
            topLeft = Offset(inset, inset), size = arc, style = Stroke(stroke),
        )
        if (fraction > 0f) {
            drawArc(
                color = Gold, startAngle = -90f, sweepAngle = 360f * fraction.coerceIn(0f, 1f), useCenter = false,
                topLeft = Offset(inset, inset), size = arc, style = Stroke(stroke, cap = StrokeCap.Round),
            )
        }
    }
}

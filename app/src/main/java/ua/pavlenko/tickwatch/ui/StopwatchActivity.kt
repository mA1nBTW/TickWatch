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
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import ua.pavlenko.tickwatch.R
import ua.pavlenko.tickwatch.data.StopwatchState
import ua.pavlenko.tickwatch.data.StopwatchStore
import ua.pavlenko.tickwatch.data.TickSettings
import ua.pavlenko.tickwatch.service.TickController
import kotlin.math.cos
import kotlin.math.sin

/**
 * Full-screen stopwatch. The ring fills over each minute; its four dots are the 15-second
 * signals. The state lives in StopwatchStore, so the tile and this screen always agree.
 */
class StopwatchActivity : ComponentActivity() {

    private lateinit var store: StopwatchStore
    private lateinit var settings: TickSettings
    private val state = mutableStateOf(StopwatchState())

    // SharedPreferences holds listeners weakly - keep a strong reference in a field
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in StopwatchStore.KEYS) state.value = store.state()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = StopwatchStore(this)
        settings = TickSettings(this)
        TickController.syncState(this)
        setContent {
            MaterialTheme(colors = TickColors) {
                StopwatchScreen(
                    sw = state.value,
                    onStartPause = { state.value = TickController.stopwatchStartPause(this) },
                    onReset = { state.value = TickController.stopwatchReset(this) },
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
private val Marker = Color(0x88FFFFFF)

@Composable
private fun StopwatchScreen(sw: StopwatchState, onStartPause: () -> Unit, onReset: () -> Unit) {
    var nowNs by remember { mutableLongStateOf(SystemClock.elapsedRealtimeNanos()) }
    LaunchedEffect(sw) {
        nowNs = SystemClock.elapsedRealtimeNanos()
        while (sw.running) {
            withFrameNanos { nowNs = SystemClock.elapsedRealtimeNanos() }
        }
    }
    val elapsed = sw.elapsedNs(nowNs)
    val tenthsTotal = elapsed / 100_000_000L
    val minutes = tenthsTotal / 600
    val seconds = (tenthsTotal / 10) % 60
    val tenths = tenthsTotal % 10
    val inMinute = (elapsed % 60_000_000_000L).toFloat() / 60_000_000_000f
    val digits = TextStyle(fontFeatureSettings = "tnum")

    Scaffold(timeText = { TimeText() }) {
        Box(modifier = Modifier.fillMaxSize()) {
            MinuteRing(
                progress = inMinute,
                active = sw.active,
                modifier = Modifier.fillMaxSize().padding(3.dp),
            )
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = "%d:%02d".format(minutes, seconds),
                        style = digits,
                        fontSize = 44.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (sw.running) Color.White else Dim,
                    )
                    Text(
                        text = ".$tenths",
                        style = digits,
                        fontSize = 22.sp,
                        color = Dim,
                        modifier = Modifier.padding(start = 2.dp, bottom = 7.dp),
                    )
                }
                Text(
                    text = stringResource(
                        when {
                            sw.running -> R.string.stopwatch_hint_running
                            sw.active -> R.string.stopwatch_hint_paused
                            else -> R.string.stopwatch_hint_ready
                        }
                    ),
                    fontSize = 12.sp,
                    color = Dim,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 24.dp),
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Button(
                        onClick = onStartPause,
                        colors = ButtonDefaults.primaryButtonColors(),
                    ) {
                        Icon(
                            painter = painterResource(if (sw.running) R.drawable.ic_pause else R.drawable.ic_play),
                            contentDescription = stringResource(
                                if (sw.running) R.string.stopwatch_pause else R.string.stopwatch_start
                            ),
                        )
                    }
                    Button(
                        onClick = onReset,
                        enabled = sw.active,
                        colors = ButtonDefaults.secondaryButtonColors(),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_reset),
                            contentDescription = stringResource(R.string.stopwatch_reset),
                        )
                    }
                }
            }
        }
    }
}

/** The current minute as a ring around the screen edge, with the four 15-second marks. */
@Composable
private fun MinuteRing(progress: Float, active: Boolean, modifier: Modifier) {
    Canvas(modifier = modifier) {
        val stroke = 4.dp.toPx()
        val inset = stroke / 2
        val arc = Size(size.width - stroke, size.height - stroke)
        drawArc(
            color = Track, startAngle = -90f, sweepAngle = 360f, useCenter = false,
            topLeft = Offset(inset, inset), size = arc, style = Stroke(stroke),
        )
        if (active && progress > 0f) {
            drawArc(
                color = Gold, startAngle = -90f, sweepAngle = 360f * progress, useCenter = false,
                topLeft = Offset(inset, inset), size = arc, style = Stroke(stroke, cap = StrokeCap.Round),
            )
        }
        val r = size.minDimension / 2 - inset
        for (q in 0 until 4) {
            val angle = Math.toRadians(-90.0 + q * 90.0)
            val c = Offset(center.x + r * cos(angle).toFloat(), center.y + r * sin(angle).toFloat())
            val passed = active && (q == 0 || progress >= q / 4f)
            drawCircle(color = if (passed) Gold else Marker, radius = stroke * 1.1f, center = c)
        }
    }
}

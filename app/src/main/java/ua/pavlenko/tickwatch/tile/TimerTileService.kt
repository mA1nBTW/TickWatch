package ua.pavlenko.tickwatch.tile

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DeviceParametersBuilders.DeviceParameters
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.TypeBuilders
import androidx.wear.protolayout.expression.DynamicBuilders.DynamicInstant
import androidx.wear.protolayout.expression.DynamicBuilders.DynamicInt32
import androidx.wear.protolayout.expression.DynamicBuilders.DynamicString
import androidx.wear.protolayout.material.Button
import androidx.wear.protolayout.material.ButtonColors
import androidx.wear.protolayout.material.Text
import androidx.wear.protolayout.material.Typography
import androidx.wear.protolayout.material.layouts.MultiButtonLayout
import androidx.wear.protolayout.material.layouts.PrimaryLayout
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import ua.pavlenko.tickwatch.R
import ua.pavlenko.tickwatch.data.TimerState
import ua.pavlenko.tickwatch.data.TimerStore
import ua.pavlenko.tickwatch.service.TickController
import ua.pavlenko.tickwatch.service.TickService
import ua.pavlenko.tickwatch.ui.TimerActivity
import ua.pavlenko.tickwatch.ui.ToggleActivity
import java.time.Instant

/**
 * Countdown timer tile.
 *  - Idle: the duration, -1 min / Start / +1 min. Tapping the time opens the full screen
 *    (any minutes and seconds).
 *  - Running: the live countdown (counted by the tile renderer itself), Pause, Stop.
 *  - Paused: the remaining time, Resume, Stop.
 *  - Ringing: "Time's up" and one big Stop.
 * Buttons open the invisible ToggleActivity (a foreground service may only be started
 * from the foreground).
 *
 * The live countdown uses dynamic expressions (tile renderer schema 1.2, Wear OS 4+).
 * Older renderers show the static reading from the last update.
 */
@SuppressLint("ProtoLayoutMinSchema")
class TimerTileService : TileService() {

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        TickController.syncState(this)
        val tm = TimerStore(this).state()
        val now = SystemClock.elapsedRealtimeNanos()
        val layout = layout(this, requestParams.deviceConfiguration, tm, tm.stage(now), now)
        val tile = TileBuilders.Tile.Builder()
            .setResourcesVersion(RESOURCES_VERSION)
            .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(layout))
            .build()
        return immediateFuture(tile)
    }

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest,
    ): ListenableFuture<ResourceBuilders.Resources> {
        val b = ResourceBuilders.Resources.Builder().setVersion(RESOURCES_VERSION)
        for ((id, res) in ICONS) {
            b.addIdToImageMapping(
                id,
                ResourceBuilders.ImageResource.Builder()
                    .setAndroidResourceByResId(
                        ResourceBuilders.AndroidImageResourceByResId.Builder().setResourceId(res).build()
                    )
                    .build(),
            )
        }
        return immediateFuture(b.build())
    }

    private fun layout(
        context: Context,
        device: DeviceParameters,
        tm: TimerState,
        stage: TimerState.Stage,
        nowNs: Long,
    ): LayoutElementBuilders.LayoutElement {
        val openFull = clickable(ID_OPEN, launch(context, TimerActivity::class.java.name))
        val buttons = MultiButtonLayout.Builder()
        var bigText = TypeBuilders.StringProp.Builder("").build()
        var textColor = WHITE
        when (stage) {
            TimerState.Stage.IDLE, TimerState.Stage.EXPIRED -> {
                bigText = TypeBuilders.StringProp.Builder(TickService.formatElapsed(tm.durationNs)).build()
                buttons.addButtonContent(
                    iconButton(context, ID_MINUS, ToggleActivity.CMD_TIMER_MINUS, ICON_MINUS, R.string.timer_minus, false)
                )
                buttons.addButtonContent(
                    iconButton(context, ID_MAIN, ToggleActivity.CMD_TIMER, ICON_PLAY, R.string.timer_start, true)
                )
                buttons.addButtonContent(
                    iconButton(context, ID_PLUS, ToggleActivity.CMD_TIMER_PLUS, ICON_PLUS, R.string.timer_plus, false)
                )
            }
            TimerState.Stage.RUNNING, TimerState.Stage.PAUSED -> {
                val running = stage == TimerState.Stage.RUNNING
                bigText = countdownProp(tm, nowNs, running)
                if (!running) textColor = LIGHT
                buttons.addButtonContent(
                    iconButton(
                        context, ID_MAIN, ToggleActivity.CMD_TIMER,
                        if (running) ICON_PAUSE else ICON_PLAY,
                        if (running) R.string.timer_pause else R.string.timer_resume, true,
                    )
                )
                buttons.addButtonContent(
                    iconButton(context, ID_STOP, ToggleActivity.CMD_TIMER_STOP, ICON_RESET, R.string.timer_reset, false)
                )
            }
            TimerState.Stage.RINGING -> {
                bigText = TypeBuilders.StringProp.Builder(context.getString(R.string.timer_done)).build()
                textColor = GOLD
                buttons.addButtonContent(
                    iconButton(context, ID_STOP, ToggleActivity.CMD_TIMER_STOP, ICON_STOP, R.string.timer_stop, true)
                )
            }
        }
        val time = LayoutElementBuilders.Text.Builder()
            .setText(bigText)
            .setLayoutConstraintsForDynamicText(TypeBuilders.StringLayoutConstraint.Builder("00:00").build())
            .setFontStyle(
                LayoutElementBuilders.FontStyle.Builder()
                    .setSize(sp(if (stage == TimerState.Stage.RINGING) 26f else 36f))
                    .setColor(argb(textColor))
                    .build()
            )
            .setModifiers(ModifiersBuilders.Modifiers.Builder().setClickable(openFull).build())
            .build()
        val content = LayoutElementBuilders.Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(time)
            .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(6f)).build())
            .addContent(buttons.build())
            .build()
        return PrimaryLayout.Builder(device)
            .setPrimaryLabelTextContent(
                Text.Builder(context, context.getString(R.string.timer_title))
                    .setTypography(Typography.TYPOGRAPHY_CAPTION1)
                    .setColor(argb(GOLD))
                    .build()
            )
            .setContent(content)
            .build()
    }

    /**
     * "m:ss" left. While running, the renderer counts down to the end instant every
     * second. Tile expressions only have whole seconds, so the end is rounded to the
     * nearest second: the tile is within half a second of the exact reading in the app.
     */
    private fun countdownProp(tm: TimerState, nowNs: Long, running: Boolean): TypeBuilders.StringProp {
        // Count whole seconds up, like any countdown: 0:01 means "less than a second left"
        val static = TickService.formatElapsed(tm.remainingNs(nowNs) + 999_999_999L)
        if (!running) return TypeBuilders.StringProp.Builder(static).build()
        val end = Instant.ofEpochSecond((tm.endWallMs + 500) / 1000)
        val left = DynamicInstant.platformTimeWithSecondsPrecision()
            .durationUntil(DynamicInstant.withSecondsPrecision(end))
        val twoDigits = DynamicInt32.IntFormatter.Builder().setMinIntegerDigits(2).build()
        val text = left.toIntMinutes().format()
            .concat(DynamicString.constant(":"))
            .concat(left.getSecondsPart().format(twoDigits))
        return TypeBuilders.StringProp.Builder(static).setDynamicValue(text).build()
    }

    private fun iconButton(
        context: Context,
        id: String,
        command: String,
        icon: String,
        description: Int,
        primary: Boolean,
    ): Button =
        Button.Builder(context, clickable(id, launch(context, ToggleActivity::class.java.name, command)))
            .setIconContent(icon)
            .setButtonColors(if (primary) ButtonColors(GOLD, DARK) else ButtonColors(GREY, LIGHT))
            .setContentDescription(context.getString(description))
            .build()

    private fun clickable(id: String, action: ActionBuilders.LaunchAction): ModifiersBuilders.Clickable =
        ModifiersBuilders.Clickable.Builder().setId(id).setOnClick(action).build()

    private fun launch(context: Context, className: String, command: String? = null): ActionBuilders.LaunchAction {
        val activity = ActionBuilders.AndroidActivity.Builder()
            .setPackageName(context.packageName)
            .setClassName(className)
        if (command != null) {
            activity.addKeyToExtraMapping(
                ToggleActivity.EXTRA_COMMAND,
                ActionBuilders.AndroidStringExtra.Builder().setValue(command).build(),
            )
        }
        return ActionBuilders.LaunchAction.Builder().setAndroidActivity(activity.build()).build()
    }

    companion object {
        private const val RESOURCES_VERSION = "1"
        private const val ID_OPEN = "tm_open"
        private const val ID_MAIN = "tm_main"
        private const val ID_STOP = "tm_stop"
        private const val ID_MINUS = "tm_minus"
        private const val ID_PLUS = "tm_plus"
        private const val ICON_PLAY = "ic_play"
        private const val ICON_PAUSE = "ic_pause"
        private const val ICON_RESET = "ic_reset"
        private const val ICON_STOP = "ic_stop"
        private const val ICON_MINUS = "ic_minus"
        private const val ICON_PLUS = "ic_plus"
        private val ICONS = mapOf(
            ICON_PLAY to R.drawable.ic_play,
            ICON_PAUSE to R.drawable.ic_pause,
            ICON_RESET to R.drawable.ic_reset,
            ICON_STOP to R.drawable.ic_stop,
            ICON_MINUS to R.drawable.ic_minus,
            ICON_PLUS to R.drawable.ic_plus,
        )
        private const val GOLD = 0xFFE8C36A.toInt()
        private const val DARK = 0xFF1A1A1A.toInt()
        private const val GREY = 0xFF303030.toInt()
        private const val LIGHT = 0xFFD0D0D0.toInt()
        private const val WHITE = 0xFFFFFFFF.toInt()

        /** Signature of what the tile shows: re-render only when it changes. */
        fun signature(context: Context): String {
            val tm = TimerStore(context).state()
            val stage = tm.stage(SystemClock.elapsedRealtimeNanos())
            return "$stage|${tm.durationNs}|${tm.zeroWallMs}|${tm.pausedNs}"
        }

        fun requestUpdate(context: Context) {
            TileService.getUpdater(context).requestUpdate(TimerTileService::class.java)
        }
    }
}

private fun <T> immediateFuture(value: T): ListenableFuture<T> =
    CallbackToFutureAdapter.getFuture { completer ->
        completer.set(value)
        "immediate"
    }

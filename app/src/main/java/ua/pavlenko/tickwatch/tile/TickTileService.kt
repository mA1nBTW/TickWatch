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
import androidx.wear.protolayout.material.CompactChip
import androidx.wear.protolayout.material.Text
import androidx.wear.protolayout.material.Typography
import androidx.wear.protolayout.material.layouts.MultiButtonLayout
import androidx.wear.protolayout.material.layouts.PrimaryLayout
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import ua.pavlenko.tickwatch.R
import ua.pavlenko.tickwatch.data.StopwatchState
import ua.pavlenko.tickwatch.data.StopwatchStore
import ua.pavlenko.tickwatch.data.TickSettings
import ua.pavlenko.tickwatch.service.TickController
import ua.pavlenko.tickwatch.service.TickReason
import ua.pavlenko.tickwatch.service.TickService
import ua.pavlenko.tickwatch.service.TickStatus
import ua.pavlenko.tickwatch.ui.MainActivity
import ua.pavlenko.tickwatch.ui.StopwatchActivity
import ua.pavlenko.tickwatch.ui.ToggleActivity
import java.time.Instant

/**
 * Tile.
 *  - Normal: ticking ON/OFF and a stopwatch button, the current mode, a "Settings" chip.
 *  - Stopwatch active: the running time (counted by the tile renderer itself, so it
 *    stays live without waking the app), Start/Pause and Reset. Tapping the time opens
 *    the full-screen stopwatch.
 * Buttons open the invisible ToggleActivity (see its comment).
 *
 * The live time uses dynamic expressions (tile renderer schema 1.2, Wear OS 4+). Older
 * renderers ignore the dynamic value and show the static reading from the last update.
 */
@SuppressLint("ProtoLayoutMinSchema")
class TickTileService : TileService() {

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        TickController.syncState(this)
        val sw = StopwatchStore(this).state()
        val device = requestParams.deviceConfiguration
        val layout = if (sw.active) stopwatchLayout(this, device, sw) else tickingLayout(this, device)
        val tile = TileBuilders.Tile.Builder()
            .setResourcesVersion(RESOURCES_VERSION)
            .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(layout))
            .build()
        return immediate(tile)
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
        return immediate(b.build())
    }

    private fun tickingLayout(context: Context, device: DeviceParameters): LayoutElementBuilders.LayoutElement {
        val on = TickController.isOn(context)
        val cfg = TickSettings(context).config()
        val reason = TickStatus.current.reason

        val subtitle = when {
            !on -> context.getString(TickReason.OFF.text)
            reason.isPause -> context.getString(reason.text)
            else -> "${context.getString(cfg.rhythm.title)} · ${context.getString(cfg.sound.title)}"
        }

        val toggle = Button.Builder(context, clickable(ID_TOGGLE, launch(context, ToggleActivity::class.java.name)))
            .setTextContent(context.getString(if (on) R.string.tile_on else R.string.tile_off))
            .setButtonColors(if (on) ButtonColors(GOLD, DARK) else ButtonColors(GREY, LIGHT))
            .setContentDescription(context.getString(if (on) R.string.tile_cd_turn_off else R.string.tile_cd_turn_on))
            .build()
        val stopwatch = iconButton(
            context, ID_SW_START, ToggleActivity.CMD_STOPWATCH, ICON_STOPWATCH,
            context.getString(R.string.tile_cd_stopwatch), primary = false,
        )

        return PrimaryLayout.Builder(device)
            .setPrimaryLabelTextContent(label(context, context.getString(R.string.tile_label)))
            .setContent(
                MultiButtonLayout.Builder()
                    .addButtonContent(toggle)
                    .addButtonContent(stopwatch)
                    .build()
            )
            .setSecondaryLabelTextContent(
                Text.Builder(context, subtitle)
                    .setTypography(Typography.TYPOGRAPHY_CAPTION2)
                    .setColor(argb(LIGHT))
                    .build()
            )
            .setPrimaryChipContent(
                CompactChip.Builder(
                    context, context.getString(R.string.tile_settings),
                    clickable(ID_SETTINGS, launch(context, MainActivity::class.java.name)), device,
                ).build()
            )
            .build()
    }

    private fun stopwatchLayout(
        context: Context,
        device: DeviceParameters,
        sw: StopwatchState,
    ): LayoutElementBuilders.LayoutElement {
        val openFull = clickable(ID_SW_OPEN, launch(context, StopwatchActivity::class.java.name))
        val time = LayoutElementBuilders.Text.Builder()
            .setText(timeProp(sw))
            .setLayoutConstraintsForDynamicText(TypeBuilders.StringLayoutConstraint.Builder("000:00").build())
            .setFontStyle(
                LayoutElementBuilders.FontStyle.Builder()
                    .setSize(sp(36f))
                    .setColor(argb(if (sw.running) WHITE else LIGHT))
                    .build()
            )
            .setModifiers(ModifiersBuilders.Modifiers.Builder().setClickable(openFull).build())
            .build()

        val startPause = iconButton(
            context, ID_SW_START, ToggleActivity.CMD_STOPWATCH,
            if (sw.running) ICON_PAUSE else ICON_PLAY,
            context.getString(if (sw.running) R.string.stopwatch_pause else R.string.stopwatch_start),
            primary = true,
        )
        val reset = iconButton(
            context, ID_SW_RESET, ToggleActivity.CMD_STOPWATCH_RESET, ICON_RESET,
            context.getString(R.string.stopwatch_reset), primary = false,
        )

        val content = LayoutElementBuilders.Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(time)
            .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(6f)).build())
            .addContent(
                MultiButtonLayout.Builder()
                    .addButtonContent(startPause)
                    .addButtonContent(reset)
                    .build()
            )
            .build()

        return PrimaryLayout.Builder(device)
            .setPrimaryLabelTextContent(label(context, context.getString(R.string.stopwatch_title)))
            .setContent(content)
            .build()
    }

    /**
     * "m:ss". While running, the renderer counts it from the start instant every second.
     * Tile expressions only have whole seconds, so the start is rounded to the nearest
     * second: the tile is within half a second of the exact reading in the app.
     */
    private fun timeProp(sw: StopwatchState): TypeBuilders.StringProp {
        val nowNs = SystemClock.elapsedRealtimeNanos()
        val static = TickService.formatElapsed(sw.elapsedNs(nowNs))
        if (!sw.running) return TypeBuilders.StringProp.Builder(static).build()
        val zero = Instant.ofEpochSecond((sw.zeroWallMs + 500) / 1000)
        val elapsed = DynamicInstant.withSecondsPrecision(zero)
            .durationUntil(DynamicInstant.platformTimeWithSecondsPrecision())
        val twoDigits = DynamicInt32.IntFormatter.Builder().setMinIntegerDigits(2).build()
        val text = elapsed.toIntMinutes().format()
            .concat(DynamicString.constant(":"))
            .concat(elapsed.getSecondsPart().format(twoDigits))
        return TypeBuilders.StringProp.Builder(static).setDynamicValue(text).build()
    }

    private fun label(context: Context, text: String) =
        Text.Builder(context, text)
            .setTypography(Typography.TYPOGRAPHY_CAPTION1)
            .setColor(argb(GOLD))
            .build()

    private fun iconButton(
        context: Context,
        id: String,
        command: String,
        icon: String,
        description: String,
        primary: Boolean,
    ): Button =
        Button.Builder(context, clickable(id, launch(context, ToggleActivity::class.java.name, command)))
            .setIconContent(icon)
            .setButtonColors(if (primary) ButtonColors(GOLD, DARK) else ButtonColors(GREY, LIGHT))
            .setContentDescription(description)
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
        private const val RESOURCES_VERSION = "2"
        private const val ID_TOGGLE = "toggle"
        private const val ID_SETTINGS = "settings"
        private const val ID_SW_START = "sw_start"
        private const val ID_SW_RESET = "sw_reset"
        private const val ID_SW_OPEN = "sw_open"
        private const val ICON_STOPWATCH = "ic_stopwatch"
        private const val ICON_PLAY = "ic_play"
        private const val ICON_PAUSE = "ic_pause"
        private const val ICON_RESET = "ic_reset"
        private val ICONS = mapOf(
            ICON_STOPWATCH to R.drawable.ic_stopwatch,
            ICON_PLAY to R.drawable.ic_play,
            ICON_PAUSE to R.drawable.ic_pause,
            ICON_RESET to R.drawable.ic_reset,
        )
        private const val GOLD = 0xFFE8C36A.toInt()
        private const val DARK = 0xFF1A1A1A.toInt()
        private const val GREY = 0xFF303030.toInt()
        private const val LIGHT = 0xFFD0D0D0.toInt()
        private const val WHITE = 0xFFFFFFFF.toInt()

        /** Signature of what the tile shows: re-render only when it changes. */
        fun signature(context: Context): String {
            val on = TickController.isOn(context)
            val cfg = TickSettings(context).config()
            val reason = TickStatus.current.reason.takeIf { it.isPause }
            val sw = StopwatchStore(context).state()
            return "$on|${cfg.rhythm}|${cfg.sound}|$reason|${sw.phase}|${sw.zeroWallMs}|${sw.pausedNs}"
        }

        fun requestUpdate(context: Context) {
            TileService.getUpdater(context).requestUpdate(TickTileService::class.java)
        }
    }
}

private fun <T> immediate(value: T): ListenableFuture<T> =
    CallbackToFutureAdapter.getFuture { completer ->
        completer.set(value)
        "immediate"
    }

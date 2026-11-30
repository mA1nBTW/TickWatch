package ua.pavlenko.tickwatch.tile

import android.content.Context
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DeviceParametersBuilders.DeviceParameters
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.material.Button
import androidx.wear.protolayout.material.ButtonColors
import androidx.wear.protolayout.material.ButtonDefaults
import androidx.wear.protolayout.material.CompactChip
import androidx.wear.protolayout.material.Text
import androidx.wear.protolayout.material.Typography
import androidx.wear.protolayout.material.layouts.PrimaryLayout
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import ua.pavlenko.tickwatch.R
import ua.pavlenko.tickwatch.data.TickSettings
import ua.pavlenko.tickwatch.service.TickController
import ua.pavlenko.tickwatch.service.TickReason
import ua.pavlenko.tickwatch.service.TickStatus
import ua.pavlenko.tickwatch.ui.MainActivity
import ua.pavlenko.tickwatch.ui.ToggleActivity

/**
 * Tile: a big ON/OFF button, the current mode and a "Settings" chip.
 * The button opens the invisible ToggleActivity (see its comment).
 */
class TickTileService : TileService() {

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        TickController.syncState(this)
        val layout = buildLayout(this, requestParams.deviceConfiguration)
        val tile = TileBuilders.Tile.Builder()
            .setResourcesVersion(RESOURCES_VERSION)
            .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(layout))
            .build()
        return immediate(tile)
    }

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest,
    ): ListenableFuture<ResourceBuilders.Resources> =
        immediate(ResourceBuilders.Resources.Builder().setVersion(RESOURCES_VERSION).build())

    private fun buildLayout(context: Context, device: DeviceParameters): LayoutElementBuilders.LayoutElement {
        val on = TickController.isOn(context)
        val cfg = TickSettings(context).config()
        val reason = TickStatus.current.reason

        val subtitle = when {
            !on -> context.getString(TickReason.OFF.text)
            reason.isPause -> context.getString(reason.text)
            else -> "${context.getString(cfg.rhythm.title)} · ${context.getString(cfg.sound.title)}"
        }

        val toggle = ModifiersBuilders.Clickable.Builder()
            .setId(ID_TOGGLE)
            .setOnClick(launch(context, ToggleActivity::class.java.name))
            .build()
        val openSettings = ModifiersBuilders.Clickable.Builder()
            .setId(ID_SETTINGS)
            .setOnClick(launch(context, MainActivity::class.java.name))
            .build()

        val button = Button.Builder(context, toggle)
            .setTextContent(context.getString(if (on) R.string.tile_on else R.string.tile_off))
            .setSize(ButtonDefaults.LARGE_SIZE)
            .setButtonColors(
                if (on) ButtonColors(GOLD, DARK) else ButtonColors(GREY, LIGHT)
            )
            .setContentDescription(context.getString(if (on) R.string.tile_cd_turn_off else R.string.tile_cd_turn_on))
            .build()

        return PrimaryLayout.Builder(device)
            .setPrimaryLabelTextContent(
                Text.Builder(context, context.getString(R.string.tile_label))
                    .setTypography(Typography.TYPOGRAPHY_CAPTION1)
                    .setColor(argb(GOLD))
                    .build()
            )
            .setContent(button)
            .setSecondaryLabelTextContent(
                Text.Builder(context, subtitle)
                    .setTypography(Typography.TYPOGRAPHY_CAPTION2)
                    .setColor(argb(LIGHT))
                    .build()
            )
            .setPrimaryChipContent(
                CompactChip.Builder(context, context.getString(R.string.tile_settings), openSettings, device).build()
            )
            .build()
    }

    private fun launch(context: Context, className: String): ActionBuilders.LaunchAction =
        ActionBuilders.LaunchAction.Builder()
            .setAndroidActivity(
                ActionBuilders.AndroidActivity.Builder()
                    .setPackageName(context.packageName)
                    .setClassName(className)
                    .build()
            )
            .build()

    companion object {
        private const val RESOURCES_VERSION = "1"
        private const val ID_TOGGLE = "toggle"
        private const val ID_SETTINGS = "settings"
        private const val GOLD = 0xFFE8C36A.toInt()
        private const val DARK = 0xFF1A1A1A.toInt()
        private const val GREY = 0xFF303030.toInt()
        private const val LIGHT = 0xFFD0D0D0.toInt()

        /** Signature of what the tile shows: re-render only when it changes. */
        fun signature(context: Context): String {
            val on = TickController.isOn(context)
            val cfg = TickSettings(context).config()
            val reason = TickStatus.current.reason.takeIf { it.isPause }
            return "$on|${cfg.rhythm}|${cfg.sound}|$reason"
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

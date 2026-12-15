package dev.quest.assistant

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri

internal object StremioLinks {
    enum class Dispatch { NO_HANDLER, REJECTED, DISPATCHED }

    fun open(context: Context, target: AppTarget, page: StremioPage, query: String? = null): Dispatch =
        launch(context, target, page.uri(query))

    fun openEpisode(context: Context, target: AppTarget, seriesId: String, episode: EpisodeNumber?): Dispatch =
        launch(context, target, StremioEpisodeRules.detailUri(seriesId, episode))

    fun play(context: Context, target: AppTarget, choice: StremioBackground.Choice): Dispatch =
        if (target.packageName == "com.stremio.twod" && choice.uri.startsWith("stremio:///player/"))
            launch(context, target, choice.uri) else Dispatch.REJECTED

    private fun launch(context: Context, target: AppTarget, uri: String?): Dispatch {
        if (target.packageName !in MediaApp.STREMIO.packages || uri == null) return Dispatch.REJECTED
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri))
            .setPackage(target.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            val component = intent.resolveActivity(context.packageManager)
            if (component == null || component.packageName != target.packageName) Dispatch.NO_HANDLER
            else {
                context.startActivity(intent.setComponent(component))
                Dispatch.DISPATCHED
            }
        } catch (_: ActivityNotFoundException) {
            Dispatch.REJECTED
        } catch (_: SecurityException) {
            Dispatch.REJECTED
        }
    }
}

package dev.quest.assistant

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri

internal object StremioLinks {
    enum class Dispatch { NO_HANDLER, REJECTED, DISPATCHED }

    fun open(context: Context, target: AppTarget, page: StremioPage, query: String? = null): Dispatch {
        if (target.packageName !in MediaApp.STREMIO.packages) return Dispatch.REJECTED
        val uri = page.uri(query) ?: return Dispatch.REJECTED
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

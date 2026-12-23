package pl.synchrofazotron.core.play

import android.content.Context
import android.content.Intent
import android.net.Uri

private const val TIDAL_APP = "com.aspiro.tidal"

/**
 * TIDAL on the phone plays only in its own app: others get 30-second previews.
 * So music from a device goes on there, as a link to the same track.
 */
object Tidal {
    fun installed(context: Context): Boolean = home(context) != null

    fun open(context: Context): Boolean = start(context, home(context))

    /** The track, or at least the app. False = nothing opened. */
    fun openTrack(context: Context, id: String): Boolean {
        val track = Intent(Intent.ACTION_VIEW, Uri.parse("https://tidal.com/browse/track/$id"))
            .setPackage(TIDAL_APP).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return start(context, track) || open(context)
    }

    private fun home(context: Context) = context.packageManager.getLaunchIntentForPackage(TIDAL_APP)

    private fun start(context: Context, intent: Intent?) =
        intent != null && runCatching { context.startActivity(intent) }.isSuccess
}

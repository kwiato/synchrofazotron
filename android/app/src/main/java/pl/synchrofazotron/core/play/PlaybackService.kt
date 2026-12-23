package pl.synchrofazotron.core.play

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import pl.synchrofazotron.MainActivity

/**
 * Keeps PhonePlayer going with the app in the background and gives it the
 * notification, the lock screen and headset buttons (all done by Media3).
 * Music on a device at home has its own service: RemoteMediaService.
 */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        session = MediaSession.Builder(this, PhonePlayer.get(this).player)
            .setId("phone")
            .setSessionActivity(open)
            .build()
            .also(::addSession)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** App swiped away: music goes on, silence does not need us. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        // the player itself stays: it belongs to the process, not to the service
        session?.release()
        session = null
        super.onDestroy()
    }
}

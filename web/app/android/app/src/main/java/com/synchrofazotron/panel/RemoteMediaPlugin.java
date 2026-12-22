package com.synchrofazotron.panel;

import android.content.Context;
import android.content.Intent;

import androidx.core.content.ContextCompat;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

// JS side: web/app/src/remotemedia.js.
//   start/stop   the media controls (RemoteMediaService)
//   volumeKey    event with {direction: 1 | -1}: a volume key pressed while the
//                app is on screen. Keys are taken from the system only while
//                somebody listens (a page reload drops the listeners too).
@CapacitorPlugin(name = "RemoteMedia")
public class RemoteMediaPlugin extends Plugin {

    @PluginMethod
    public void start(PluginCall call) {
        String base = call.getString("base", "");
        if (!base.startsWith("http://") && !base.startsWith("https://")) {
            call.reject("not a device address");
            return;
        }
        Context context = getContext();
        Intent intent = new Intent(context, RemoteMediaService.class)
                .setAction(RemoteMediaService.ACTION_START)
                .putExtra(RemoteMediaService.EXTRA_BASE, base)
                .putExtra(RemoteMediaService.EXTRA_SOURCE, call.getString("source", ""))
                .putExtra(RemoteMediaService.EXTRA_TITLE, call.getString("title", ""))
                .putExtra(RemoteMediaService.EXTRA_ARTIST, call.getString("artist", ""));
        try {
            ContextCompat.startForegroundService(context, intent);
            call.resolve();
        } catch (IllegalStateException e) {
            // Android 12+ refuses this when the app is no longer on screen
            call.reject(e.getMessage());
        }
    }

    @PluginMethod
    public void stop(PluginCall call) {
        getContext().stopService(new Intent(getContext(), RemoteMediaService.class));
        call.resolve();
    }

    boolean wantsVolumeKeys() {
        return hasListeners("volumeKey");
    }

    void volumeKey(int direction) {
        JSObject event = new JSObject();
        event.put("direction", direction);
        notifyListeners("volumeKey", event);
    }
}

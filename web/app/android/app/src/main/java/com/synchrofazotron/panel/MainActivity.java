package com.synchrofazotron.panel;

import android.os.Bundle;
import android.view.KeyEvent;

import com.getcapacitor.BridgeActivity;
import com.getcapacitor.PluginHandle;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(ApkInstallerPlugin.class);
        registerPlugin(RemoteMediaPlugin.class);
        super.onCreate(savedInstanceState);
    }

    // With the app on screen the volume keys set the device's volume, playing or
    // not. Off screen they come through the media session (RemoteMediaService).
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) {
            RemoteMediaPlugin plugin = remoteMedia();
            if (plugin != null && plugin.wantsVolumeKeys()) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    plugin.volumeKey(code == KeyEvent.KEYCODE_VOLUME_UP ? 1 : -1);
                }
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private RemoteMediaPlugin remoteMedia() {
        if (getBridge() == null) return null;
        PluginHandle handle = getBridge().getPlugin("RemoteMedia");
        return handle == null ? null : (RemoteMediaPlugin) handle.getInstance();
    }
}

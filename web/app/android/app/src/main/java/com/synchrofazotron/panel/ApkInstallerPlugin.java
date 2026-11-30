package com.synchrofazotron.panel;

import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import androidx.core.content.FileProvider;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

// Self-update for the sideloaded .dev channel: downloads the release APK with
// native HTTP and hands the file to the system package installer. The previous
// flow (Browser.open -> Chrome download) routinely stalled at 100% on Play
// Protect's download scan; a native download skips the browser entirely and
// the installer runs its own verification anyway.
@CapacitorPlugin(name = "ApkInstaller")
public class ApkInstallerPlugin extends Plugin {

    // Android 8+ gates ACTION_VIEW package installs behind a per-app "install
    // unknown apps" toggle; the JS side sends the user there when this is false.
    @PluginMethod
    public void canInstall(PluginCall call) {
        boolean allowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.O
                || getContext().getPackageManager().canRequestPackageInstalls();
        JSObject ret = new JSObject();
        ret.put("allowed", allowed);
        call.resolve(ret);
    }

    @PluginMethod
    public void openInstallSettings(PluginCall call) {
        Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + getContext().getPackageName()));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        getContext().startActivity(intent);
        call.resolve();
    }

    // The only place an update may come from. The WebView also runs code that
    // arrives from the selected device over plain HTTP (plugin UIs, strings),
    // and that code can call this plugin — so "any https URL" would let a
    // tampered or spoofed panel push an arbitrary APK at the user.
    private static final String RELEASE_PREFIX =
            "https://github.com/kwiato/synchrofazotron/releases/download/";

    // Signing certificates of an installed package or of an APK file.
    @SuppressWarnings("deprecation")
    private static Set<Signature> signers(PackageInfo info) {
        Set<Signature> out = new HashSet<>();
        if (info != null && info.signatures != null) {
            out.addAll(Arrays.asList(info.signatures));
        }
        return out;
    }

    // The downloaded file must be THIS app, signed with THIS app's key —
    // i.e. a real update of the installed app and nothing else.
    @SuppressWarnings("deprecation")
    private void verifyIsOurUpdate(File apk) throws Exception {
        PackageManager pm = getContext().getPackageManager();
        String self = getContext().getPackageName();
        PackageInfo archive = pm.getPackageArchiveInfo(
                apk.getAbsolutePath(), PackageManager.GET_SIGNATURES);
        if (archive == null || !self.equals(archive.packageName)) {
            throw new Exception("downloaded file is not an update of this app");
        }
        Set<Signature> mine = signers(pm.getPackageInfo(self, PackageManager.GET_SIGNATURES));
        Set<Signature> theirs = signers(archive);
        if (mine.isEmpty() || !mine.equals(theirs)) {
            throw new Exception("update is signed with a different key");
        }
    }

    @PluginMethod
    public void downloadAndInstall(PluginCall call) {
        String url = call.getString("url", "");
        if (!url.startsWith(RELEASE_PREFIX)) {
            call.reject("not a release URL of this app");
            return;
        }
        new Thread(() -> {
            try {
                // cacheDir is exported by the existing FileProvider (file_paths.xml
                // cache-path), so the installer can read the file from our sandbox.
                File apk = new File(getContext().getCacheDir(), "update.apk");
                HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);
                // GitHub release assets 302 to objects.githubusercontent.com;
                // https->https redirects are followed automatically.
                if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) {
                    throw new Exception("HTTP " + conn.getResponseCode());
                }
                int total = conn.getContentLength();
                try (InputStream in = conn.getInputStream();
                     FileOutputStream out = new FileOutputStream(apk)) {
                    byte[] buf = new byte[65536];
                    int got = 0;
                    int n;
                    long lastEmit = 0;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        got += n;
                        long now = System.currentTimeMillis();
                        if (now - lastEmit > 150 || got == total) {
                            lastEmit = now;
                            JSObject ev = new JSObject();
                            ev.put("received", got);
                            ev.put("total", total);
                            notifyListeners("progress", ev);
                        }
                    }
                }
                try {
                    verifyIsOurUpdate(apk);
                } catch (Exception e) {
                    apk.delete();
                    throw e;
                }
                Uri uri = FileProvider.getUriForFile(getContext(),
                        getContext().getPackageName() + ".fileprovider", apk);
                Intent intent = new Intent(Intent.ACTION_VIEW);
                intent.setDataAndType(uri, "application/vnd.android.package-archive");
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                getContext().startActivity(intent);
                call.resolve();
            } catch (Exception e) {
                call.reject(e.getMessage() != null ? e.getMessage() : e.toString());
            }
        }).start();
    }
}

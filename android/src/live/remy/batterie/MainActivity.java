package live.remy.batterie;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.midi.MidiDevice;
import android.media.midi.MidiDeviceInfo;
import android.media.midi.MidiManager;
import android.media.midi.MidiOutputPort;
import android.media.midi.MidiReceiver;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.util.HashMap;
import java.util.Map;

/** La page batterie/index.html dans une WebView, plus un pont MIDI :
 *  la WebView ne sait pas lire le MIDI, donc Android écoute la batterie
 *  et transmet chaque coup à la page. */
public class MainActivity extends Activity {
    private WebView web;
    private MidiManager midi;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<Integer, MidiDevice> open = new HashMap<>();

    private final MidiManager.DeviceCallback callback = new MidiManager.DeviceCallback() {
        @Override public void onDeviceAdded(MidiDeviceInfo info) { openDevice(info); }
        @Override public void onDeviceRemoved(MidiDeviceInfo info) {
            MidiDevice d = open.remove(info.getId());
            if (d != null) try { d.close(); } catch (Exception ignored) { }
            report();
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        web = new WebView(this);
        web.setBackgroundColor(0xff141211);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        web.addJavascriptInterface(new Bridge(), "AndroidMidi");
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView v, String url) { report(); }
            @Override public boolean shouldOverrideUrlLoading(WebView v, String url) {
                if (url.startsWith("file:")) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Exception ignored) { }
                return true;
            }
        });
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");

        if (getPackageManager().hasSystemFeature(PackageManager.FEATURE_MIDI)) {
            midi = (MidiManager) getSystemService(Context.MIDI_SERVICE);
            if (midi != null) { midi.registerDeviceCallback(callback, main); scan(); }
        }
    }

    private void scan() {
        for (MidiDeviceInfo info : midi.getDevices()) openDevice(info);
    }

    private void openDevice(final MidiDeviceInfo info) {
        if (midi == null || info.getOutputPortCount() < 1 || open.containsKey(info.getId())) return;
        midi.openDevice(info, new MidiManager.OnDeviceOpenedListener() {
            @Override public void onDeviceOpened(MidiDevice device) {
                if (device == null) return;
                MidiOutputPort port = device.openOutputPort(0);
                if (port == null) { try { device.close(); } catch (Exception ignored) { } return; }
                port.connect(new Hits());
                open.put(info.getId(), device);
                report();
            }
        }, main);
    }

    /** Dit à la page combien d'appareils MIDI sont ouverts. */
    private void report() {
        main.post(new Js("window.nativeMidiState&&nativeMidiState(" + open.size() + ")", 0));
    }

    /** Lit le flux MIDI et ne garde que les débuts de note. */
    private class Hits extends MidiReceiver {
        private int status = 0;
        @Override public void onSend(byte[] d, int off, int count, long stamp) {
            int i = off, end = off + count;
            while (i < end) {
                int b = d[i] & 0xff;
                if (b >= 0xf8) { i++; continue; }
                if (b >= 0x80) { status = b; i++; continue; }
                if (status < 0x80 || status >= 0xf0) { i++; continue; }
                int cmd = status & 0xf0;
                int need = (cmd == 0xc0 || cmd == 0xd0) ? 1 : 2;
                if (i + need > end) break;
                if (cmd == 0x90) {
                    int vel = d[i + 1] & 0xff;
                    if (vel > 0) main.post(new Js("window.nativeMidi&&nativeMidi(" + b + "," + vel + ",", stamp));
                }
                i += need;
            }
        }
    }

    /** Exécute du JavaScript dans la page. Avec un horodatage MIDI, ajoute
     *  l'âge du coup en millisecondes pour que la page le replace dans le temps. */
    private class Js implements Runnable {
        private final String code; private final long stamp;
        Js(String code, long stamp) { this.code = code; this.stamp = stamp; }
        @Override public void run() {
            String js = code;
            if (code.endsWith(",")) js += (stamp > 0 ? Math.max(0, (System.nanoTime() - stamp) / 1000000) : 0) + ")";
            web.evaluateJavascript(js, null);
        }
    }

    private class Rescan implements Runnable {
        @Override public void run() { if (midi != null) scan(); report(); }
    }

    private class Bridge {
        @JavascriptInterface public void rescan() { main.post(new Rescan()); }
    }

    @Override protected void onPause() { super.onPause(); web.onPause(); }
    @Override protected void onResume() { super.onResume(); web.onResume(); }

    @Override protected void onDestroy() {
        if (midi != null) midi.unregisterDeviceCallback(callback);
        for (MidiDevice d : open.values()) try { d.close(); } catch (Exception ignored) { }
        open.clear();
        web.destroy();
        super.onDestroy();
    }
}

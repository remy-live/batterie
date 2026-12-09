package live.remy.batterie;

import android.Manifest;
import android.app.Activity;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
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
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.util.ArrayList;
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
    private SpeechRecognizer rec;
    private boolean listen;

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
        web.addJavascriptInterface(new Voice(), "AndroidVoice");
        web.addJavascriptInterface(new Power(), "AndroidPower");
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

    /* ---------- Commandes à la voix ----------
     * La WebView n'a pas de reconnaissance vocale : Android écoute, et passe le texte
     * entendu à la page, qui y cherche « accélère », « ralentis », etc.
     * La reconnaissance s'arrête après chaque phrase : on la relance tant que la voix est active. */
    private class Voice {
        @JavascriptInterface public void start() { main.post(new VoiceOn(true)); }
        @JavascriptInterface public void stop() { main.post(new VoiceOn(false)); }
    }

    private class VoiceOn implements Runnable {
        private final boolean on;
        VoiceOn(boolean on) { this.on = on; }
        @Override public void run() { if (on) voiceStart(); else voiceStop(); }
    }

    private class Relisten implements Runnable {
        @Override public void run() { listenOnce(); }
    }

    private void voiceStart() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] { Manifest.permission.RECORD_AUDIO }, 7);
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { voiceState("none"); return; }
        listen = true;
        newRecognizer();
        listenOnce();
        voiceState("on");
    }

    private void newRecognizer() {
        if (rec != null) try { rec.destroy(); } catch (Exception ignored) { }
        rec = SpeechRecognizer.createSpeechRecognizer(this);
        rec.setRecognitionListener(new Ear());
    }

    private void listenOnce() {
        if (!listen || rec == null) return;
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fr-FR");
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
        i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        try { rec.startListening(i); } catch (Exception e) { main.postDelayed(new Relisten(), 800); }
    }

    private void voiceStop() {
        listen = false;
        if (rec != null) { try { rec.cancel(); rec.destroy(); } catch (Exception ignored) { } rec = null; }
        voiceState("off");
    }

    private void voiceState(String s) {
        main.post(new Js("window.voiceState&&voiceState('" + s + "')", 0));
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        if (code != 7) return;
        if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) voiceStart();
        else voiceState("denied");
    }

    private class Ear implements RecognitionListener {
        @Override public void onReadyForSpeech(Bundle b) { }
        @Override public void onBeginningOfSpeech() { }
        @Override public void onRmsChanged(float v) { }
        @Override public void onBufferReceived(byte[] b) { }
        @Override public void onEndOfSpeech() { }
        @Override public void onEvent(int type, Bundle b) { }
        @Override public void onPartialResults(Bundle b) { send(b, false); }
        @Override public void onResults(Bundle b) { send(b, true); main.postDelayed(new Relisten(), 80); }
        @Override public void onError(int e) {
            if (!listen) return;
            if (e == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) { voiceStop(); voiceState("denied"); return; }
            if (e == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || e == SpeechRecognizer.ERROR_CLIENT) newRecognizer();
            boolean quiet = e == SpeechRecognizer.ERROR_NO_MATCH || e == SpeechRecognizer.ERROR_SPEECH_TIMEOUT;
            main.postDelayed(new Relisten(), quiet ? 60 : 700);
        }
        private void send(Bundle b, boolean fin) {
            ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            if (r == null || r.isEmpty()) return;
            StringBuilder sb = new StringBuilder();
            for (String x : r) sb.append(x).append(" | ");
            String t = sb.toString().replace("\\", " ").replace("'", " ").replace("\n", " ");
            main.post(new Js("window.voiceText&&voiceText('" + t + "'," + fin + ")", 0));
        }
    }

    /** Éteindre l'écran : verrouillage, avec l'autorisation « administrateur » demandée la première fois. */
    private class Power {
        @JavascriptInterface public void sleep() { main.post(new Sleep()); }
    }
    private class Sleep implements Runnable { public void run() { lockScreen(); } }
    private void lockScreen() {
        DevicePolicyManager dpm = (DevicePolicyManager) getSystemService(Context.DEVICE_POLICY_SERVICE);
        ComponentName admin = new ComponentName(this, Admin.class);
        if (dpm.isAdminActive(admin)) { dpm.lockNow(); return; }
        Intent i = new Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN);
        i.putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin);
        i.putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,
            "Permet de dire « éteins la tablette » : l'appli éteint l'écran, comme le bouton marche/arrêt. Rien d'autre.");
        try { startActivityForResult(i, 8); } catch (Exception e) { finish(); }
    }
    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code != 8) return;
        DevicePolicyManager dpm = (DevicePolicyManager) getSystemService(Context.DEVICE_POLICY_SERVICE);
        if (dpm.isAdminActive(new ComponentName(this, Admin.class))) dpm.lockNow();
        else finish();   // autorisation refusée : on ferme l'appli, l'écran s'éteindra tout seul
    }
    @Override protected void onPause() { if (listen) voiceStop(); super.onPause(); web.onPause(); }
    @Override protected void onResume() { super.onResume(); web.onResume(); }

    @Override protected void onDestroy() {
        listen = false;
        if (rec != null) try { rec.destroy(); } catch (Exception ignored) { }
        if (midi != null) midi.unregisterDeviceCallback(callback);
        for (MidiDevice d : open.values()) try { d.close(); } catch (Exception ignored) { }
        open.clear();
        web.destroy();
        super.onDestroy();
    }
}

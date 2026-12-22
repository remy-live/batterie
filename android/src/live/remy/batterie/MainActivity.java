package live.remy.batterie;

import android.Manifest;
import android.app.Activity;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.os.Build;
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
import android.speech.tts.TextToSpeech;
import java.util.Locale;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebChromeClient;
import android.webkit.ValueCallback;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

/** La page batterie/index.html dans une WebView, plus un pont MIDI :
 *  la WebView ne sait pas lire le MIDI, donc Android écoute la batterie
 *  et transmet chaque coup à la page. */
public class MainActivity extends Activity {
    private WebView web;
    private ValueCallback<Uri[]> fileCb;   // « Choisir un fichier » (import de morceaux)
    private MidiManager midi;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<Integer, MidiDevice> open = new HashMap<>();
    private SpeechRecognizer rec;
    private boolean listen;
    private TextToSpeech tts;
    private boolean ttsOk;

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
        web.addJavascriptInterface(new Say(), "AndroidSay");
        web.addJavascriptInterface(new Files(), "AndroidFile");
        try {
            tts = new TextToSpeech(this, new TextToSpeech.OnInitListener() {
                @Override public void onInit(int st) {
                    if (st != TextToSpeech.SUCCESS) return;
                    try { tts.setLanguage(Locale.FRANCE); tts.setPitch(1.3f); tts.setSpeechRate(1.0f); } catch (Exception ignored) { }
                    ttsOk = true;
                }
            });
        } catch (Exception ignored) { }
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView v, String url) { report(); }
            @Override public boolean shouldOverrideUrlLoading(WebView v, String url) {
                if (url.startsWith("file:")) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Exception ignored) { }
                return true;
            }
        });
        setContentView(web);
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                // Android ne connaît pas le type des fichiers Guitar Pro : on montre tout, l'appli trie.
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                try { startActivityForResult(Intent.createChooser(i, "Choisir un morceau"), 9); }
                catch (Exception e) { fileCb = null; cb.onReceiveValue(null); return false; }
                return true;
            }
        });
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

    /** Lit le flux MIDI : les débuts de note, et les contrôleurs quand leur valeur change. */
    private class Hits extends MidiReceiver {
        private int status = 0;
        private final int[] cc = new int[128];
        private final boolean[] ccWait = new boolean[128];
        { java.util.Arrays.fill(cc, -1); }
        private class Cc implements Runnable {
            private final int n; Cc(int n) { this.n = n; }
            @Override public void run() {
                int v; synchronized (cc) { v = cc[n]; ccWait[n] = false; }
                web.evaluateJavascript("window.nativeCC&&nativeCC(" + n + "," + v + ")", null);
            }
        }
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
                    // Heure absolue du coup (horloge System.nanoTime, en ms) : la page la convertit dans la sienne,
                    // donc un coup qui attend dans la file reste à sa vraie place dans le temps.
                    long t = stamp > 0 ? stamp : System.nanoTime();
                    String pre = "";   // la position de pédale en attente passe avant le coup : charley ouvert ou fermé, au bon moment
                    synchronized (cc) { if (ccWait[4] && cc[4] >= 0) pre = "window.nativeCC&&nativeCC(4," + cc[4] + ");"; }
                    if (vel > 0) main.post(new Js(pre + "window.nativeMidiAt?nativeMidiAt(" + b + "," + vel + "," + (t / 1000) / 1000.0 + "):window.nativeMidi&&nativeMidi(" + b + "," + vel + ",", stamp));
                }
                else if (cmd == 0xb0) {   // contrôleurs : la pédale du charley (CC4) dit s'il est ouvert
                    int val = d[i + 1] & 0xff;
                    // La pédale envoie des dizaines de valeurs par seconde : une seule mise à jour en attente à la fois,
                    // avec la dernière valeur, pour ne jamais encombrer la page pendant qu'on joue.
                    synchronized (cc) {
                        if (cc[b] != val) { cc[b] = val; if (!ccWait[b]) { ccWait[b] = true; main.postDelayed(new Cc(b), 40); } }
                    }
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

    /** Export de la progression : Android demande où enregistrer le fichier, sans autorisation particulière. */
    private String pendingSave;
    private class Files {
        @JavascriptInterface public void save(final String name, final String text) {
            main.post(new Runnable() { public void run() {
                pendingSave = text;
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE); i.setType("application/json"); i.putExtra(Intent.EXTRA_TITLE, name);
                try { startActivityForResult(i, 10); } catch (Exception e) { pendingSave = null; }
            } });
        }
    }
    private class Bridge {
        @JavascriptInterface public void rescan() { main.post(new Rescan()); }
        /** Horloge des coups MIDI (System.nanoTime, en ms), pour que la page cale la sienne dessus. */
        @JavascriptInterface public double clock() { return System.nanoTime() / 1e6; }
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
        @Override public void run() { pending = false; listenOnce(); }
    }
    /** Une seule relance à la fois. */
    private void relisten(long ms) {
        if (pending || !listen) return;
        pending = true; main.postDelayed(new Relisten(), ms);
    }

    /* Écoute continue : depuis Android 13, une « session segmentée » reste ouverte de longues minutes
     * et rend chaque phrase au fil de l'eau, sans se refermer : pas de relance, donc pas de bip.
     * Si la tablette ne sait pas faire, on retombe sur l'écoute phrase par phrase, et on coupe
     * le temps d'une seconde les sons système et de notification, qui portent le bip de relance. */
    private boolean pending = false, device = true, seg = true;
    private int starts = 0;
    private long startedAt = 0;
    private final ArrayList<Integer> hushed = new ArrayList<Integer>();
    private class Unhush implements Runnable { public void run() { unhush(); } }
    private void hush() {
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        for (int st : new int[] { AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_SYSTEM }) {
            try { if (!hushed.contains(st) && !am.isStreamMute(st)) { am.adjustStreamVolume(st, AudioManager.ADJUST_MUTE, 0); hushed.add(st); } }
            catch (Exception ignored) { }
        }
        main.postDelayed(new Unhush(), 1500);
    }
    private void unhush() {
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        for (int st : hushed) try { am.adjustStreamVolume(st, AudioManager.ADJUST_UNMUTE, 0); } catch (Exception ignored) { }
        hushed.clear();
    }

    private void voiceStart() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] { Manifest.permission.RECORD_AUDIO }, 7);
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { voiceState("none"); return; }
        listen = true; starts = 0;
        newRecognizer();
        listenOnce();
        voiceState("on");
    }

    private void newRecognizer() {
        if (rec != null) try { rec.destroy(); } catch (Exception ignored) { }
        boolean od = false;
        if (device && Build.VERSION.SDK_INT >= 33) {
            try { od = SpeechRecognizer.isOnDeviceRecognitionAvailable(this); } catch (Exception ignored) { }
        }
        rec = od ? SpeechRecognizer.createOnDeviceSpeechRecognizer(this) : SpeechRecognizer.createSpeechRecognizer(this);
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
        if (seg && Build.VERSION.SDK_INT >= 33) {
            i.putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS);
            i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 60L * 60 * 1000);
        }
        if (starts++ > 0) hush();   // le premier bip reste : il dit que l'appli écoute
        startedAt = System.currentTimeMillis();
        try { rec.startListening(i); } catch (Exception e) { relisten(800); }
    }

    private void voiceStop() {
        listen = false; unhush();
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
        @Override public void onResults(Bundle b) { send(b, true); relisten(80); }
        @Override public void onSegmentResults(Bundle b) { send(b, true); }
        @Override public void onEndOfSegmentedSession() { relisten(80); }
        @Override public void onError(int e) {
            if (!listen) return;
            boolean early = System.currentTimeMillis() - startedAt < 2000;
            // 5 client, 11 service déconnecté, 12/13 langue absente, 14 support inconnu : on renonce
            // d'abord à l'écoute sur l'appareil, puis à la session continue.
            if (early && (e == 5 || e >= 11) && (device || seg)) {
                if (device) device = false; else seg = false;
                newRecognizer(); relisten(300); return;
            }
            if (e == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) { voiceStop(); voiceState("denied"); return; }
            if (e == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || e == SpeechRecognizer.ERROR_CLIENT) newRecognizer();
            boolean quiet = e == SpeechRecognizer.ERROR_NO_MATCH || e == SpeechRecognizer.ERROR_SPEECH_TIMEOUT;
            relisten(quiet ? 60 : 700);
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

    /** La voix de Boum, la mascotte du mode enfants : synthèse vocale d'Android. */
    private class Say {
        @JavascriptInterface public boolean ok() { return ttsOk; }
        @JavascriptInterface public void say(final String t) {
            main.post(new Runnable() { public void run() {
                if (tts != null && ttsOk) try { tts.speak(t, TextToSpeech.QUEUE_FLUSH, null, "boum"); } catch (Exception ignored) { }
            } });
        }
        @JavascriptInterface public void hush() {
            main.post(new Runnable() { public void run() { if (tts != null) try { tts.stop(); } catch (Exception ignored) { } } });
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
        if (code == 9) {
            if (fileCb != null) fileCb.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
            fileCb = null;
            return;
        }
        if (code == 10) {
            String txt = pendingSave; pendingSave = null; boolean ok = false;
            if (result == RESULT_OK && data != null && data.getData() != null && txt != null) {
                try { java.io.OutputStream os = getContentResolver().openOutputStream(data.getData());
                    os.write(txt.getBytes("UTF-8")); os.close(); ok = true; } catch (Exception ignored) { }
            }
            if (result == RESULT_OK) web.evaluateJavascript(ok ? "toast('Progression exportée',true)" : "toast('L\\'export a échoué')", null);
            return;
        }
        if (code != 8) return;
        DevicePolicyManager dpm = (DevicePolicyManager) getSystemService(Context.DEVICE_POLICY_SERVICE);
        if (dpm.isAdminActive(new ComponentName(this, Admin.class))) dpm.lockNow();
        else finish();   // autorisation refusée : on ferme l'appli, l'écran s'éteindra tout seul
    }
    @Override protected void onPause() { if (listen) voiceStop(); super.onPause(); web.onPause(); }
    @Override protected void onResume() { super.onResume(); web.onResume(); }

    @Override protected void onDestroy() {
        listen = false; unhush();
        if (tts != null) try { tts.shutdown(); } catch (Exception ignored) { }
        if (rec != null) try { rec.destroy(); } catch (Exception ignored) { }
        if (midi != null) midi.unregisterDeviceCallback(callback);
        for (MidiDevice d : open.values()) try { d.close(); } catch (Exception ignored) { }
        open.clear();
        web.destroy();
        super.onDestroy();
    }
}

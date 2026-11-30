package com.meudo.jarvisota;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Tableau de bord du capteur APDS-9960, relié à l'ESP32 en Bluetooth :
 * l'ESP32 envoie ses mesures 5 fois par seconde ; on affiche gestes,
 * proximité, couleur, lumière, son (micro et haut-parleur) et réglages.
 */
public class MainActivity extends Activity implements BleLink.Listener {

    private static final String PREFS = "jarvis_jarvisota";
    private static final int REQ_PERMS = 10, REQ_ENABLE_BT = 11;

    private static final int[] ALS_GAINS = {1, 4, 16, 64};
    private static final int[] PROX_GAINS = {1, 2, 4, 8};
    private static final int[] LED_MA = {100, 50, 25, 12};
    private static final int[] ROTATIONS = {0, 90, 180, 270};

    private Button btnConnect;
    private TextView connState, gestureArrow, gestureLabel, gestureCounts, gestureHistory, handLabel;
    private HandView handView;
    private TextView proxText, swatch, colorText, lightText, deviceText;
    private TextView clearLabel, redLabel, greenLabel, blueLabel;
    private ProgressBar proxBar, clearBar, redBar, greenBar, blueBar;
    private GraphView proxGraph, rgbGraph;
    private Spinner spAls, spProx, spLed, spRot;
    private CheckBox cbGestures;
    private android.view.View gestureCard;
    private TextView audioWarn, micText, soundText, volumeLabel;
    private ProgressBar micBar;
    private GraphView micGraph;
    private SeekBar volume;
    private CheckBox cbGestureSounds, cbEventSounds;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private BleLink link;

    private boolean wantConnection = true;
    private long lastGestureSeq = -1;
    private boolean settingsShown = false;
    private boolean sensorOnline = true;
    private boolean audioShown = false;      // réglages audio lus une fois depuis l'appareil
    private boolean audioUpdating = false;   // évite de renvoyer une commande quand on coche par programme

    /** Gestes reçus pendant cette session : {seq, direction, heure de réception}. */
    private final List<long[]> gestureLog = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.jarvis_activity_main);
        link = BleLink.get(this);

        btnConnect = findViewById(R.id.btnConnect);
        connState = findViewById(R.id.connState);
        gestureCard = findViewById(R.id.gestureCard);
        gestureArrow = findViewById(R.id.gestureArrow);
        gestureLabel = findViewById(R.id.gestureLabel);
        gestureCounts = findViewById(R.id.gestureCounts);
        gestureHistory = findViewById(R.id.gestureHistory);
        handLabel = findViewById(R.id.handLabel);
        handView = findViewById(R.id.handView);
        proxText = findViewById(R.id.proxText);
        proxBar = findViewById(R.id.proxBar);
        proxGraph = findViewById(R.id.proxGraph);
        swatch = findViewById(R.id.swatch);
        colorText = findViewById(R.id.colorText);
        lightText = findViewById(R.id.lightText);
        clearLabel = findViewById(R.id.clearLabel);
        redLabel = findViewById(R.id.redLabel);
        greenLabel = findViewById(R.id.greenLabel);
        blueLabel = findViewById(R.id.blueLabel);
        clearBar = findViewById(R.id.clearBar);
        redBar = findViewById(R.id.redBar);
        greenBar = findViewById(R.id.greenBar);
        blueBar = findViewById(R.id.blueBar);
        rgbGraph = findViewById(R.id.rgbGraph);
        spAls = findViewById(R.id.spAlsGain);
        spProx = findViewById(R.id.spProxGain);
        spLed = findViewById(R.id.spLed);
        spRot = findViewById(R.id.spRotation);
        cbGestures = findViewById(R.id.cbGestures);
        deviceText = findViewById(R.id.deviceText);
        audioWarn = findViewById(R.id.audioWarn);
        micText = findViewById(R.id.micText);
        micBar = findViewById(R.id.micBar);
        micGraph = findViewById(R.id.micGraph);
        soundText = findViewById(R.id.soundText);
        volumeLabel = findViewById(R.id.volumeLabel);
        volume = findViewById(R.id.volume);
        cbGestureSounds = findViewById(R.id.cbGestureSounds);
        cbEventSounds = findViewById(R.id.cbEventSounds);

        proxGraph.setSeries(new int[]{GraphView.ACCENT}, 255);
        micGraph.setSeries(new int[]{GraphView.GREY, GraphView.ACCENT}, 110);   // gris = pic, bleu = niveau
        rgbGraph.setSeries(new int[]{GraphView.GREY, GraphView.RED, GraphView.GREEN, GraphView.BLUE}, 0);

        fillSpinner(spAls, ALS_GAINS, "x%d");
        fillSpinner(spProx, PROX_GAINS, "x%d");
        fillSpinner(spLed, LED_MA, "%d mA");
        fillSpinner(spRot, ROTATIONS, "%d°");
        cbGestures.setChecked(true);

        wantConnection = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("ble_wanted", true);

        btnConnect.setOnClickListener(v -> {
            if (link.state() == BleLink.DISCONNECTED && !wantConnection) {
                wantConnection = true;
                startConnection();
            } else {
                wantConnection = false;
                link.disconnect();
            }
            savePrefs();
            updateConnectButton();
        });
        findViewById(R.id.btnCalibrate).setOnClickListener(v -> sendCommand("calibrate=white",
                "Blanc calibré : les couleurs sont corrigées."));
        findViewById(R.id.btnResetWhite).setOnClickListener(v -> sendCommand("calibrate=reset",
                "Balance des blancs réinitialisée."));
        findViewById(R.id.btnApply).setOnClickListener(v -> applySettings());
        setupAudioControls();
        findViewById(R.id.btnOta).setOnClickListener(v -> startActivity(new Intent(this, OtaActivity.class)));
        updateConnectButton();
    }

    @Override
    protected void onResume() {
        super.onResume();
        link.addListener(this);
        if (wantConnection) startConnection();
    }

    @Override
    protected void onPause() {
        super.onPause();
        link.removeListener(this);
        savePrefs();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // On ne garde pas la liaison quand l'app est fermée (retour arrière)
        if (isFinishing()) link.disconnect();
    }

    private void savePrefs() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("ble_wanted", wantConnection).apply();
    }

    private void updateConnectButton() {
        boolean active = wantConnection || link.state() != BleLink.DISCONNECTED;
        btnConnect.setText(active ? R.string.jarvis_btn_disconnect : R.string.jarvis_btn_connect);
    }

    // ---------------------------------------------------------------- Bluetooth

    /** Permissions Bluetooth, Bluetooth activé, puis connexion. */
    private void startConnection() {
        List<String> missing = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED)
                missing.add(Manifest.permission.BLUETOOTH_SCAN);
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
                missing.add(Manifest.permission.BLUETOOTH_CONNECT);
        } else if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.ACCESS_FINE_LOCATION);   // exigé par Android ≤ 11 pour le scan Bluetooth
        }
        if (!missing.isEmpty()) {
            requestPermissions(missing.toArray(new String[0]), REQ_PERMS);
            return;
        }
        BluetoothAdapter ad = link.adapter();
        if (ad == null) {
            connState.setText("❌ Ce téléphone n'a pas de Bluetooth.");
            return;
        }
        if (!ad.isEnabled()) {
            try {
                startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_ENABLE_BT);
            } catch (SecurityException e) {
                connState.setText("❌ Activez le Bluetooth du téléphone.");
            }
            return;
        }
        link.connect();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        if (requestCode != REQ_PERMS) return;
        for (int r : results) {
            if (r != PackageManager.PERMISSION_GRANTED) {
                connState.setText("❌ Sans l'autorisation Bluetooth (« Appareils à proximité »), l'app ne peut pas "
                        + "parler à l'ESP32. Autorisez-la dans les paramètres de l'app.");
                return;
            }
        }
        startConnection();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_ENABLE_BT) {
            if (resultCode == RESULT_OK) startConnection();
            else connState.setText("Le Bluetooth est nécessaire pour se connecter à l'ESP32.");
        }
    }

    @Override
    public void onState(int state, String message) {
        connState.setTextColor(state == BleLink.CONNECTED ? Color.rgb(0x2E, 0x7D, 0x32)
                : message.startsWith("❌") ? Color.rgb(0xC6, 0x28, 0x28) : Color.rgb(0x60, 0x60, 0x60));
        connState.setText(state == BleLink.CONNECTED ? "● " + message : message);
        updateConnectButton();
        if (state == BleLink.CONNECTED) {
            settingsShown = false;   // relire les réglages de l'appareil
            audioShown = false;
        }
    }

    @Override
    public void onSensor(byte[] packet) {
        try {
            render(BleProtocol.decode(packet, link.info().optString("fw", "?"), historyJson()));
        } catch (org.json.JSONException e) {
            connState.setText("⚠ Mesures illisibles : " + e.getMessage()
                    + ". Le firmware et l'app ne sont peut-être pas de la même version.");
        }
    }

    @Override
    public void onGesture(long seq, int dir) {
        if (!gestureLog.isEmpty() && gestureLog.get(0)[0] == seq) return;
        gestureLog.add(0, new long[]{seq, dir, System.currentTimeMillis()});
        while (gestureLog.size() > 10) gestureLog.remove(gestureLog.size() - 1);
    }

    private JSONArray historyJson() {
        JSONArray a = new JSONArray();
        long now = System.currentTimeMillis();
        try {
            for (long[] g : gestureLog) {
                JSONObject e = new JSONObject();
                e.put("seq", g[0]);
                e.put("dir", BleProtocol.gestureName((int) g[1]));
                e.put("age_ms", now - g[2]);
                a.put(e);
            }
        } catch (org.json.JSONException ignored) { }
        return a;
    }

    private void sendCommand(String text, String okMsg) {
        link.sendCommand(text, err -> Toast.makeText(this,
                err == null ? okMsg : "Échec : " + err, err == null ? Toast.LENGTH_SHORT : Toast.LENGTH_LONG).show());
    }

    private void applySettings() {
        String form = "als_gain=" + ALS_GAINS[spAls.getSelectedItemPosition()]
                + "&prox_gain=" + PROX_GAINS[spProx.getSelectedItemPosition()]
                + "&led_ma=" + LED_MA[spLed.getSelectedItemPosition()]
                + "&rotation=" + ROTATIONS[spRot.getSelectedItemPosition()]
                + "&gestures=" + (cbGestures.isChecked() ? 1 : 0);
        sendCommand(form, "Réglages envoyés à l'ESP32.");
    }

    private void setupAudioControls() {
        volumeLabel.setText(String.format(Locale.FRANCE, "Volume du haut-parleur : %d %%", volume.getProgress()));
        volume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int v, boolean fromUser) {
                volumeLabel.setText(String.format(Locale.FRANCE, "Volume du haut-parleur : %d %%", v));
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                sendCommand("volume=" + sb.getProgress(), "Volume réglé à " + sb.getProgress() + " %.");
            }
        });
        cbGestureSounds.setOnCheckedChangeListener((b, on) -> {
            if (!audioUpdating) sendCommand("gesture_sound=" + (on ? 1 : 0), on ? "Sons des gestes activés." : "Sons des gestes coupés.");
        });
        cbEventSounds.setOnCheckedChangeListener((b, on) -> {
            if (!audioUpdating) sendCommand("event_sound=" + (on ? 1 : 0), on ? "Sons d'événements activés." : "Sons d'événements coupés.");
        });
        findViewById(R.id.btnBeep).setOnClickListener(v -> sendCommand("play=2", "Bip envoyé."));
        findViewById(R.id.btnScale).setOnClickListener(v -> sendCommand("play=6", "Gamme envoyée."));
        findViewById(R.id.btnStop).setOnClickListener(v -> sendCommand("stop=1", "Son arrêté."));
    }

    // ---------------------------------------------------------------- affichage

    private void render(JSONObject j) {
        long uptime = j.optLong("uptime_ms");
        JSONObject sensor = j.optJSONObject("sensor");
        boolean online = sensor != null && sensor.optBoolean("online");
        if (online != sensorOnline) {
            sensorOnline = online;
            if (online) {
                onState(BleLink.CONNECTED, "Connecté — firmware " + j.optString("fw", "?"));
            } else {
                connState.setTextColor(Color.rgb(0xC6, 0x28, 0x28));
                connState.setText("⚠ ESP32 connecté mais APDS-9960 introuvable : vérifiez VCC et VL sur 3V3, "
                        + "SDA sur GPIO4, SCL sur GPIO5.");
            }
        }

        renderGesture(j.optJSONObject("gesture"));
        renderProximity(j.optJSONObject("proximity"));
        renderColor(j.optJSONObject("color"));
        renderLight(j.optJSONObject("light"));
        renderSettings(j.optJSONObject("settings"));
        renderAudio(j.optJSONObject("audio"));

        if (sensor != null) {
            deviceText.setText("Capteur : " + (online ? "en ligne" : "absent")
                    + " (ID " + sensor.optString("chip_id", "?") + chipName(sensor.optString("chip_id")) + ")\n"
                    + "Lectures : " + sensor.optLong("reads") + " — erreurs I2C : " + sensor.optLong("errors") + "\n"
                    + "Firmware : " + j.optString("fw", "?") + " — allumé depuis " + duration(uptime));
        }
    }

    private static String chipName(String id) {
        if ("0xAB".equals(id)) return ", APDS-9960";
        if ("0x9C".equals(id) || "0xA8".equals(id)) return ", clone APDS-9960";
        return "";
    }

    private void renderGesture(JSONObject g) {
        if (g == null) return;
        long seq = g.optLong("seq");
        String last = g.optString("last", "NONE");
        boolean active = g.optBoolean("active");

        if (lastGestureSeq >= 0 && seq > lastGestureSeq) flashGesture();
        if (lastGestureSeq < 0 || seq != lastGestureSeq) {
            gestureArrow.setText(arrow(last));
            gestureLabel.setText(seq == 0 ? "Aucun geste pour l'instant" : "Dernier geste : " + labelFr(last));
        }
        lastGestureSeq = seq;
        if (active) gestureLabel.setText("Main détectée… (intensité " + g.optInt("level") + ")");

        JSONObject hand = g.optJSONObject("hand");
        String hp = hand != null ? hand.optString("pos", "NONE") : "NONE";
        int hpIndex = java.util.Arrays.asList(BleProtocol.HAND_POSITIONS).indexOf(hp);
        handView.set(Math.max(hpIndex, 0), hand != null ? hand.optInt("x") : 0, hand != null ? hand.optInt("y") : 0);
        handLabel.setText(hpIndex > 0 ? "Main " + handPosFr(hp) + " du capteur" : "Position de la main : aucune main au-dessus du capteur");

        JSONObject c = g.optJSONObject("counts");
        if (c != null) {
            gestureCounts.setText(String.format(Locale.FRANCE,
                    "Passages    ↑ %d   ↓ %d   ← %d   → %d   ⊙ %d\n"
                    + "Arrivées    ↓• %d   ↑• %d   →• %d   ←• %d   ⊕ %d\n"
                    + "Départs     •↑ %d   •↓ %d   •← %d   •→ %d   ⊖ %d",
                    c.optInt("UP"), c.optInt("DOWN"), c.optInt("LEFT"), c.optInt("RIGHT"), c.optInt("PASS_ABOVE"),
                    c.optInt("ARRIVE_UP"), c.optInt("ARRIVE_DOWN"), c.optInt("ARRIVE_LEFT"), c.optInt("ARRIVE_RIGHT"),
                    c.optInt("ARRIVE_ABOVE"),
                    c.optInt("DEPART_UP"), c.optInt("DEPART_DOWN"), c.optInt("DEPART_LEFT"), c.optInt("DEPART_RIGHT"),
                    c.optInt("DEPART_ABOVE")));
        }
        JSONArray h = g.optJSONArray("history");
        StringBuilder sb = new StringBuilder();
        if (h != null) {
            for (int i = 0; i < h.length() && i < 6; i++) {
                JSONObject e = h.optJSONObject(i);
                if (e == null) continue;
                if (sb.length() > 0) sb.append('\n');
                sb.append(arrow(e.optString("dir"))).append("  ").append(labelFr(e.optString("dir")))
                        .append(" — il y a ").append(duration(e.optLong("age_ms")));
            }
        }
        gestureHistory.setText(sb.length() > 0 ? sb.toString() : "");
    }

    private void flashGesture() {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(12 * getResources().getDisplayMetrics().density);
        d.setColor(Color.rgb(0xD6, 0xEA, 0xFB));
        d.setStroke((int) getResources().getDisplayMetrics().density, Color.rgb(0x2E, 0x86, 0xDE));
        gestureCard.setBackground(d);
        ui.postDelayed(() -> gestureCard.setBackgroundResource(R.drawable.jarvis_card), 500);
    }

    private void renderProximity(JSONObject p) {
        if (p == null) return;
        int v = p.optInt("value");
        boolean presence = p.optBoolean("presence");
        String src = "gesture".equals(p.optString("source")) ? " (mesurée par le moteur de gestes)" : "";
        proxText.setText(v + " / 255 — " + (presence ? "objet proche ✋" : "rien à proximité") + src);
        proxBar.setProgress(v);
        proxGraph.add(v);
    }

    private void renderColor(JSONObject c) {
        if (c == null) return;
        int r = c.optInt("r"), g = c.optInt("g"), b = c.optInt("b");
        int rgb = Color.rgb(r, g, b);
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(10 * getResources().getDisplayMetrics().density);
        d.setColor(rgb);
        d.setStroke((int) getResources().getDisplayMetrics().density, 0x33000000);
        swatch.setBackground(d);
        double lum = 0.299 * r + 0.587 * g + 0.114 * b;
        swatch.setTextColor(lum > 150 ? Color.BLACK : Color.WHITE);
        swatch.setText(c.optString("name", "?"));

        JSONArray w = c.optJSONArray("white");
        String white = w != null && w.length() == 3
                ? String.format(Locale.FRANCE, "%.2f / %.2f / %.2f", w.optDouble(0), w.optDouble(1), w.optDouble(2))
                : "?";
        colorText.setText(String.format(Locale.FRANCE,
                "%s — R %d  V %d  B %d\nTeinte %d° — saturation %d %% — luminosité %d %%\nBalance des blancs R/V/B : %s",
                c.optString("hex"), r, g, b, c.optInt("hue"), c.optInt("sat"), c.optInt("brightness"), white));
    }

    private void renderLight(JSONObject l) {
        if (l == null) return;
        int max = Math.max(1, l.optInt("max", 37888));
        int cl = l.optInt("c"), r = l.optInt("r"), g = l.optInt("g"), b = l.optInt("b");
        long cct = l.optLong("cct");
        lightText.setText(String.format(Locale.FRANCE, "%.1f lux — %s%s",
                l.optDouble("lux"), cct > 0 && cct < 20000 ? cct + " K (" + cctLabel(cct) + ")" : "température indéterminée",
                l.optBoolean("saturated") ? "\n⚠ Capteur saturé : baissez le gain couleur" : ""));
        for (ProgressBar pb : new ProgressBar[]{clearBar, redBar, greenBar, blueBar}) pb.setMax(max);
        clearBar.setProgress(cl);
        redBar.setProgress(r);
        greenBar.setProgress(g);
        blueBar.setProgress(b);
        clearLabel.setText("Clair (toute la lumière) : " + cl);
        redLabel.setText("Rouge : " + r);
        greenLabel.setText("Vert : " + g);
        blueLabel.setText("Bleu : " + b);
        rgbGraph.add(cl, r, g, b);
    }

    private void renderAudio(JSONObject a) {
        if (a == null) {
            audioWarn.setVisibility(android.view.View.VISIBLE);
            audioWarn.setText("Ce firmware n'a pas l'audio : mettez-le à jour (firmware 2.4 ou plus).");
            return;
        }
        boolean ok = a.optBoolean("ok");
        audioWarn.setVisibility(ok ? android.view.View.GONE : android.view.View.VISIBLE);
        if (!ok) audioWarn.setText("⚠ Audio en panne : le pilote I2S n'a pas démarré (voir le moniteur série).");

        double level = a.optDouble("level_db"), peak = a.optDouble("peak_db"), floor = a.optDouble("floor_db");
        String state = a.optBoolean("playing") ? "🔊 le haut-parleur joue (micro en pause)"
                : a.optBoolean("sound_active") ? "👏 son détecté !" : loudness(level);
        micText.setText(String.format(Locale.FRANCE, "%.0f dB — %s", level, state));
        micBar.setProgress((int) Math.round(level));
        micGraph.add((float) peak, (float) level);

        long count = a.optLong("sound_count");
        String last = count > 0 ? String.format(Locale.FRANCE, " — dernier : %d ms, %d dB",
                a.optInt("last_sound_ms"), a.optInt("last_sound_db")) : "";
        soundText.setText(String.format(Locale.FRANCE, "Sons détectés : %d%s\nBruit de fond : %.0f dB — pic récent : %.0f dB"
                + (a.optLong("i2s_errors") > 0 ? "\nErreurs I2S : " + a.optLong("i2s_errors") : ""), count, last, floor, peak));

        if (!audioShown) {   // ne pas écraser ce que l'utilisateur est en train de régler
            audioShown = true;
            audioUpdating = true;
            volume.setProgress(a.optInt("volume"));
            cbGestureSounds.setChecked(a.optBoolean("gesture_sounds", true));
            cbEventSounds.setChecked(a.optBoolean("event_sounds", true));
            audioUpdating = false;
        }
    }

    private static String loudness(double db) {
        if (db < 35) return "très calme";
        if (db < 50) return "calme";
        if (db < 65) return "conversation";
        if (db < 80) return "bruyant";
        return "très fort";
    }

    private void renderSettings(JSONObject s) {
        if (s == null || settingsShown) return;   // ne pas écraser ce que l'utilisateur est en train de choisir
        settingsShown = true;
        spAls.setSelection(indexOf(ALS_GAINS, s.optInt("als_gain")));
        spProx.setSelection(indexOf(PROX_GAINS, s.optInt("prox_gain")));
        spLed.setSelection(indexOf(LED_MA, s.optInt("led_ma")));
        spRot.setSelection(indexOf(ROTATIONS, s.optInt("rotation")));
        cbGestures.setChecked(s.optBoolean("gestures", true));
    }

    // ---------------------------------------------------------------- utilitaires

    private void fillSpinner(Spinner sp, int[] values, String fmt) {
        String[] labels = new String[values.length];
        for (int i = 0; i < values.length; i++) labels[i] = String.format(Locale.FRANCE, fmt, values[i]);
        ArrayAdapter<String> a = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(a);
    }

    private static int indexOf(int[] values, int v) {
        for (int i = 0; i < values.length; i++) if (values[i] == v) return i;
        return 0;
    }

    // Flèches : • = la main arrêtée au-dessus du capteur
    private static String arrow(String dir) {
        switch (dir) {
            case "UP": return "↑";
            case "DOWN": return "↓";
            case "LEFT": return "←";
            case "RIGHT": return "→";
            case "PASS_ABOVE": return "⊙";
            case "ARRIVE_UP": return "↓•";      // vient du haut, descend vers le centre
            case "ARRIVE_DOWN": return "↑•";
            case "ARRIVE_LEFT": return "→•";
            case "ARRIVE_RIGHT": return "←•";
            case "ARRIVE_ABOVE": return "⊕";
            case "DEPART_UP": return "•↑";
            case "DEPART_DOWN": return "•↓";
            case "DEPART_LEFT": return "•←";
            case "DEPART_RIGHT": return "•→";
            case "DEPART_ABOVE": return "⊖";
            default: return "·";
        }
    }

    private static String labelFr(String dir) {
        switch (dir) {
            case "UP": return "passage vers le haut";
            case "DOWN": return "passage vers le bas";
            case "LEFT": return "passage vers la gauche";
            case "RIGHT": return "passage vers la droite";
            case "PASS_ABOVE": return "passage par le dessus";
            case "ARRIVE_UP": return "arrivée par le haut, arrêt";
            case "ARRIVE_DOWN": return "arrivée par le bas, arrêt";
            case "ARRIVE_LEFT": return "arrivée par la gauche, arrêt";
            case "ARRIVE_RIGHT": return "arrivée par la droite, arrêt";
            case "ARRIVE_ABOVE": return "arrivée par le dessus, arrêt";
            case "DEPART_UP": return "départ vers le haut";
            case "DEPART_DOWN": return "départ vers le bas";
            case "DEPART_LEFT": return "départ vers la gauche";
            case "DEPART_RIGHT": return "départ vers la droite";
            case "DEPART_ABOVE": return "départ par le dessus";
            default: return "aucun";
        }
    }

    private static String handPosFr(String p) {
        switch (p) {
            case "UP": return "en haut";
            case "DOWN": return "en bas";
            case "LEFT": return "à gauche";
            case "RIGHT": return "à droite";
            case "CENTER": return "au centre";
            default: return "aucune";
        }
    }

    private static String cctLabel(long k) {
        if (k < 3300) return "lumière chaude";
        if (k < 5300) return "lumière neutre";
        return "lumière froide";
    }

    private static String duration(long ms) {
        long s = ms / 1000;
        if (s < 60) return s + " s";
        if (s < 3600) return (s / 60) + " min " + (s % 60) + " s";
        return (s / 3600) + " h " + (s / 60 % 60) + " min";
    }
}

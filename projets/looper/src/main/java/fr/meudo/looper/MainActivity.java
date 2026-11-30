package fr.meudo.looper;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.widget.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Tableau de bord de la pédale : état, commandes, mixage, carte SD. */
public class MainActivity extends Activity implements BleLink.Listener {

    private static final int REQ_PERMS = 1, REQ_ENABLE_BT = 2;

    private BleLink link;
    private TextView connState, stateText, timeText, memText, sdState, sdResult;
    private TextView lblLoop, lblDry, lblFb;
    private ProgressBar position, meterIn, meterOut, sdProgress;
    private SeekBar seekLoop, seekDry, seekFb;
    private Spinner slot;
    private ArrayAdapter<String> slotAdapter;
    private final List<String> slotItems = new ArrayList<>();
    private String lastSlotKey = "";
    private final List<View> controls = new ArrayList<>();

    private boolean permsAsked = false, btAsked = false;
    private boolean dragging = false;
    private long lastSliderSend = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.looper_activity_main);
        link = BleLink.get(this);

        connState = findViewById(R.id.connState);
        stateText = findViewById(R.id.stateText);
        timeText = findViewById(R.id.timeText);
        memText = findViewById(R.id.memText);
        position = findViewById(R.id.position);
        meterIn = findViewById(R.id.meterIn);
        meterOut = findViewById(R.id.meterOut);
        lblLoop = findViewById(R.id.lblLoop);
        lblDry = findViewById(R.id.lblDry);
        lblFb = findViewById(R.id.lblFb);
        seekLoop = findViewById(R.id.seekLoop);
        seekDry = findViewById(R.id.seekDry);
        seekFb = findViewById(R.id.seekFb);
        sdState = findViewById(R.id.sdState);
        sdResult = findViewById(R.id.sdResult);
        sdProgress = findViewById(R.id.sdProgress);
        slot = findViewById(R.id.slot);

        for (int i = 1; i <= BleProtocol.SLOTS; i++) slotItems.add("Emplacement " + i);
        slotAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, slotItems);
        slotAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        slot.setAdapter(slotAdapter);

        command(R.id.btnTap, "tap=1");
        command(R.id.btnRec, "rec=1");
        command(R.id.btnPlay, "play=1");
        command(R.id.btnDub, "dub=1");
        command(R.id.btnStop, "stop=1");

        Button clear = findViewById(R.id.btnClear);
        controls.add(clear);
        clear.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setMessage("Effacer la boucle en cours ?")
                .setPositiveButton("Effacer", (d, w) -> send("clear=1"))
                .setNegativeButton("Annuler", null)
                .show());

        Button save = findViewById(R.id.btnSave);
        Button load = findViewById(R.id.btnLoad);
        Button del = findViewById(R.id.btnDel);
        controls.addAll(Arrays.asList(save, load, del, slot));
        save.setOnClickListener(v -> send("save=" + selectedSlot()));
        load.setOnClickListener(v -> send("load=" + selectedSlot()));
        del.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setMessage("Supprimer l'emplacement " + selectedSlot() + " de la carte SD ?")
                .setPositiveButton("Supprimer", (d, w) -> send("del=" + selectedSlot()))
                .setNegativeButton("Annuler", null)
                .show());

        slider(seekLoop, "loop");
        slider(seekDry, "dry");
        slider(seekFb, "fb");
        updateLabels();

        findViewById(R.id.btnFirmware).setOnClickListener(v -> startActivity(new Intent(this, OtaActivity.class)));
        setControlsEnabled(false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        link.addListener(this);
        startConnection();
    }

    @Override
    protected void onPause() {
        super.onPause();
        link.removeListener(this);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (isFinishing()) link.disconnect();
    }

    // ---------------------------------------------------------------- commandes

    private void command(int id, String cmd) {
        View b = findViewById(id);
        controls.add(b);
        b.setOnClickListener(v -> send(cmd));
    }

    private void send(String cmd) {
        link.sendCommand(cmd, err -> {
            if (err != null) Toast.makeText(this, "Commande non envoyée : " + err, Toast.LENGTH_SHORT).show();
        });
    }

    private int selectedSlot() { return slot.getSelectedItemPosition() + 1; }

    private void slider(SeekBar bar, String key) {
        controls.add(bar);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean fromUser) {
                updateLabels();
                if (!fromUser) return;
                long now = SystemClock.uptimeMillis();
                if (now - lastSliderSend > 150) {   // pas plus de ~7 envois par seconde
                    lastSliderSend = now;
                    link.sendCommand(key + "=" + v, null);
                }
            }
            @Override public void onStartTrackingTouch(SeekBar s) { dragging = true; }
            @Override public void onStopTrackingTouch(SeekBar s) {
                dragging = false;
                send(key + "=" + s.getProgress());
            }
        });
    }

    private void updateLabels() {
        lblLoop.setText("Volume de la boucle : " + seekLoop.getProgress() + " %");
        lblDry.setText("Volume direct (guitare) : " + seekDry.getProgress() + " %");
        lblFb.setText("Feedback (conservation de la boucle à chaque superposition) : " + seekFb.getProgress() + " %");
    }

    private void setControlsEnabled(boolean on) {
        for (View v : controls) v.setEnabled(on);
    }

    // ---------------------------------------------------------------- liaison

    @Override
    public void onState(int state, String message) {
        connState.setText(message);
        boolean on = state == BleLink.CONNECTED;
        setControlsEnabled(on);
        if (!on) {
            stateText.setText("—");
            stateText.setBackgroundColor(0xFF424242);
        }
    }

    @Override
    public void onData(byte[] packet) {
        BleProtocol.Status s = BleProtocol.decode(packet);
        if (s == null) {
            stateText.setText("Firmware incompatible");
            return;
        }
        stateText.setText(BleProtocol.stateName(s.state));
        stateText.setBackgroundColor(BleProtocol.stateColor(s.state));

        if (s.noPsram) {
            timeText.setText("⚠ PSRAM introuvable : la pédale ne peut pas enregistrer");
        } else if (s.state == BleProtocol.ST_REC) {
            timeText.setText(sec(s.positionMs));
        } else if (s.lengthMs > 0) {
            timeText.setText(sec(s.positionMs) + " / " + sec(s.lengthMs));
        } else {
            timeText.setText("Appuyez sur le footswitch pour enregistrer");
        }
        if (s.state == BleProtocol.ST_REC) {
            position.setProgress(s.maxMs > 0 ? (int) (s.positionMs * 1000 / s.maxMs) : 0);
            memText.setText("Mémoire : " + sec(s.maxMs) + " max");
        } else {
            position.setProgress(s.lengthMs > 0 ? (int) (s.positionMs * 1000 / s.lengthMs) : 0);
            memText.setText("");
        }
        meterIn.setProgress(s.peakIn);
        meterOut.setProgress(s.peakOut);

        if (!dragging) {
            if (seekLoop.getProgress() != s.loopVol) seekLoop.setProgress(s.loopVol);
            if (seekDry.getProgress() != s.dryVol) seekDry.setProgress(s.dryVol);
            if (seekFb.getProgress() != s.feedback) seekFb.setProgress(s.feedback);
        }

        // Carte SD
        sdState.setText(s.sdPresent ? (s.sdBusy ? "Carte SD : opération en cours…" : "Carte SD prête.")
                : "Pas de carte SD détectée.");
        sdProgress.setVisibility(s.sdBusy ? View.VISIBLE : View.GONE);
        sdProgress.setProgress(s.progress);
        sdResult.setText(s.sdBusy ? "" : BleProtocol.sdResultText(s.sdResult));

        StringBuilder key = new StringBuilder();
        key.append(s.slotMask);
        for (int t : s.slotTenths) key.append(',').append(t);
        if (!key.toString().equals(lastSlotKey)) {
            lastSlotKey = key.toString();
            for (int i = 1; i <= BleProtocol.SLOTS; i++) {
                slotItems.set(i - 1, "Emplacement " + i + " — "
                        + (s.slotUsed(i) ? sec(s.slotTenths[i - 1] * 100L) : "vide"));
            }
            slotAdapter.notifyDataSetChanged();
        }
    }

    private static String sec(long ms) {
        return String.format(Locale.FRANCE, "%.1f s", ms / 1000.0);
    }

    // ---------------------------------------------------------------- permissions et connexion

    private void startConnection() {
        List<String> missing = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED)
                missing.add(Manifest.permission.BLUETOOTH_SCAN);
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
                missing.add(Manifest.permission.BLUETOOTH_CONNECT);
        } else if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (!missing.isEmpty()) {
            // Une seule demande : sinon un refus relancerait la demande à chaque onResume.
            if (!permsAsked) {
                permsAsked = true;
                requestPermissions(missing.toArray(new String[0]), REQ_PERMS);
            }
            return;
        }
        BluetoothAdapter ad = link.adapter();
        if (ad == null) {
            connState.setText("❌ Ce téléphone n'a pas de Bluetooth.");
            return;
        }
        if (!ad.isEnabled()) {
            if (btAsked) {
                connState.setText("❌ Activez le Bluetooth du téléphone.");
                return;
            }
            btAsked = true;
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
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode != REQ_PERMS) return;
        for (int r : results) {
            if (r != PackageManager.PERMISSION_GRANTED) {
                connState.setText("❌ Autorisez « Appareils à proximité » pour trouver la pédale.");
                return;
            }
        }
        startConnection();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_ENABLE_BT) {
            if (resultCode == RESULT_OK) {
                btAsked = false;
                startConnection();
            }
            else connState.setText("❌ Le Bluetooth est nécessaire.");
        }
    }
}

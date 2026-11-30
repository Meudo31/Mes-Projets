package fr.meudo.anneauxnoel;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Tableau de bord : choix de l'animation, luminosité, changement automatique. */
public class MainActivity extends Activity implements BleLink.Listener {

    private static final int REQ_PERMS = 1;
    private static final int REQ_ENABLE_BT = 2;
    private static final long USER_LOCK_MS = 1500;   // on n'écrase pas un réglage que l'utilisateur vient de toucher

    private BleLink link;
    private TextView connState, animTitle, countdown, briLabel, fwInfo;
    private final Button[] animButtons = new Button[7];
    private Button btnPrev, btnNext, btnOta;
    private Switch swAuto, swOn;
    private SeekBar seekBri;

    private boolean updatingUi = false;
    private long userTouchedAt = 0;
    private boolean seekTracking = false;
    private long lastBriSent = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.guirlande_activity_main);
        link = BleLink.get(this);

        connState = findViewById(R.id.connState);
        animTitle = findViewById(R.id.animTitle);
        countdown = findViewById(R.id.countdown);
        briLabel = findViewById(R.id.briLabel);
        fwInfo = findViewById(R.id.fwInfo);
        animButtons[0] = findViewById(R.id.anim0);
        animButtons[1] = findViewById(R.id.anim1);
        animButtons[2] = findViewById(R.id.anim2);
        animButtons[3] = findViewById(R.id.anim3);
        animButtons[4] = findViewById(R.id.anim4);
        animButtons[5] = findViewById(R.id.anim5);
        animButtons[6] = findViewById(R.id.anim6);
        btnPrev = findViewById(R.id.btnPrev);
        btnNext = findViewById(R.id.btnNext);
        btnOta = findViewById(R.id.btnOta);
        swAuto = findViewById(R.id.swAuto);
        swOn = findViewById(R.id.swOn);
        seekBri = findViewById(R.id.seekBri);

        for (int i = 0; i < animButtons.length; i++) {
            final int n = i;
            animButtons[i].setText(BleProtocol.ANIMS[i]);
            animButtons[i].setOnClickListener(v -> send("anim=" + n));
        }
        btnPrev.setOnClickListener(v -> send("anim=prev"));
        btnNext.setOnClickListener(v -> send("anim=next"));
        btnOta.setOnClickListener(v -> startActivity(new Intent(this, OtaActivity.class)));

        CompoundButton.OnCheckedChangeListener sw = (b, checked) -> {
            if (updatingUi) return;
            userTouchedAt = SystemClock.elapsedRealtime();
            send((b == swAuto ? "auto=" : "on=") + (checked ? 1 : 0));
        };
        swAuto.setOnCheckedChangeListener(sw);
        swOn.setOnCheckedChangeListener(sw);

        seekBri.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int value, boolean fromUser) {
                briLabel.setText(getString(R.string.guirlande_brightness, value * 100 / Math.max(1, s.getMax())));
                if (!fromUser) return;
                userTouchedAt = SystemClock.elapsedRealtime();
                if (userTouchedAt - lastBriSent > 150) {   // pas plus de ~7 envois par seconde
                    lastBriSent = userTouchedAt;
                    send("bri=" + value);
                }
            }
            @Override public void onStartTrackingTouch(SeekBar s) { seekTracking = true; }
            @Override public void onStopTrackingTouch(SeekBar s) {
                seekTracking = false;
                userTouchedAt = SystemClock.elapsedRealtime();
                send("bri=" + s.getProgress());
            }
        });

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

    // ---------------------------------------------------------------- liaison

    @Override
    public void onState(int state, String message) {
        connState.setText(message.isEmpty() ? getString(R.string.guirlande_not_connected) : message);
        boolean connected = state == BleLink.CONNECTED;
        setControlsEnabled(connected);
        if (connected) fwInfo.setText(getString(R.string.guirlande_fw_info, link.info().optString("fw", "?")));
        else countdown.setText("");
    }

    @Override
    public void onData(byte[] packet) {
        BleProtocol.Status s = BleProtocol.decode(packet);
        if (s == null) return;

        String name = s.anim < BleProtocol.ANIMS.length ? BleProtocol.ANIMS[s.anim] : "Animation " + (s.anim + 1);
        animTitle.setText(s.on ? name : getString(R.string.guirlande_off_title, name));
        countdown.setText(s.autoChange
                ? getString(R.string.guirlande_next_in, String.format(Locale.FRANCE, "%d:%02d", s.secondsToNext / 60, s.secondsToNext % 60))
                : getString(R.string.guirlande_auto_off));
        for (int i = 0; i < animButtons.length; i++) {
            animButtons[i].setAlpha(i == s.anim ? 1f : 0.55f);
            animButtons[i].setSelected(i == s.anim);
        }

        boolean locked = seekTracking || SystemClock.elapsedRealtime() - userTouchedAt < USER_LOCK_MS;
        if (!locked) {
            updatingUi = true;
            swAuto.setChecked(s.autoChange);
            swOn.setChecked(s.on);
            seekBri.setProgress(s.brightness);
            updatingUi = false;
        }
    }

    private void send(String cmd) {
        link.sendCommand(cmd, err -> {
            if (err != null) Toast.makeText(this, "❌ " + err, Toast.LENGTH_SHORT).show();
        });
    }

    private void setControlsEnabled(boolean on) {
        for (Button b : animButtons) b.setEnabled(on);
        btnPrev.setEnabled(on);
        btnNext.setEnabled(on);
        swAuto.setEnabled(on);
        swOn.setEnabled(on);
        seekBri.setEnabled(on);
        findViewById(R.id.controls).setAlpha(on ? 1f : 0.5f);
    }

    // ---------------------------------------------------------------- permissions

    /** Permissions Bluetooth, Bluetooth activé, puis connexion. */
    private void startConnection() {
        List<String> missing = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED)
                missing.add(Manifest.permission.BLUETOOTH_SCAN);
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
                missing.add(Manifest.permission.BLUETOOTH_CONNECT);
        } else if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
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
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode != REQ_PERMS) return;
        for (int r : results) {
            if (r != PackageManager.PERMISSION_GRANTED) {
                connState.setText("❌ Autorisez « Appareils à proximité » pour trouver la guirlande.");
                return;
            }
        }
        startConnection();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_ENABLE_BT && resultCode == RESULT_OK) startConnection();
    }
}

package fr.meudo.anneauxnoel;

import java.util.UUID;

/** Contrat Bluetooth avec l'ESP32 — identique à firmware/include/ble_protocol.h */
final class BleProtocol {
    private BleProtocol() { }

    private static UUID u(String head) { return UUID.fromString(head + "-986e-469e-a597-83c097c7a795"); }

    static final UUID SERVICE = u("edba0001");
    static final UUID DATA = u("edba0002");
    static final UUID INFO = u("edba0004");
    static final UUID COMMAND = u("edba0005");
    static final UUID OTA_CTRL = u("edba0006");
    static final UUID OTA_DATA = u("edba0007");
    static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    static final int DATA_VERSION = 1;

    /** Noms des animations, dans l'ordre du firmware. */
    static final String[] ANIMS = { "Ciel étoilé", "Sucre d'orge", "Guirlande", "Bougies", "Scintillement", "Flash", "Chaser" };

    /** État envoyé par l'ESP32 5×/s. */
    static final class Status {
        int anim, animCount, brightness;
        boolean autoChange, on;
        long secondsToNext;
    }

    /** Décode le paquet DATA ; null s'il n'est pas reconnu. */
    static Status decode(byte[] p) {
        if (p == null || p.length < 10 || (p[0] & 0xFF) != DATA_VERSION) return null;
        Status s = new Status();
        s.anim = p[1] & 0xFF;
        s.animCount = p[2] & 0xFF;
        s.brightness = p[3] & 0xFF;
        s.autoChange = p[4] != 0;
        s.secondsToNext = (p[5] & 0xFFL) | (p[6] & 0xFFL) << 8 | (p[7] & 0xFFL) << 16 | (p[8] & 0xFFL) << 24;
        s.on = p[9] != 0;
        return s;
    }
}

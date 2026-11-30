package fr.meudo.looper;

import java.util.UUID;

/** Contrat BLE avec la pédale : identique à firmware/include/ble_protocol.h. */
final class BleProtocol {
    private BleProtocol() { }

    private static UUID u(String head) { return UUID.fromString(head + "-1bc4-4ca3-a74c-45e8ae1b413b"); }

    static final UUID SERVICE = u("4a790001");
    static final UUID DATA = u("4a790002");
    static final UUID INFO = u("4a790004");
    static final UUID COMMAND = u("4a790005");
    static final UUID OTA_CTRL = u("4a790006");
    static final UUID OTA_DATA = u("4a790007");
    static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    static final int DATA_VERSION = 1;
    static final int DATA_SIZE = 40;
    static final int SLOTS = 8;

    static final int ST_EMPTY = 0, ST_REC = 1, ST_PLAY = 2, ST_DUB = 3, ST_STOP = 4;

    /** État de la pédale (paquet DATA). */
    static final class Status {
        int state;
        boolean sdPresent, sdBusy, noPsram;
        int sdResult;
        long lengthMs, positionMs, maxMs;
        int peakIn, peakOut;
        int loopVol, dryVol, feedback;
        int slotMask;
        final int[] slotTenths = new int[SLOTS];
        int progress;
        int loops;

        boolean slotUsed(int slot) { return (slotMask & (1 << (slot - 1))) != 0; }
    }

    private static int u8(byte[] p, int i) { return p[i] & 0xFF; }
    private static int u16(byte[] p, int i) { return u8(p, i) | (u8(p, i + 1) << 8); }
    private static long u32(byte[] p, int i) { return (long) u16(p, i) | ((long) u16(p, i + 2) << 16); }

    /** null si le paquet n'est pas reconnu (firmware d'une autre version). */
    static Status decode(byte[] p) {
        if (p == null || p.length < DATA_SIZE || u8(p, 0) != DATA_VERSION) return null;
        Status s = new Status();
        s.state = u8(p, 1);
        int f = u8(p, 2);
        s.sdPresent = (f & 1) != 0;
        s.sdBusy = (f & 2) != 0;
        s.noPsram = (f & 4) != 0;
        s.sdResult = u8(p, 3);
        s.lengthMs = u32(p, 4);
        s.positionMs = u32(p, 8);
        s.maxMs = u32(p, 12);
        s.peakIn = u8(p, 16);
        s.peakOut = u8(p, 17);
        s.loopVol = u8(p, 18);
        s.dryVol = u8(p, 19);
        s.feedback = u8(p, 20);
        s.slotMask = u8(p, 21);
        for (int i = 0; i < SLOTS; i++) s.slotTenths[i] = u16(p, 22 + 2 * i);
        s.progress = u8(p, 38);
        s.loops = u8(p, 39);
        return s;
    }

    static String stateName(int st) {
        switch (st) {
            case ST_REC: return "● ENREGISTREMENT";
            case ST_PLAY: return "▶ LECTURE";
            case ST_DUB: return "◉ SUPERPOSITION";
            case ST_STOP: return "■ ARRÊT";
            default: return "VIDE";
        }
    }

    static int stateColor(int st) {
        switch (st) {
            case ST_REC: return 0xFFD32F2F;
            case ST_PLAY: return 0xFF2E7D32;
            case ST_DUB: return 0xFFEF6C00;
            case ST_STOP: return 0xFF1565C0;
            default: return 0xFF424242;
        }
    }

    static String sdResultText(int r) {
        switch (r) {
            case 1: return "✅ Boucle sauvegardée.";
            case 2: return "✅ Boucle chargée (à l'arrêt : appuyez sur PLAY).";
            case 3: return "Emplacement supprimé.";
            case 4: return "❌ Pas de carte SD.";
            case 5: return "❌ Erreur de lecture/écriture sur la carte.";
            case 6: return "⚠ Refusé : arrêtez la boucle (charger) ou finissez l'enregistrement (sauver).";
            case 7: return "Emplacement vide.";
            case 8: return "❌ Fichier WAV non reconnu (44,1 kHz, 16 bits, mono attendu).";
            default: return "";
        }
    }
}

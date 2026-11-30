package com.meudo.jarvisota;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Locale;
import java.util.UUID;

/**
 * Contrat Bluetooth avec l'ESP32 : doit rester identique à
 * firmware/include/ble_protocol.h (UUID, format du paquet de mesures).
 */
final class BleProtocol {

    private BleProtocol() { }

    private static UUID u(String head) { return UUID.fromString(head + "-8e5c-4b6e-9f3a-2d1c7b9e0001"); }

    static final UUID SERVICE = u("6a0b0001");
    static final UUID SENSOR = u("6a0b0002");
    static final UUID GESTURE = u("6a0b0003");
    static final UUID INFO = u("6a0b0004");
    static final UUID COMMAND = u("6a0b0005");
    static final UUID OTA_CTRL = u("6a0b0006");
    static final UUID OTA_DATA = u("6a0b0007");
    static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    static final int PACKET_SIZE = 91;          // version 4 du paquet (firmware 2.3) : minimum accepté
    static final int PACKET_SIZE_AUDIO = 110;   // version 5 (firmware 2.4) : + l'audio

    // Même ordre que COLOR_NAMES dans firmware/src/color_calc.cpp
    static final String[] COLOR_NAMES = {
            "noir", "gris foncé", "gris", "blanc", "rouge", "orange",
            "jaune", "vert", "cyan", "bleu", "violet", "magenta",
    };

    static final String[] GESTURES = {
            "NONE", "UP", "DOWN", "LEFT", "RIGHT", "PASS_ABOVE",
            "ARRIVE_UP", "ARRIVE_DOWN", "ARRIVE_LEFT", "ARRIVE_RIGHT", "ARRIVE_ABOVE",
            "DEPART_UP", "DEPART_DOWN", "DEPART_LEFT", "DEPART_RIGHT", "DEPART_ABOVE",
    };

    static final String[] HAND_POSITIONS = {"NONE", "UP", "DOWN", "LEFT", "RIGHT", "CENTER"};

    static String gestureName(int code) {
        return code >= 0 && code < GESTURES.length ? GESTURES[code] : "NONE";
    }

    private static int u8(byte[] p, int o) { return p[o] & 0xFF; }
    private static int u16(byte[] p, int o) { return u8(p, o) | (u8(p, o + 1) << 8); }
    private static long u32(byte[] p, int o) { return (u16(p, o) | ((long) u16(p, o + 2) << 16)) & 0xFFFFFFFFL; }

    /** Décode le paquet SENSOR en JSON (même structure que l'affichage attend). */
    static JSONObject decode(byte[] p, String fw, JSONArray history) throws JSONException {
        if (p == null || p.length < PACKET_SIZE) throw new JSONException("paquet trop court (" + (p == null ? 0 : p.length) + ")");
        int flags = u8(p, 1);
        JSONObject j = new JSONObject();
        j.put("fw", fw);
        j.put("uptime_ms", u32(p, 40));

        JSONObject sensor = new JSONObject();
        sensor.put("online", (flags & 0x01) != 0);
        sensor.put("chip_id", String.format(Locale.ROOT, "0x%02X", u8(p, 28)));
        sensor.put("reads", u32(p, 44));
        sensor.put("errors", u32(p, 48));
        j.put("sensor", sensor);

        JSONObject prox = new JSONObject();
        prox.put("value", u8(p, 2));
        prox.put("presence", (flags & 0x02) != 0);
        prox.put("source", (flags & 0x08) != 0 ? "gesture" : "prox");
        j.put("proximity", prox);

        JSONObject light = new JSONObject();
        light.put("c", u16(p, 4));
        light.put("r", u16(p, 6));
        light.put("g", u16(p, 8));
        light.put("b", u16(p, 10));
        light.put("max", u16(p, 12));
        light.put("lux", u32(p, 14) / 10.0);
        light.put("cct", u16(p, 18));
        light.put("saturated", (flags & 0x10) != 0);
        j.put("light", light);

        int r = u8(p, 20), g = u8(p, 21), b = u8(p, 22);
        JSONObject color = new JSONObject();
        color.put("hex", String.format(Locale.ROOT, "#%02X%02X%02X", r, g, b));
        color.put("r", r);
        color.put("g", g);
        color.put("b", b);
        color.put("sat", u8(p, 23));
        color.put("hue", u16(p, 24));
        color.put("brightness", u8(p, 26));
        int ni = u8(p, 27);
        color.put("name", ni < COLOR_NAMES.length ? COLOR_NAMES[ni] : "?");
        JSONArray white = new JSONArray();
        white.put(u16(p, 34) / 1000.0);
        white.put(u16(p, 36) / 1000.0);
        white.put(u16(p, 38) / 1000.0);
        color.put("white", white);
        j.put("color", color);

        JSONObject gesture = new JSONObject();
        gesture.put("active", (flags & 0x04) != 0);
        gesture.put("level", u8(p, 3));
        gesture.put("seq", u32(p, 52));
        gesture.put("last", gestureName(u8(p, 56)));
        JSONObject counts = new JSONObject();   // un compteur par geste, clé = nom du geste
        for (int k = 1; k < GESTURES.length; k++) counts.put(GESTURES[k], u16(p, 58 + (k - 1) * 2));
        JSONObject hand = new JSONObject();
        int hp = u8(p, 88);
        hand.put("pos", hp < HAND_POSITIONS.length ? HAND_POSITIONS[hp] : "NONE");
        hand.put("x", (int) p[89]);
        hand.put("y", (int) p[90]);
        gesture.put("hand", hand);
        gesture.put("counts", counts);
        gesture.put("history", history);
        j.put("gesture", gesture);

        JSONObject settings = new JSONObject();
        settings.put("als_gain", u8(p, 29));
        settings.put("prox_gain", u8(p, 30));
        settings.put("led_ma", u8(p, 31));
        settings.put("gestures", (flags & 0x20) != 0);
        settings.put("rotation", u16(p, 32));
        j.put("settings", settings);

        // Firmware 2.3 (paquet de 91 octets) : pas d'audio, l'app peut quand même le mettre à jour
        if (p.length >= PACKET_SIZE_AUDIO) j.put("audio", decodeAudio(p));
        return j;
    }

    private static JSONObject decodeAudio(byte[] p) throws JSONException {
        int af = u8(p, 91);
        JSONObject audio = new JSONObject();
        audio.put("ok", (af & 0x01) != 0);
        audio.put("playing", (af & 0x02) != 0);
        audio.put("sound_active", (af & 0x04) != 0);
        audio.put("gesture_sounds", (af & 0x08) != 0);
        audio.put("event_sounds", (af & 0x10) != 0);
        audio.put("volume", u8(p, 92));
        audio.put("level_db", u16(p, 93) / 10.0);
        audio.put("peak_db", u16(p, 95) / 10.0);
        audio.put("floor_db", u16(p, 97) / 10.0);
        audio.put("sound_count", u32(p, 99));
        audio.put("last_sound_ms", u16(p, 103));
        audio.put("last_sound_db", u8(p, 105));
        audio.put("i2s_errors", u32(p, 106));
        return audio;
    }
}

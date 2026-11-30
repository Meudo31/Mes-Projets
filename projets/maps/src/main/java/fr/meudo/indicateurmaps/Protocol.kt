package fr.meudo.indicateurmaps

import java.util.UUID

/** Doit rester identique à firmware/src/protocol.h */
object Protocol {
    val SERVICE_UUID: UUID = UUID.fromString("8f1d0001-5c3e-4b8a-9d2f-6a1b7c2e9e10")
    val DATA_CHAR_UUID: UUID = UUID.fromString("8f1d0002-5c3e-4b8a-9d2f-6a1b7c2e9e10")
    val CMD_CHAR_UUID: UUID = UUID.fromString("8f1d0003-5c3e-4b8a-9d2f-6a1b7c2e9e10")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    const val FRAME_START = 0x80
    const val FRAME_END = 0x40

    const val MSG_NAV = 0x01
    const val MSG_ICON = 0x02
    const val MSG_POSITION = 0x03
    const val MSG_NAV_END = 0x04
    const val MSG_DATA = 0x05
    const val MSG_THEN = 0x06  // flèche « puis » : même format que MSG_ICON, vide = aucune
    const val MSG_LANES = 0x07  // flèches de voies : même format que MSG_ICON, vide = aucune
    const val MSG_OTA_BEGIN = 0x08  // mise à jour du firmware : u32 taille totale
    const val MSG_OTA_DATA = 0x09   // morceau suivant (OTA_CHUNK octets au plus)
    const val MSG_OTA_END = 0x0A    // fin : l'ESP32 vérifie l'image et redémarre
    const val MSG_SETTINGS = 0x0B   // JSON réglages : {"speed_mode":0..3}

    const val CMD_HELLO = "HELLO"
    const val CMD_OPEN_MAPS = "OPEN_MAPS"
    const val CMD_OTA_ACK = "OTA_ACK"  // "OTA_ACK <octets reçus>"
    const val CMD_OTA_OK = "OTA_OK"
    const val CMD_OTA_ERR = "OTA_ERR"  // "OTA_ERR <raison>"
    const val CMD_SPEED_MODE = "SPEED_MODE"  // "SPEED_MODE <0..3>" : mode d'affichage de la vitesse de l'ESP32

    /** Modes d'affichage de la vitesse (même ordre que le firmware). */
    val SPEED_MODE_NAMES = listOf(
        "Panneau seul" to "Petit panneau de limitation en haut à gauche du guidage",
        "Panneau + vitesse" to "Le panneau et, dessous, votre vitesse en vert, orange ou rouge",
        "Jauge complète" to "Panneau, vitesse et jauge de vitesse sur la moitié gauche de l'anneau",
        "Limitation seule" to "Plein écran : grand panneau, vitesse et jauge, même sans guidage dès que Maps ou Waze affiche une limitation",
    )

    const val OTA_CHUNK = 8192

    const val ICON_SIZE = 288

    const val MAPS_PACKAGE = "com.google.android.apps.maps"
    const val WAZE_PACKAGE = "com.waze"

    /** Applis de guidage suivies : celle qui guide en dernier est utilisée (détection automatique). */
    val NAV_PACKAGES = setOf(MAPS_PACKAGE, WAZE_PACKAGE)

    fun appName(pkg: String?) = when (pkg) {
        WAZE_PACKAGE -> "Waze"
        MAPS_PACKAGE -> "Google Maps"
        else -> "Maps ou Waze"
    }
}

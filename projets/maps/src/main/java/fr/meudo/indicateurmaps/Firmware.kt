package fr.meudo.indicateurmaps

import android.content.Context

/**
 * Firmwares de l'ESP32 intégrés à l'appli (assets/firmware/<carte>.bin, ajoutés par la compilation
 * GitHub, compilés depuis le même commit que l'appli) pour la mise à jour par Bluetooth.
 */
object Firmware {
    /** Image de l'application pour la carte `board` (nom de l'environnement PlatformIO), null si absente. */
    fun load(context: Context, board: String): ByteArray? =
        try {
            context.assets.open("firmware/$board.bin").use { it.readBytes() }
        } catch (e: Exception) {
            null
        }

    /** L'appli contient-elle un firmware pour la carte `board` ? */
    fun has(context: Context, board: String): Boolean =
        try {
            context.assets.list("firmware")?.contains("$board.bin") == true
        } catch (e: Exception) {
            false
        }

    /** Version (commit) des firmwares intégrés, null si l'appli n'en contient pas. */
    fun version(context: Context): String? =
        try {
            context.assets.open("firmware/version.txt").use { it.readBytes().toString(Charsets.UTF_8).trim() }
        } catch (e: Exception) {
            null
        }

    /**
     * Image d'application à envoyer par Bluetooth, à partir d'un fichier choisi par l'utilisateur :
     * l'image seule (firmware.bin), ou l'image complète à flasher en 0x0 (firmware-complet-*.bin :
     * chargeur de démarrage, table des partitions en 0x8000, application en 0x10000). null si invalide.
     */
    fun appImage(file: ByteArray): ByteArray? {
        val magic = 0xE9.toByte()
        if (file.size < 1024 || file[0] != magic) return null
        val full = file.size > 0x10000 && file[0x8000] == 0xAA.toByte() && file[0x8001] == 0x50.toByte() &&
            file[0x10000] == magic
        return if (full) file.copyOfRange(0x10000, file.size) else file
    }
}

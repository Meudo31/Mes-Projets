package fr.meudo.indicateurmaps

import android.graphics.Bitmap

/** Relie le lecteur de notifications Google Maps / Waze au service Bluetooth (même processus). */
object NavBridge {
    @Volatile
    var service: NavBleService? = null

    /** Taille d'icône demandée par l'ESP32 (« HELLO 288 », « HELLO 144 » pour le petit écran). */
    @Volatile
    var iconSize = Protocol.ICON_SIZE

    @Volatile
    var lastNav: NavUpdate? = null
        private set

    /** Carte et version du firmware annoncées par l'ESP32 (« HELLO 144 esp32_2424s012 1a2b3c4 »), null si inconnues. */
    @Volatile
    var espBoard: String? = null

    @Volatile
    var espVersion: String? = null

    /** Mode d'affichage de la vitesse annoncé par l'ESP32 (0..3), -1 si inconnu (ancien firmware). */
    @Volatile
    var espSpeedMode = -1

    /** Mise à jour du firmware par Bluetooth : progression en %, -1 si aucune en cours. */
    @Volatile
    var otaProgress = -1

    /** Résultat de la dernière mise à jour (vide si aucune). */
    @Volatile
    var otaStatus = ""

    // ---- Diagnostic (affiché dans l'appli, pour vérifier ce qui est reçu de Google Maps et envoyé à l'ESP32)

    /** Texte brut de la dernière notification Google Maps et ce qui en a été compris. */
    @Volatile
    var lastRaw: String = "Aucune notification de guidage Google Maps ou Waze reçue."

    @Volatile
    var lastRawTime = 0L

    /** Image du carrefour telle que reçue de Google Maps. */
    @Volatile
    var lastIconBitmap: Bitmap? = null

    /** Relevé complet de la dernière notification de guidage (tous ses champs et textes affichés). */
    @Volatile
    var lastDump: String = ""

    /** Images trouvées dans l'affichage de la notification (flèche principale, « puis »…). */
    @Volatile
    var lastViewImages: List<Bitmap> = emptyList()

    @Volatile
    var bleStatus: String = "Service arrêté"

    // ---- Lecture de l'écran de Google Maps (service d'accessibilité, facultatif)

    @Volatile
    var screenReaderOn = false

    /** Éléments affichés par Maps : type, identifiant, texte, description, position et taille. */
    @Volatile
    var screenDump: String = ""

    @Volatile
    var screenDumpTime = 0L

    /** Dernier relevé de l'écran de Maps ou de Waze (horloge elapsedRealtime). */
    @Volatile
    var screenDumpElapsed = 0L

    /** Le service s'est arrêté seul (Maps / Waze fermé) : l'écran de l'appli se ferme aussi. */
    @Volatile
    var autoStopped = false

    /** Haut de l'écran de Maps, réduit, pour situer les flèches de voies. */
    @Volatile
    var screenShot: Bitmap? = null

    /** Indication « puis » lue à l'écran de Maps (« Puis Prendre vers A8 complètement à gauche »), vide sinon. */
    @Volatile
    var thenText: String = ""

    /** Petite flèche « puis » découpée à l'écran de Maps (blanche sur fond transparent). */
    @Volatile
    var thenBitmap: Bitmap? = null

    /** Dernière lecture de l'écran de Maps (le « puis » n'est fiable que si Maps est affiché). */
    @Volatile
    var screenSeen = 0L

    /** Flèches de voies découpées à l'écran de Maps (blanc = voie conseillée, gris = autre), null sinon. */
    @Volatile
    var lanesBitmap: Bitmap? = null

    fun onLanes(bitmap: Bitmap?) {
        lanesBitmap = bitmap
        service?.sendThen()
    }

    fun onThen(text: String, bitmap: Bitmap?) {
        thenText = text
        thenBitmap = bitmap
        service?.sendThen()
    }

    /** Limitation de vitesse lue à l'écran de Maps / Waze (km/h), 0 si aucune. */
    @Volatile
    var speedLimit = 0

    /** Dernière lecture de la limitation (elle n'est valable que si l'appli est à l'écran). */
    @Volatile
    var speedLimitTime = 0L

    fun onSpeedLimit(limit: Int?) {
        val v = limit ?: 0
        speedLimitTime = android.os.SystemClock.elapsedRealtime()
        if (v == speedLimit) return
        speedLimit = v
        service?.sendData()
    }

    /**
     * Limitation à afficher, si elle a été lue il y a peu (Maps ou Waze à l'écran), avec ou sans guidage :
     * le mode « limitation seule » de l'indicateur l'affiche même sans itinéraire.
     */
    fun currentSpeedLimit(): Int =
        if (android.os.SystemClock.elapsedRealtime() - speedLimitTime < 20_000) speedLimit else 0

    /** Appli qui guide en ce moment (Google Maps ou Waze), null sans guidage. */
    @Volatile
    var source: String? = null
        private set

    /**
     * Nouvelle indication de [pkg]. Si l'autre appli guidait jusque-là, on bascule sur celle-ci :
     * c'est la détection automatique (aucun réglage).
     */
    fun onNav(update: NavUpdate, pkg: String = Protocol.MAPS_PACKAGE) {
        if (source != null && source != pkg) {
            // Le « puis » et les voies venaient de l'autre appli.
            thenText = ""
            thenBitmap = null
            lanesBitmap = null
            service?.sendThen()
        }
        source = pkg
        lastNav = update
        service?.sendNav(update)
    }

    /** Données de trajet de Google Maps (écran data de l'ESP32). */
    @Volatile
    var mapsInfo: MapsInfo? = null

    fun onMapsInfo(info: MapsInfo, pkg: String = Protocol.MAPS_PACKAGE) {
        if (source != null && source != pkg) return
        mapsInfo = info
        service?.sendData()
    }

    /** Fin du guidage de [pkg] ; ignorée si c'est l'autre appli qui guide. */
    fun onNavEnded(pkg: String = Protocol.MAPS_PACKAGE) {
        if (lastNav == null || (source != null && source != pkg)) return
        lastNav = null
        source = null
        mapsInfo = null
        service?.sendNavEnd()
    }
}

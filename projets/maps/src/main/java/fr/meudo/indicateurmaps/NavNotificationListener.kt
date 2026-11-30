package fr.meudo.indicateurmaps

import android.app.Notification
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.RemoteViews
import android.widget.TextView

data class NavUpdate(
    val dist: String,
    val unit: String,
    val meters: Int,
    val icon: EncodedIcon?,
    val exit: String = "",  // numéro de sortie d'autoroute ("12", "24a")
    val road: String = "",  // numéro de la route à emprunter ("A61", "D820")
)

/**
 * Lit la notification de guidage de Google Maps ou de Waze (rien de payant : seule la notification
 * affichée par l'appli est lue, aucune API n'est appelée). L'appli qui guide est détectée toute seule.
 * Titre / texte contiennent la distance ("350 m", "1,2 km") et l'instruction ;
 * la grande icône est l'image du carrefour telle qu'affichée dans le bandeau de Maps.
 */
class NavNotificationListener : NotificationListenerService() {

    private var lastIconHash = 0
    private var lastIconSize = 0
    private var lastIcon: EncodedIcon? = null

    /** Vrai tant que la notification Waze contient une distance (Waze guide). */
    private var wazeGuiding = false

    override fun onListenerConnected() {
        // Guidage déjà en cours au moment où le service démarre
        activeNotifications?.filter { it.packageName in Protocol.NAV_PACKAGES }?.forEach { handle(it) }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName in Protocol.NAV_PACKAGES) handle(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        val pkg = sbn.packageName
        if (pkg in Protocol.NAV_PACKAGES && isNavigation(sbn.notification)) {
            if (pkg == Protocol.WAZE_PACKAGE) wazeGuiding = false
            NavBridge.onNavEnded(pkg)
        }
    }

    // Google Maps marque sa notification de guidage « navigation » ou « permanente » selon les versions.
    private fun isNavigation(n: Notification): Boolean =
        n.category == Notification.CATEGORY_NAVIGATION ||
            (n.flags and Notification.FLAG_ONGOING_EVENT) != 0

    private fun handle(sbn: StatusBarNotification) {
        val pkg = sbn.packageName
        val app = Protocol.appName(pkg)
        val waze = pkg == Protocol.WAZE_PACKAGE
        val n = sbn.notification
        if (!isNavigation(n)) return
        val extras = n.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val big = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val sub = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty()

        dumpNotification(n, app)
        val distance = DistanceParser.parse(title) ?: DistanceParser.parse(text) ?: DistanceParser.parse(big)
        val raw = "Appli : $app\nTitre : « $title »\nTexte : « $text »\nTexte long : « $big »" +
            (if (sub.isNotEmpty()) "\nSous-texte : « $sub »" else "")
        NavBridge.lastRawTime = System.currentTimeMillis()
        if (distance == null) {
            Log.d(TAG, "Notification $app sans distance ignorée : '$title' / '$text'")
            NavBridge.lastRaw = "$raw\n→ Aucune distance trouvée : notification ignorée."
            // Waze garde sa notification après le guidage (« Waze est en cours d'exécution ») :
            // plus de distance = fin du guidage.
            if (waze && wazeGuiding) {
                wazeGuiding = false
                if (!WazeScreen.guiding()) NavBridge.onNavEnded(pkg)
            }
            return
        }
        if (waze) {
            wazeGuiding = true
            WazeScreen.notifNav = android.os.SystemClock.elapsedRealtime()
        }

        // L'instruction ("Prendre la sortie 12 vers A61") est dans le texte qui ne contient pas la distance.
        val instruction = listOf(title, text, big).joinToString("  ")
        val large = largeIconBitmap(n)
        // Waze : sa grande icône peut être son logo ; si ce n'est pas une flèche, on dessine la
        // flèche d'après le texte de l'instruction.
        val drawn: ManeuverArrow.Kind? =
            if (waze && (large == null || !ManeuverArrow.looksLikeArrow(large))) ManeuverArrow.kind(instruction) else null
        val bitmap: Bitmap? = when {
            drawn != null -> ManeuverArrow.draw(drawn)
            waze && large != null && !ManeuverArrow.looksLikeArrow(large) -> null
            else -> large
        }
        if (bitmap != null) NavBridge.lastIconBitmap = bitmap
        val icon = iconFor(bitmap, drawn?.let { "${it.javaClass.simpleName}:${it.label}" })
        val exit = RouteInfoParser.exitNumber(instruction).orEmpty()
        val road = RouteInfoParser.roadNumber(instruction).orEmpty()
        NavBridge.lastRaw = buildString {
            append(raw)
            append("\n→ Distance : ${distance.value} ${distance.unit}")
            append("\n→ Sortie : ${exit.ifEmpty { "aucune" }}")
            append("\n→ Route : ${road.ifEmpty { "aucune" }}")
            append("\n→ Flèche : ")
            append(when {
                drawn != null -> "dessinée d'après le texte (${drawn.label})"
                bitmap != null -> "${bitmap.width}×${bitmap.height} px"
                else -> "absente"
            })
        }
        NavBridge.onNav(NavUpdate(distance.value, distance.unit, distance.meters, icon, exit, road), pkg)
        val texts = ArrayList<String>()
        for (key in listOf(
            Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_BIG_TEXT,
            Notification.EXTRA_SUB_TEXT, Notification.EXTRA_INFO_TEXT, Notification.EXTRA_SUMMARY_TEXT,
        )) extras.getCharSequence(key)?.let { texts += it.toString() }
        extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.forEach { texts += it.toString() }
        val info = TripParser.parse(texts, "${distance.value} ${distance.unit}")
        // Waze : temps et distance restants souvent absents de la notification, lus à l'écran si possible.
        NavBridge.onMapsInfo(if (waze) WazeScreen.completeTrip(info) else info, pkg)
    }

    /** Encode l'image pour l'ESP32 seulement si elle a changé. [drawnKey] : flèche dessinée par l'appli. */
    private fun iconFor(bitmap: Bitmap?, drawnKey: String?): EncodedIcon? {
        if (bitmap == null) return lastIcon
        val hash = drawnKey?.hashCode() ?: bitmapHash(bitmap)
        val size = NavBridge.iconSize
        if (hash != lastIconHash || size != lastIconSize || lastIcon == null) {
            lastIconHash = hash
            lastIconSize = size
            lastIcon = IconEncoder.encode(bitmap, size)
        }
        return lastIcon
    }

    // Diagnostic : relève tout ce que contient la notification (champs, textes et images de son
    // affichage), pour savoir où Google Maps place des informations comme la manœuvre « puis ».
    private fun dumpNotification(n: Notification, app: String) {
        val lines = arrayListOf("Appli : $app")
        val extras = n.extras
        for (key in extras.keySet().sorted()) {
            @Suppress("DEPRECATION")
            val v = extras.get(key) ?: continue
            val shown = when (v) {
                is CharSequence, is Number, is Boolean -> v.toString()
                is Array<*> -> v.joinToString(" | ") { it?.toString().orEmpty() }
                else -> "(${v.javaClass.simpleName})"
            }
            lines += "${key.removePrefix("android.")} = ${shown.take(160)}"
        }
        n.actions?.forEach { lines += "action = ${it.title}" }
        val images = ArrayList<Bitmap>()
        @Suppress("DEPRECATION")
        val views = listOfNotNull(
            "affichage" to n.contentView, "affichage étendu" to n.bigContentView,
        ).filter { it.second != null }
        for ((label, rv) in views) {
            val texts = ArrayList<String>()
            try {
                val v = (rv as RemoteViews).apply(this, FrameLayout(this))
                collectViews(v, texts, images)
            } catch (e: Exception) {
                texts += "illisible (${e.javaClass.simpleName})"
            }
            lines += "$label : ${texts.joinToString(" | ")}"
        }
        NavBridge.lastDump = lines.joinToString("\n")
        NavBridge.lastViewImages = images.take(4)
    }

    private fun collectViews(v: View, texts: MutableList<String>, images: MutableList<Bitmap>) {
        if (v.visibility != View.VISIBLE) return
        when (v) {
            is TextView -> v.text?.toString()?.takeIf { it.isNotBlank() }?.let { texts += it }
            is ImageView -> v.drawable?.takeIf { it.intrinsicWidth > 8 && it.intrinsicHeight > 8 }?.let {
                images += drawableToBitmap(it)
                texts += "[image ${it.intrinsicWidth}×${it.intrinsicHeight}]"
            }
            is ViewGroup -> for (i in 0 until v.childCount) collectViews(v.getChildAt(i), texts, images)
        }
    }

    private fun largeIconBitmap(n: Notification): Bitmap? {
        try {
            val drawable: Drawable? = n.getLargeIcon()?.loadDrawable(this)
            if (drawable != null) return drawableToBitmap(drawable)
        } catch (e: Exception) {
            Log.w(TAG, "Grande icône illisible", e)
        }
        @Suppress("DEPRECATION")
        return if (Build.VERSION.SDK_INT >= 33) {
            n.extras.getParcelable(Notification.EXTRA_LARGE_ICON, Bitmap::class.java)
        } else {
            n.extras.getParcelable(Notification.EXTRA_LARGE_ICON) as? Bitmap
        }
    }

    private fun drawableToBitmap(d: Drawable): Bitmap {
        if (d is BitmapDrawable && d.bitmap != null) return d.bitmap
        val w = if (d.intrinsicWidth > 0) d.intrinsicWidth else Protocol.ICON_SIZE
        val h = if (d.intrinsicHeight > 0) d.intrinsicHeight else Protocol.ICON_SIZE
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, w, h)
        d.draw(Canvas(b))
        return b
    }

    private fun bitmapHash(b: Bitmap): Int {
        val w = b.width
        val h = b.height
        val row = IntArray(w)
        var hash = w * 31 + h
        // échantillonnage : suffisant pour détecter un changement d'icône
        for (y in 0 until h step 3) {
            b.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w step 3) hash = hash * 31 + row[x]
        }
        return hash
    }

    companion object {
        private const val TAG = "MapsListener"
    }
}

data class Distance(val value: String, val unit: String, val meters: Int)

object DistanceParser {
    private val regex = Regex("""(\d+(?:[.,]\d+)?)\s*(km|m|mi|ft|yd)(?![\p{L}])""", RegexOption.IGNORE_CASE)

    fun parse(s: String): Distance? {
        // espaces insécables
        val clean = s.replace(' ', ' ').replace(' ', ' ')
        val m = regex.find(clean) ?: return null
        val value = m.groupValues[1]
        val unit = m.groupValues[2].lowercase()
        val v = value.replace(',', '.').toDoubleOrNull() ?: return null
        val meters = when (unit) {
            "km" -> v * 1000
            "mi" -> v * 1609.34
            "ft" -> v * 0.3048
            "yd" -> v * 0.9144
            else -> v
        }
        return Distance(value, unit, meters.toInt())
    }
}

/** Extrait le numéro de sortie et le numéro de route de l'instruction de guidage. */
object RouteInfoParser {
    // "sortie 12", "Sortie n° 24a", "exit 7B", "Ausfahrt 3", "salida 21", "uscita 5"
    private val exitRegex = Regex(
        """(?i)\b(?:sortie|exit|ausfahrt|salida|uscita|afrit)\s*(?:n°|no\.?|nº)?\s*(\d{1,3}[a-z]?)\b"""
    )

    // A61, N 20, D820, RN7, E80, M20, C3, US-101, I-95. Majuscules obligatoires pour éviter les faux positifs.
    private val roadRegex = Regex("""\b(RN|RD|RM|US|SR|[ANDEMCBLIR])[ -]?(\d{1,4}[a-z]?)\b""")

    // Mots qui précèdent la route qu'on va emprunter
    private val towardRegex = Regex("""(?i)\b(?:vers|sur|dans|direction|onto|toward|towards|on|auf|nach|hacia|por|verso)\b""")

    fun exitNumber(s: String): String? = exitRegex.find(normalize(s))?.groupValues?.get(1)?.uppercase()

    fun roadNumber(s: String): String? {
        val clean = normalize(s)
        val all = roadRegex.findAll(clean).toList()
        if (all.isEmpty()) return null
        // Priorité à la première route citée après "vers", "sur", "direction"…
        val after = towardRegex.findAll(clean).map { it.range.first }.toList()
        val chosen = all.firstOrNull { m -> after.any { it < m.range.first } } ?: all.first()
        return chosen.value.replace(" ", "").uppercase()  // "N 124" -> "N124", "I-95" reste "I-95"
    }

    private fun normalize(s: String) = s.replace('\u00A0', ' ').replace('\u202F', ' ')
}

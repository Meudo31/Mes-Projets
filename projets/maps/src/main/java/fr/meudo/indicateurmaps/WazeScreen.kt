package fr.meudo.indicateurmaps

import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Lecture de l'écran de Waze (service d'accessibilité) : distance, instruction et données de trajet
 * affichées par Waze, utilisées quand sa notification ne les contient pas. Les éléments sont
 * repérés par leur texte et leur position (bandeau du haut, barre du bas), pas par des
 * identifiants internes de Waze qui changent d'une version à l'autre.
 */
object WazeScreen {

    private val distanceOnly = Regex("""^\s*\d+(?:[.,]\d+)?\s*(?:m|km|mi|ft|yd)\s*$""", RegexOption.IGNORE_CASE)

    /** Dernière indication venue de la notification Waze (elle prime sur l'écran). */
    @Volatile
    var notifNav = 0L

    @Volatile
    private var screenNav = 0L

    @Volatile
    private var lastSeenNoNav = 0L

    @Volatile
    private var trip: MapsInfo? = null

    @Volatile
    private var tripTime = 0L

    /** Ce qui a été compris du dernier écran Waze, pour le Diagnostic. */
    @Volatile
    var summary = ""

    private var lastKindKey = ""
    private var lastIcon: EncodedIcon? = null
    private var lastIconSize = 0

    /** Vrai si l'écran de Waze montrait un guidage il y a peu. */
    fun guiding() = SystemClock.elapsedRealtime() - screenNav < 10_000

    private class Item(val text: String, val box: Rect)

    fun read(root: AccessibilityNodeInfo) {
        val now = SystemClock.elapsedRealtime()
        val screen = Rect().also { root.getBoundsInScreen(it) }
        if (screen.height() <= 0) return
        val items = ArrayList<Item>()
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 40 || items.size > 300) return
            if (n.isVisibleToUser) {
                val t = n.text?.toString()?.trim().orEmpty()
                val d = n.contentDescription?.toString()?.trim().orEmpty()
                val r = Rect().also { n.getBoundsInScreen(it) }
                if (t.isNotEmpty()) items += Item(t, r)
                if (d.isNotEmpty() && d != t) items += Item(d, r)
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
        }
        walk(root, 0)
        val clean = items.map { Item(it.text.replace(' ', ' ').replace(' ', ' '), it.box) }

        // Bandeau du haut : la distance seule (« 300 m ») la plus haute, et les textes voisins.
        val topLimit = screen.top + screen.height() * 2 / 5
        val dist = clean.filter { it.box.top < topLimit && distanceOnly.matches(it.text) }.minByOrNull { it.box.top }
        // Barre du bas : heure d'arrivée, temps et distance restants.
        val bottomLimit = screen.bottom - screen.height() * 2 / 5
        val bottom = clean.filter { it.box.top >= bottomLimit }.map { it.text }
        if (bottom.isNotEmpty()) {
            val t = TripParser.parse(bottom, null)
            if (t.eta.isNotEmpty() || t.leftTime.isNotEmpty() || t.leftDist.isNotEmpty()) {
                trip = t
                tripTime = now
            }
        }

        if (dist == null) {
            summary = "Pas de distance repérée dans le haut de l'écran de Waze."
            // Waze affiché sans bandeau de guidage pendant quelques secondes : guidage terminé.
            if (lastSeenNoNav == 0L) lastSeenNoNav = now
            if (guiding() && now - lastSeenNoNav > 5000 && now - notifNav > 10_000) {
                screenNav = 0
                NavBridge.onNavEnded(Protocol.WAZE_PACKAGE)
            }
            return
        }
        lastSeenNoNav = 0
        val d = DistanceParser.parse(dist.text) ?: return
        val band = dist.box.height().coerceAtLeast(1) * 4
        val instruction = clean
            .filter { it !== dist && it.box.top < topLimit && it.box.top < dist.box.bottom + band && !distanceOnly.matches(it.text) }
            .map { it.text }.distinct().joinToString("  ")
        val kind = ManeuverArrow.kind(instruction)
        summary = "Distance : ${d.value} ${d.unit}\nInstruction : « $instruction »\nFlèche dessinée : ${kind?.label ?: "aucune (texte non compris)"}" +
            (trip?.let { "\nTrajet : arrivée ${it.eta.ifEmpty { "?" }}, reste ${it.leftTime.ifEmpty { "?" }} · ${it.leftDist.ifEmpty { "?" }}" } ?: "")
        screenNav = now
        // La notification de Waze, quand elle donne la distance, reste la source principale.
        if (now - notifNav < 5000) return

        val size = NavBridge.iconSize
        val key = kind?.let { "${it.javaClass.simpleName}:${it.label}" } ?: ""
        if (kind != null && (key != lastKindKey || size != lastIconSize || lastIcon == null)) {
            val bmp = ManeuverArrow.draw(kind)
            NavBridge.lastIconBitmap = bmp
            lastIcon = IconEncoder.encode(bmp, size)
            lastKindKey = key
            lastIconSize = size
        }
        val exit = RouteInfoParser.exitNumber(instruction).orEmpty()
        val road = RouteInfoParser.roadNumber(instruction).orEmpty()
        NavBridge.onNav(NavUpdate(d.value, d.unit, d.meters, if (kind != null) lastIcon else null, exit, road), Protocol.WAZE_PACKAGE)
        val t = trip
        NavBridge.onMapsInfo(
            MapsInfo(instruction, t?.eta.orEmpty(), t?.leftTime.orEmpty(), t?.leftDist.orEmpty(), listOf(instruction) + bottom.take(3)),
            Protocol.WAZE_PACKAGE,
        )
    }

    /** Complète les données de trajet de la notification Waze avec celles lues à l'écran (récentes). */
    fun completeTrip(info: MapsInfo): MapsInfo {
        val t = trip ?: return info
        if (SystemClock.elapsedRealtime() - tripTime > 60_000) return info
        return info.copy(
            eta = info.eta.ifEmpty { t.eta },
            leftTime = info.leftTime.ifEmpty { t.leftTime },
            leftDist = info.leftDist.ifEmpty { t.leftDist },
        )
    }
}

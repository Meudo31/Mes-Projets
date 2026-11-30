package fr.meudo.indicateurmaps

import android.view.accessibility.AccessibilityNodeInfo

/**
 * Limitation de vitesse affichée à l'écran par Google Maps ou Waze (lue par le service
 * d'accessibilité) : élément dont l'identifiant parle de « speed limit », ou texte /
 * description du genre « Limitation de vitesse : 50 km/h ».
 */
object SpeedLimit {
    private val idRegex = Regex("""speed_?limit""", RegexOption.IGNORE_CASE)
    private val number = Regex("""\b(\d{1,3})\b""")
    private val worded = listOf(
        Regex("""(?i)(?:limit\w*|vitesse\s+max\w*|tempolimit|höchstgeschwindigkeit|velocidad\s+máxima)\D{0,40}?\b(\d{1,3})\b"""),
        Regex("""(?i)\b(\d{1,3})\s*(?:km/h|mph)?\s*(?:de\s+)?(?:limit\w*|max\w*)"""),
    )

    private fun valid(v: Int?) = v != null && v in 5..150 && v % 5 == 0

    /** Limitation lue à l'écran (km/h), null si aucune n'est affichée. */
    fun find(root: AccessibilityNodeInfo): Int? {
        var found: Int? = null
        var count = 0
        fun texts(n: AccessibilityNodeInfo, out: MutableList<String>, depth: Int) {
            if (depth > 4) return
            n.text?.let { out += it.toString() }
            n.contentDescription?.let { out += it.toString() }
            for (i in 0 until n.childCount) n.getChild(i)?.let { texts(it, out, depth + 1) }
        }
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (found != null || depth > 60 || ++count > 3000) return
            if (n.isVisibleToUser) {
                val id = n.viewIdResourceName.orEmpty()
                if (idRegex.containsMatchIn(id)) {
                    val all = ArrayList<String>().also { texts(n, it, 0) }
                    found = all.firstNotNullOfOrNull { t -> number.findAll(t).map { it.groupValues[1].toIntOrNull() }.firstOrNull { valid(it) } }
                    if (found != null) return
                }
                for (t in listOfNotNull(n.contentDescription?.toString(), n.text?.toString())) {
                    for (r in worded) {
                        val v = r.find(t)?.groupValues?.get(1)?.toIntOrNull()
                        if (valid(v)) { found = v; return }
                    }
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
        }
        walk(root, 0)
        return found
    }
}

package fr.meudo.indicateurmaps

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import java.text.Normalizer
import kotlin.math.cos
import kotlin.math.sin

/**
 * Flèche de manœuvre dessinée par l'appli à partir du texte de l'instruction
 * (« Tournez à droite », « Au rond-point, prenez la 2e sortie »…), pour les applis de guidage
 * qui ne fournissent pas l'image du carrefour (Waze). Blanc = trajectoire, gris = rond-point.
 */
object ManeuverArrow {

    sealed class Kind(val label: String) {
        /** Angle de sortie en degrés : 0 = tout droit, + = à droite, - = à gauche. */
        class Turn(val angle: Float, label: String) : Kind(label)
        class Keep(val right: Boolean) : Kind(if (right) "rester à droite" else "rester à gauche")
        class UTurn(val right: Boolean) : Kind("demi-tour")
        class Roundabout(val exit: Int, val angle: Float) : Kind("rond-point, sortie $exit")
        object Arrive : Kind("arrivée")
    }

    private val ordinals = listOf(
        "premiere" to 1, "deuxieme" to 2, "seconde" to 2, "troisieme" to 3, "quatrieme" to 4,
        "cinquieme" to 5, "sixieme" to 6, "first" to 1, "second" to 2, "third" to 3, "fourth" to 4,
        "fifth" to 5, "sixth" to 6,
    )
    private val exitNumber = Regex("""\b(\d)\s*(?:e|eme|ere|re|er|st|nd|rd|th)\b""")

    /** Manœuvre comprise dans l'instruction, null si le texte n'en décrit aucune. */
    fun kind(instruction: String): Kind? {
        val s = Normalizer.normalize(instruction.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
        if (s.isBlank()) return null
        val left = Regex("""\b(gauche|left)\b""").containsMatchIn(s)
        val right = Regex("""\b(droite|right)\b""").containsMatchIn(s)
        val straight = Regex("""tout droit|straight|continuez|continue|poursuivez""").containsMatchIn(s)
        val slight = Regex("""legerement|slight|bear""").containsMatchIn(s)
        val sharp = Regex("""fortement|completement|sharp""").containsMatchIn(s)
        return when {
            Regex("""arriv|destination""").containsMatchIn(s) -> Kind.Arrive
            Regex("""rond-?point|giratoire|roundabout|rotary""").containsMatchIn(s) -> {
                val n = exitNumber.find(s)?.groupValues?.get(1)?.toIntOrNull()
                    ?: ordinals.firstOrNull { s.contains(it.first) }?.second
                // Sans numéro, on se fie au sens indiqué ; sinon sorties supposées à 90° (carrefour en croix).
                val exit = n ?: when {
                    right -> 1
                    left -> 3
                    else -> 2
                }
                val angle = when {
                    n == null && slight && right -> 45f
                    n == null && slight && left -> -45f
                    else -> (exit.coerceIn(1, 4) - 2) * -90f + 0f
                }
                // 4e sortie et plus : presque un demi-tour, on ressort juste à gauche de l'entrée.
                Kind.Roundabout(exit, if (exit >= 4) -150f else angle)
            }
            Regex("""demi-?tour|u-?turn|faites demi""").containsMatchIn(s) -> Kind.UTurn(right && !left)
            Regex("""restez|serrez|gardez|keep""").containsMatchIn(s) && (left || right) -> Kind.Keep(right && !left)
            Regex("""sortie|exit|bretelle|ramp""").containsMatchIn(s) && !Regex("""quittez""").containsMatchIn(s) ->
                Kind.Keep(!left)
            sharp && right -> Kind.Turn(135f, "fortement à droite")
            sharp && left -> Kind.Turn(-135f, "fortement à gauche")
            slight && right -> Kind.Turn(45f, "légèrement à droite")
            slight && left -> Kind.Turn(-45f, "légèrement à gauche")
            right && !left -> Kind.Turn(90f, "à droite")
            left && !right -> Kind.Turn(-90f, "à gauche")
            straight -> Kind.Turn(0f, "tout droit")
            else -> null
        }
    }

    fun draw(kind: Kind, size: Int = 288): Bitmap {
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val u = size / 288f
        val stroke = 34f * u
        val white = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = stroke
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.BUTT
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
        val grey = Paint(white).apply { color = Color.rgb(128, 128, 128); strokeWidth = stroke * 0.6f }
        val cx = size / 2f

        /** Trait jusqu'à (x, y) puis pointe de flèche orientée selon [deg] (0 = vers le haut). */
        fun head(x: Float, y: Float, deg: Float) {
            val a = Math.toRadians(deg.toDouble())
            val dx = sin(a).toFloat()
            val dy = -cos(a).toFloat()
            val len = 62f * u
            val half = 50f * u
            val p = Path()
            p.moveTo(x + dx * len, y + dy * len)
            p.lineTo(x - dy * half, y + dx * half)
            p.lineTo(x + dy * half, y - dx * half)
            p.close()
            c.drawPath(p, fill)
        }

        when (kind) {
            is Kind.Turn -> {
                val jy = if (kind.angle == 0f) 150f * u else 170f * u
                val arm = if (kind.angle == 0f) 40f * u else 78f * u
                val a = Math.toRadians(kind.angle.toDouble())
                val ex = cx + sin(a).toFloat() * arm
                val ey = jy - cos(a).toFloat() * arm
                val p = Path().apply { moveTo(cx, size - 12f * u); lineTo(cx, jy); lineTo(ex, ey) }
                c.drawPath(p, white)
                head(ex, ey, kind.angle)
            }
            is Kind.Keep -> {
                // Bifurcation : branche grise d'un côté, trajectoire blanche de l'autre.
                val side = if (kind.right) 1f else -1f
                val jy = 175f * u
                val other = Path().apply { moveTo(cx, jy); lineTo(cx - side * 55f * u, jy - 70f * u); lineTo(cx - side * 55f * u, 40f * u) }
                c.drawPath(other, grey)
                val p = Path().apply {
                    moveTo(cx, size - 12f * u); lineTo(cx, jy); lineTo(cx + side * 55f * u, jy - 70f * u); lineTo(cx + side * 55f * u, 90f * u)
                }
                c.drawPath(p, white)
                head(cx + side * 55f * u, 90f * u, 0f)
            }
            is Kind.UTurn -> {
                // En France on fait demi-tour par la gauche : montée à droite, redescente à gauche.
                val side = if (kind.right) -1f else 1f
                val r = 52f * u
                val x1 = cx + side * r
                val x2 = cx - side * r
                val top = 100f * u
                val p = Path().apply {
                    moveTo(x1, size - 12f * u); lineTo(x1, top)
                    arcTo(RectF(cx - r, top - r, cx + r, top + r), if (side > 0) 0f else 180f, if (side > 0) -180f else 180f)
                    lineTo(x2, 170f * u)
                }
                c.drawPath(p, white)
                head(x2, 170f * u, 180f)
            }
            is Kind.Roundabout -> {
                val cy = 140f * u
                val r = 58f * u
                c.drawCircle(cx, cy, r, grey)
                // Sens antihoraire (circulation à droite) : on entre par le bas et on tourne par la droite.
                val exitDeg = kind.angle  // 0 = haut, 90 = droite, -90 = gauche, -150 = presque demi-tour
                val canvasExit = exitDeg - 90f  // angle Canvas (0 = droite, -90 = haut)
                var sweep = canvasExit - 90f
                while (sweep > -10f) sweep -= 360f
                val p = Path().apply {
                    moveTo(cx, size - 12f * u); lineTo(cx, cy + r)
                    arcTo(RectF(cx - r, cy - r, cx + r, cy + r), 90f, sweep)
                }
                val a = Math.toRadians(exitDeg.toDouble())
                val sx = cx + sin(a).toFloat() * r
                val sy = cy - cos(a).toFloat() * r
                val ex = cx + sin(a).toFloat() * (r + 34f * u)
                val ey = cy - cos(a).toFloat() * (r + 34f * u)
                p.lineTo(sx, sy)
                p.lineTo(ex, ey)
                c.drawPath(p, white)
                head(ex, ey, exitDeg)
            }
            Kind.Arrive -> {
                // Drapeau d'arrivée : mât et fanion.
                val pole = Paint(white).apply { strokeWidth = stroke * 0.7f }
                c.drawLine(cx - 60f * u, size - 20f * u, cx - 60f * u, 40f * u, pole)
                val flag = Path().apply {
                    moveTo(cx - 60f * u, 40f * u); lineTo(cx + 80f * u, 85f * u); lineTo(cx - 60f * u, 130f * u); close()
                }
                c.drawPath(flag, fill)
            }
        }
        return b
    }

    /**
     * Vrai si l'image ressemble à une flèche de guidage (blanche / grise / noire) plutôt qu'à un
     * logo coloré : Waze peut mettre son logo comme grande icône de notification.
     */
    fun looksLikeArrow(b: Bitmap): Boolean {
        val w = b.width
        val h = b.height
        if (w < 16 || h < 16) return false
        val px = IntArray(w * h)
        b.getPixels(px, 0, w, 0, 0, w, h)
        var opaque = 0
        var colored = 0
        for (p in px) {
            if ((p ushr 24) < 128) continue
            opaque++
            val r = p shr 16 and 0xFF
            val g = p shr 8 and 0xFF
            val bl = p and 0xFF
            if (maxOf(r, g, bl) - minOf(r, g, bl) > 60) colored++
        }
        return opaque > 0 && colored * 4 < opaque
    }
}

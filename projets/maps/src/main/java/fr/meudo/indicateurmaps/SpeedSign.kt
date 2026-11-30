package fr.meudo.indicateurmaps

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/**
 * Limitation de vitesse lue dans une capture de l'écran de Maps ou de Waze, quand elle n'est pas
 * exposée en texte : on cherche le panneau (anneau rouge, disque blanc), on le découpe et on lit son
 * nombre avec la reconnaissance de texte de ML Kit (modèle intégré à l'appli, sans Internet).
 */
object SpeedSign {
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var busy = false

    /** Dernier panneau découpé et dernier texte lu, pour le Diagnostic. */
    @Volatile var lastCrop: Bitmap? = null
    @Volatile var status = "pas encore de capture"

    private fun red(c: Int): Boolean {
        val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
        return r >= 160 && g <= 120 && b <= 120 && r - g >= 80 && r - b >= 60
    }

    private fun light(c: Int) = minOf(Color.red(c), Color.green(c), Color.blue(c)) >= 185

    /**
     * Cherche le panneau dans la capture `shot` (à appeler pendant que la capture est valide) ;
     * `done` reçoit la limitation (km/h) ou null, sur le fil principal.
     */
    fun detect(shot: Bitmap, done: (Int?) -> Unit) {
        if (busy) return
        val crop = findSign(shot)
        if (crop == null) {
            status = "aucun panneau rouge et blanc trouvé à l'écran"
            done(null)
            return
        }
        lastCrop = crop
        busy = true
        recognizer.process(InputImage.fromBitmap(crop, 0))
            .addOnSuccessListener { text ->
                val raw = text.text.replace('O', '0').replace('o', '0')
                val v = Regex("""\d{2,3}""").findAll(raw).mapNotNull { it.value.toIntOrNull() }
                    .firstOrNull { it in 5..150 && it % 5 == 0 }
                status = "panneau trouvé, texte lu : « ${text.text.replace('\n', ' ')} » → ${v ?: "?"}"
                busy = false
                main.post { done(v) }
            }
            .addOnFailureListener { e ->
                status = "panneau trouvé, lecture impossible (${e.message})"
                busy = false
                main.post { done(null) }
            }
    }

    /** Intérieur du panneau (disque blanc) découpé dans la capture, agrandi pour la lecture ; null si absent. */
    private fun findSign(shot: Bitmap): Bitmap? {
        val scale = 270f / shot.width
        val w = 270
        val h = (shot.height * scale).toInt()
        if (h < 50) return null
        val small = Bitmap.createScaledBitmap(shot, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        small.recycle()
        val isRed = BooleanArray(w * h) { red(px[it]) }
        val seen = BooleanArray(w * h)
        val stack = IntArray(w * h)
        var best: IntArray? = null  // minX, minY, maxX, maxY
        var bestSize = 0
        for (start in 0 until w * h) {
            if (!isRed[start] || seen[start]) continue
            // Composante connexe de pixels rouges
            var sp = 0
            stack[sp++] = start
            seen[start] = true
            var n = 0
            var minX = w; var minY = h; var maxX = 0; var maxY = 0
            while (sp > 0) {
                val i = stack[--sp]
                n++
                val x = i % w; val y = i / w
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
                if (x > 0 && isRed[i - 1] && !seen[i - 1]) { seen[i - 1] = true; stack[sp++] = i - 1 }
                if (x < w - 1 && isRed[i + 1] && !seen[i + 1]) { seen[i + 1] = true; stack[sp++] = i + 1 }
                if (y > 0 && isRed[i - w] && !seen[i - w]) { seen[i - w] = true; stack[sp++] = i - w }
                if (y < h - 1 && isRed[i + w] && !seen[i + w]) { seen[i + w] = true; stack[sp++] = i + w }
            }
            val bw = maxX - minX + 1
            val bh = maxY - minY + 1
            if (n < 25 || bw < 12 || bw > 130 || bw * 4 < bh * 3 || bh * 4 < bw * 3) continue
            val fill = n.toFloat() / (bw * bh)
            if (fill < 0.12f || fill > 0.65f) continue  // un anneau, pas un disque plein ni un trait
            // Le centre doit être surtout clair (disque blanc, chiffres noirs)
            val cx = (minX + maxX) / 2; val cy = (minY + maxY) / 2
            val ir = bw / 4
            var lightN = 0; var total = 0
            for (y in cy - ir..cy + ir) for (x in cx - ir..cx + ir) {
                if (x !in 0 until w || y !in 0 until h) continue
                total++
                if (light(px[y * w + x])) lightN++
            }
            if (total == 0 || lightN < total * 0.3f) continue
            if (bw > bestSize) { bestSize = bw; best = intArrayOf(minX, minY, maxX, maxY) }
        }
        val b = best ?: return null
        // Retour à la pleine résolution, sans l'anneau rouge
        val inset = (b[2] - b[0] + 1) * 0.17f
        val l = ((b[0] + inset) / scale).toInt().coerceAtLeast(0)
        val t = ((b[1] + inset) / scale).toInt().coerceAtLeast(0)
        val r = ((b[2] + 1 - inset) / scale).toInt().coerceAtMost(shot.width)
        val bo = ((b[3] + 1 - inset) / scale).toInt().coerceAtMost(shot.height)
        if (r - l < 8 || bo - t < 8) return null
        val crop = Bitmap.createBitmap(shot, l, t, r - l, bo - t)
        // La reconnaissance de texte lit mieux des chiffres d'au moins une centaine de pixels
        return if (crop.width >= 160) crop
        else Bitmap.createScaledBitmap(crop, 160, 160 * crop.height / crop.width, true)
    }
}

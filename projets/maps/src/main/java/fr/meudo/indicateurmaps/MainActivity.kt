package fr.meudo.indicateurmaps

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

/**
 * Écran d'accueil : en un coup d'œil, l'indicateur est-il connecté et un guidage est-il en cours.
 * Les autorisations et le diagnostic sont dans le menu « Réglages et diagnostic ».
 */
class MainActivity : AppCompatActivity() {

    private lateinit var setupCard: LinearLayout
    private lateinit var espDot: View
    private lateinit var espTitle: TextView
    private lateinit var espText: TextView
    private lateinit var navIcon: ImageView
    private lateinit var navTitle: TextView
    private lateinit var navText: TextView
    private lateinit var thenText: TextView
    private lateinit var fwText: TextView
    private lateinit var fwButton: Button
    private lateinit var fwFileButton: Button

    // Choix d'un fichier .bin sur le téléphone (ex. reçu dans une conversation) pour la mise à jour
    private val pickFirmware = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onFirmwareFilePicked(uri)
    }

    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1000)
        }
    }

    private val dp get() = resources.displayMetrics.density

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Lancée par l'utilisateur : le service redémarre (il s'arrête seul quand Maps / Waze est fermé).
        NavBridge.autoStopped = false
        val pad = (16 * dp).toInt()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        // Configuration incomplète : un seul bouton qui mène aux réglages.
        setupCard = card(col, Color.parseColor("#5C3B00")).apply {
            addView(text("Configuration à terminer", 18f, bold = true))
            addView(text("Quelques autorisations manquent pour que l'indicateur fonctionne.", 14f))
            addView(Button(this@MainActivity).apply {
                text = "Terminer la configuration"
                isAllCaps = false
                setOnClickListener { openSetup() }
            })
        }

        // Indicateur (ESP32)
        card(col).apply {
            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            espDot = View(this@MainActivity).apply {
                val s = (14 * dp).toInt()
                layoutParams = LinearLayout.LayoutParams(s, s).apply { rightMargin = (10 * dp).toInt() }
            }
            row.addView(espDot)
            espTitle = text("", 20f, bold = true)
            row.addView(espTitle)
            addView(row)
            espText = text("", 14f)
            addView(espText)
        }

        // Guidage Google Maps ou Waze
        card(col).apply {
            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            navIcon = ImageView(this@MainActivity).apply {
                val s = (72 * dp).toInt()
                layoutParams = LinearLayout.LayoutParams(s, s).apply { rightMargin = (14 * dp).toInt() }
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            row.addView(navIcon)
            val texts = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            navTitle = text("", 24f, bold = true)
            navText = text("", 14f)
            thenText = text("", 14f)
            texts.addView(navTitle)
            texts.addView(navText)
            texts.addView(thenText)
            row.addView(texts)
            addView(row)
        }

        // Mise à jour du firmware de l'indicateur par Bluetooth
        card(col).apply {
            addView(text("Firmware de l'indicateur", 18f, bold = true))
            fwText = text("", 14f)
            addView(fwText)
            fwButton = Button(this@MainActivity).apply {
                text = "Mettre à jour l'indicateur"
                isAllCaps = false
                setOnClickListener { confirmUpdate() }
            }
            addView(fwButton)
            fwFileButton = Button(this@MainActivity).apply {
                text = "Choisir un fichier .bin…"
                isAllCaps = false
                setOnClickListener { pickFirmware.launch(arrayOf("*/*")) }
            }
            addView(fwFileButton)
        }

        // L'indicateur suit tout seul celle des deux applis qui guide.
        for (pkg in listOf(Protocol.MAPS_PACKAGE, Protocol.WAZE_PACKAGE)) col.addView(Button(this).apply {
            text = "Ouvrir ${Protocol.appName(pkg)}"
            isAllCaps = false
            textSize = 18f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (64 * dp).toInt()
            ).apply { topMargin = pad }
            setOnClickListener { openNavApp(pkg) }
        })

        // Version de l'appli (et du firmware qu'elle contient)
        val appVersion = try {
            packageManager.getPackageInfo(packageName, 0).versionName
        } catch (e: Exception) {
            "?"
        }
        col.addView(text("Appli : version $appVersion\nFirmware intégré : ${Firmware.version(this) ?: "aucun"}", 12f).apply {
            setTextColor(Color.GRAY)
            gravity = Gravity.CENTER
            setPadding(0, pad, 0, 0)
        })

        setContentView(ScrollView(this).apply { addView(col) })
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, MENU_SETUP, 0, "Réglages et diagnostic")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == MENU_SETUP) {
            openSetup()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    override fun onResume() {
        super.onResume()
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    private fun refresh() {
        val ready = Permissions.runtimeGranted(this) && Permissions.notificationAccessGranted(this)
        setupCard.visibility = if (ready) View.GONE else View.VISIBLE
        if (NavBridge.autoStopped) {
            finishAndRemoveTask()  // Maps / Waze fermé : l'appli se ferme
            return
        }
        if (NavBridge.service == null && Permissions.bluetoothGranted(this)) NavBleService.start(this)

        val status = NavBridge.bleStatus
        val connected = status == "ESP32 connecté"
        dot(espDot, if (connected) "#34C759" else "#FF9F0A")
        espTitle.text = if (connected) "Indicateur connecté" else "Indicateur non connecté"
        espText.text = if (connected) "Tout est prêt." else "$status\nAllumez l'indicateur, il trouvera ce téléphone tout seul."

        val nav = NavBridge.lastNav
        if (nav != null) {
            navTitle.text = "${nav.dist} ${nav.unit}"
            navText.text = (NavBridge.mapsInfo?.instruction?.ifEmpty { null } ?: "Guidage en cours") +
                "\n(${Protocol.appName(NavBridge.source)})"
            navIcon.setImageBitmap(NavBridge.lastIconBitmap)
            navIcon.setBackgroundColor(Color.parseColor("#0B5D57"))
            navIcon.visibility = View.VISIBLE
            val then = NavBridge.thenText
            thenText.text = then
            thenText.visibility = if (then.isEmpty()) View.GONE else View.VISIBLE
        } else {
            navTitle.text = "Pas de guidage"
            navText.text = "Lancez un itinéraire dans Google Maps ou Waze."
            navIcon.visibility = View.GONE
            thenText.visibility = View.GONE
        }
        refreshFirmware(connected)
    }

    private fun refreshFirmware(connected: Boolean) {
        val board = NavBridge.espBoard
        val appVersion = Firmware.version(this)
        val progress = NavBridge.otaProgress
        val lines = mutableListOf<String>()
        var canUpdate = false
        when {
            progress >= 0 -> lines += "Mise à jour en cours : $progress %\nGardez le téléphone près de l'indicateur."
            !connected -> lines += "Connectez l'indicateur pour voir sa version et le mettre à jour."
            board == null -> lines += "Le firmware de l'indicateur est trop ancien pour la mise à jour par Bluetooth : " +
                "flashez-le une fois par câble, les suivantes se feront d'ici."
            appVersion == null || !Firmware.has(this, board) ->
                lines += "Cette version de l'appli ne contient pas de firmware pour l'indicateur ($board)."
            else -> {
                val espVersion = NavBridge.espVersion ?: "?"
                lines += "Indicateur : version $espVersion\nAppli : version $appVersion"
                lines += if (espVersion == appVersion) "L'indicateur est à jour." else "Une mise à jour est disponible."
                canUpdate = true
            }
        }
        if (NavBridge.otaStatus.isNotEmpty() && progress < 0) lines += NavBridge.otaStatus
        fwText.text = lines.joinToString("\n")
        fwButton.isEnabled = canUpdate
        fwFileButton.isEnabled = connected && board != null && progress < 0
        fwButton.text = if (canUpdate && NavBridge.espVersion == appVersion) "Réinstaller le firmware" else "Mettre à jour l'indicateur"
    }

    private fun confirmUpdate() {
        val board = NavBridge.espBoard ?: return
        AlertDialog.Builder(this)
            .setTitle("Mettre à jour l'indicateur ?")
            .setMessage("Le nouveau firmware est envoyé par Bluetooth (environ une minute), puis l'indicateur redémarre. " +
                "Gardez le téléphone près de lui et l'indicateur allumé.")
            .setPositiveButton("Mettre à jour") { _, _ ->
                val data = Firmware.load(this, board)
                val service = NavBridge.service
                if (data == null || service == null || !service.startOta(data)) {
                    NavBridge.otaStatus = "Mise à jour impossible pour l'instant : l'indicateur est-il connecté ?"
                }
                refresh()
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    /** Fichier choisi : image d'application, ou image complète à flasher en 0x0 (on en extrait l'application). */
    private fun onFirmwareFilePicked(uri: Uri) {
        val name = try {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (e: Exception) {
            null
        } ?: "Ce fichier"
        val raw = try {
            contentResolver.openInputStream(uri)?.use { it.readBytes() }
        } catch (e: Exception) {
            null
        }
        val app = raw?.let { Firmware.appImage(it) }
        if (app == null) {
            AlertDialog.Builder(this)
                .setTitle("Fichier refusé")
                .setMessage("$name n'est pas un firmware ESP32 (.bin).")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Envoyer ce firmware ?")
            .setMessage("$name (${app.size / 1024} Ko) va être envoyé à l'indicateur par Bluetooth (environ une minute), " +
                "puis il redémarre. Vérifiez que c'est bien le firmware de votre carte (${NavBridge.espBoard ?: "?"}).")
            .setPositiveButton("Envoyer") { _, _ ->
                val service = NavBridge.service
                if (service == null || !service.startOta(app)) {
                    NavBridge.otaStatus = "Mise à jour impossible pour l'instant : l'indicateur est-il connecté ?"
                }
                refresh()
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun openSetup() = startActivity(Intent(this, SetupActivity::class.java))

    private fun openNavApp(pkg: String) {
        val intent = packageManager.getLaunchIntentForPackage(pkg)
        if (intent != null) startActivity(intent)
        else startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")))
    }

    private fun card(parent: LinearLayout, color: Int = Color.parseColor("#2A2D33")): LinearLayout {
        val pad = (16 * dp).toInt()
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                cornerRadius = 18 * dp
                setColor(color)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = pad }
            parent.addView(this)
        }
    }

    private fun text(s: String, size: Float, bold: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(Color.WHITE)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun dot(v: View, color: String) {
        v.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor(color))
        }
    }

    companion object {
        private const val MENU_SETUP = 1
    }
}

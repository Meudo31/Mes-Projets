package fr.meudo.indicateurmaps

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.Context
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelUuid
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Service de premier plan :
 *  - annonce le service BLE de navigation (l'ESP32 le cherche dès qu'il s'allume) ;
 *  - envoie à l'ESP32 l'icône + la distance de la prochaine manœuvre Google Maps ;
 *  - envoie la position actuelle (rue, ville) quand aucun guidage n'est en cours ;
 */
@SuppressLint("MissingPermission") // permissions vérifiées dans MainActivity / Permissions
class NavBleService : Service() {

    private val main = Handler(Looper.getMainLooper())
    private val geoExecutor = Executors.newSingleThreadExecutor()

    private var gattServer: BluetoothGattServer? = null
    private var dataChar: BluetoothGattCharacteristic? = null
    private var advertising = false
    // Service arrêté : plus aucune relance Bluetooth ne doit partir (sinon l'annonce reste active
    // après l'arrêt de l'appli, tant que le processus vit grâce au service d'accessibilité).
    private var destroyed = false
    private var advertiseFailures = 0
    private var sendFailures = 0
    private var lastAdvertiseRestart = 0L

    // L'ESP32 est l'appareil qui s'abonne à nos notifications. D'autres appareils (montre,
    // voiture, écouteurs…) peuvent se connecter au téléphone sans être l'ESP32 : on les ignore.
    private var device: BluetoothDevice? = null
    private var subscribed = false
    private var mtu = 23
    private val mtuByAddress = HashMap<String, Int>()
    private val queue = ArrayDeque<ByteArray>()
    private var sending = false
    private var sentIconId: Int? = null
    private var lastNavKey: String? = null

    private var locationManager: LocationManager? = null
    private var lastPositionJson: String? = null
    private var lastLocation: Location? = null
    private val steadySpeed = SteadySpeed()
    private var foregroundWithLocation = false
    private var lastDataJson: String? = null
    private var lastDataTime = 0L
    private var lastGeocoded: Location? = null
    private var lastStreet = ""
    private var lastCity = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startInForeground()
        NavBridge.service = this
        NavBridge.bleStatus = "En attente de l'ESP32…"
        startGattServer()
        startAdvertising()
        // Le GPS ne tourne que quand l'ESP32 est connecté (économie de batterie en attente).
        ContextCompat.registerReceiver(
            this, btStateReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        main.postDelayed(watchdog, WATCHDOG_MS)
        main.postDelayed(dataTick, 10_000)
        startedAt = SystemClock.elapsedRealtime()
        navAppSeen = false
        main.postDelayed(autoStop, AUTO_STOP_CHECK_MS)
    }

    // L'appli ne tourne que le temps d'un trajet : lancée par l'utilisateur, elle s'arrête d'elle-même
    // quand Maps / Waze est fermé (plus de guidage ni d'écran de Maps / Waze depuis 1 min), ou si
    // aucun n'a été ouvert dans les 10 min suivant son lancement.
    private var startedAt = 0L
    private var navAppSeen = false
    private val autoStop = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            val navOn = NavBridge.lastNav != null
            val screenRecent = now - NavBridge.screenDumpElapsed < NAV_APP_GONE_MS
            if (navOn || screenRecent) navAppSeen = true
            val closed = navAppSeen && !navOn && !screenRecent && otaData == null
            val neverOpened = !navAppSeen && now - startedAt > NEVER_OPENED_MS && otaData == null
            if (closed || neverOpened) {
                Log.i(TAG, if (closed) "Maps / Waze fermé : arrêt de l'appli" else "Maps / Waze jamais ouvert : arrêt")
                NavBridge.autoStopped = true
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return
            }
            main.postDelayed(this, AUTO_STOP_CHECK_MS)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Position autorisée après le démarrage du service : on l'active maintenant.
        if (!foregroundWithLocation && Permissions.locationGranted(this)) {
            startInForeground()
            if (subscribed) startLocation()
        }
        // Pas de redémarrage automatique par Android : l'appli ne tourne que si l'utilisateur la lance.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        destroyed = true
        main.removeCallbacks(advertiseRetry); advertiseRetryPending = false
        main.removeCallbacks(pumpRetry)
        main.removeCallbacks(otaTimeout)
        main.removeCallbacks(watchdog)
        main.removeCallbacks(autoStop)
        main.removeCallbacks(dataTick)
        main.removeCallbacks(dataRetry)
        try { unregisterReceiver(btStateReceiver) } catch (_: Exception) {}
        NavBridge.service = null
        NavBridge.bleStatus = "Service arrêté"
        stopAdvertising()
        closeGattServer()
        queue.clear()
        locationManager?.removeUpdates(locationListener)
        geoExecutor.shutdown()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ premier plan

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        // Notification permanente imposée par Android pour un service : la plus discrète possible
        // (aucune icône dans la barre d'état, rangée en bas du volet).
        nm.deleteNotificationChannel(OLD_CHANNEL_ID)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Service en arrière-plan", NotificationManager.IMPORTANCE_MIN)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_CONNECTED_ID, "Indicateur connecté", NotificationManager.IMPORTANCE_HIGH)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERT_ID, "Ouverture de Google Maps", NotificationManager.IMPORTANCE_HIGH)
        )
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        if (Permissions.locationGranted(this)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        try {
            ServiceCompat.startForeground(this, NOTIF_ID, buildNotification("Fonctionne en arrière-plan"), types)
            foregroundWithLocation = types and ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION != 0
        } catch (e: Exception) {
            // Démarrage en arrière-plan (ex. au boot) : la position n'est pas autorisée dans ce cas.
            Log.w(TAG, "Premier plan sans position", e)
            ServiceCompat.startForeground(
                this, NOTIF_ID, buildNotification("Fonctionne en arrière-plan"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        }
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.maps_ic_nav)
            .setContentTitle("Indicateur MAPs")
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setSilent(true)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    /** État affiché dans l'appli ; la notification permanente reste fixe et discrète. */
    private fun updateNotification(text: String) {
        NavBridge.bleStatus = text
    }

    /** Seule notification visible : l'ESP32 vient de se connecter, affichée 5 secondes. */
    private fun notifyConnected() {
        val open = PendingIntent.getActivity(
            this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(this, CHANNEL_CONNECTED_ID)
            .setSmallIcon(R.drawable.maps_ic_nav)
            .setContentTitle("Indicateur connecté")
            .setContentText("L'ESP32 est relié au téléphone.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setTimeoutAfter(5000)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTIF_CONNECTED_ID, n)
    }

    // ------------------------------------------------------------------ BLE

    private fun startGattServer() {
        if (destroyed) return
        val manager = getSystemService(BluetoothManager::class.java)
        val server = manager.openGattServer(this, gattCallback) ?: run {
            Log.e(TAG, "Impossible d'ouvrir le serveur GATT")
            return
        }
        val service = BluetoothGattService(Protocol.SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val data = BluetoothGattCharacteristic(
            Protocol.DATA_CHAR_UUID,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ
        )
        data.addDescriptor(
            BluetoothGattDescriptor(
                Protocol.CCCD_UUID,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
            )
        )
        val cmd = BluetoothGattCharacteristic(
            Protocol.CMD_CHAR_UUID,
            BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        service.addCharacteristic(data)
        service.addCharacteristic(cmd)
        server.addService(service)
        gattServer = server
        dataChar = data
    }

    /** Ferme le serveur GATT en coupant d'abord la liaison avec l'ESP32 (sinon elle peut rester ouverte). */
    private fun closeGattServer() {
        val server = gattServer ?: return
        gattServer = null
        try {
            device?.let { server.cancelConnection(it) }
            server.clearServices()
        } catch (e: Exception) {
            Log.w(TAG, "Fermeture du serveur GATT", e)
        }
        server.close()
    }

    // Relance de l'annonce après un échec : de plus en plus espacée (5 s, 10 s, 20 s… jusqu'à 2 min)
    // pour ne jamais marteler la pile Bluetooth du téléphone.
    private var advertiseRetryPending = false
    private val advertiseRetry = Runnable {
        advertiseRetryPending = false
        startAdvertising()
    }

    private fun scheduleAdvertiseRetry() {
        if (destroyed) return
        advertiseFailures++
        val delay = minOf(5_000L shl minOf(advertiseFailures - 1, 5), 120_000L)
        main.removeCallbacks(advertiseRetry)
        advertiseRetryPending = true
        main.postDelayed(advertiseRetry, delay)
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            Log.i(TAG, "Annonce BLE démarrée")
            main.post { advertiseFailures = 0 }
        }

        override fun onStartFailure(errorCode: Int) {
            main.post {
                Log.e(TAG, "Échec de l'annonce BLE : $errorCode")
                if (errorCode == ADVERTISE_FAILED_ALREADY_STARTED || destroyed) return@post
                if (device == null) updateNotification("Annonce Bluetooth impossible (erreur $errorCode), nouvel essai…")
                advertising = false
                scheduleAdvertiseRetry()
            }
        }
    }

    private fun startAdvertising() {
        if (advertising || destroyed || device != null) return
        main.removeCallbacks(advertiseRetry); advertiseRetryPending = false
        val adapter = getSystemService(BluetoothManager::class.java).adapter ?: return
        // Bluetooth éteint : rien à faire, le récepteur d'état relancera l'annonce au rallumage.
        if (!adapter.isEnabled) return
        val advertiser = adapter.bluetoothLeAdvertiser ?: run {
            scheduleAdvertiseRetry()
            return
        }
        val settings = AdvertiseSettings.Builder()
            // Annonce économe (environ une par seconde) : l'ESP32 trouve le téléphone en quelques secondes.
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .setTimeout(0)
            .build()
        val data = AdvertiseData.Builder()
            .addServiceUuid(ParcelUuid(Protocol.SERVICE_UUID))
            .setIncludeDeviceName(false)
            .build()
        try {
            advertiser.startAdvertising(settings, data, advertiseCallback)
            advertising = true
            lastAdvertiseRestart = SystemClock.elapsedRealtime()
        } catch (e: Exception) {
            Log.w(TAG, "Annonce BLE impossible", e)
            scheduleAdvertiseRetry()
        }
    }

    private fun stopAdvertising() {
        main.removeCallbacks(advertiseRetry); advertiseRetryPending = false
        if (!advertising) return
        advertising = false
        try {
            getSystemService(BluetoothManager::class.java).adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback)
        } catch (e: Exception) {
            Log.w(TAG, "Arrêt de l'annonce BLE", e)
        }
    }

    private val gattCallback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(dev: BluetoothDevice, status: Int, newState: Int) {
            main.post {
                if (destroyed) return@post
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    // Pas forcément l'ESP32 : on attend qu'il s'abonne aux notifications.
                    Log.i(TAG, "Appareil connecté : ${dev.address}")
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    mtuByAddress.remove(dev.address)
                    if (dev == device) {
                        Log.i(TAG, "ESP32 déconnecté")
                        forgetDevice()
                        updateNotification("En attente de l'ESP32…")
                        startAdvertising()
                    }
                }
            }
        }

        override fun onMtuChanged(dev: BluetoothDevice, newMtu: Int) {
            main.post {
                mtuByAddress[dev.address] = newMtu
                if (dev == device) mtu = newMtu
            }
        }

        override fun onDescriptorWriteRequest(
            dev: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray
        ) {
            if (responseNeeded) gattServer?.sendResponse(dev, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            if (descriptor.uuid == Protocol.CCCD_UUID) {
                main.post {
                    if (destroyed) return@post
                    val enable = value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    if (enable) {
                        // C'est l'ESP32 : il remplace un éventuel ancien ESP32 resté « connecté ».
                        Log.i(TAG, "ESP32 abonné : ${dev.address}")
                        if (dev != device) queue.clear()
                        device = dev
                        subscribed = true
                        sending = false
                        sendFailures = 0
                        mtu = mtuByAddress[dev.address] ?: 23
                        stopAdvertising()
                        val wasConnected = NavBridge.bleStatus == "ESP32 connecté"
                        updateNotification("ESP32 connecté")
                        startLocation()
                        if (!wasConnected) notifyConnected()
                        sendCurrentState()
                    } else if (dev == device) {
                        subscribed = false
                    }
                }
            }
        }

        override fun onDescriptorReadRequest(
            dev: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor
        ) {
            val v = if (subscribed && dev == device) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            gattServer?.sendResponse(dev, requestId, BluetoothGatt.GATT_SUCCESS, 0, v)
        }

        override fun onCharacteristicReadRequest(
            dev: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic
        ) {
            gattServer?.sendResponse(dev, requestId, BluetoothGatt.GATT_SUCCESS, 0, ByteArray(0))
        }

        override fun onCharacteristicWriteRequest(
            dev: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray
        ) {
            if (responseNeeded) gattServer?.sendResponse(dev, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            if (characteristic.uuid == Protocol.CMD_CHAR_UUID) {
                val cmd = String(value, Charsets.UTF_8).trim()
                main.post { handleCommand(cmd) }
            }
        }

        override fun onNotificationSent(dev: BluetoothDevice, status: Int) {
            main.post {
                if (destroyed) return@post
                sending = false
                sendFailures = 0
                pump()
            }
        }
    }

    private fun forgetDevice() {
        if (otaData != null) otaDone("Échec de la mise à jour : connexion perdue.")
        NavBridge.espBoard = null
        NavBridge.espVersion = null
        NavBridge.espSpeedMode = -1
        stopLocation()
        main.removeCallbacks(pumpRetry)
        device = null
        subscribed = false
        queue.clear()
        sending = false
        sendFailures = 0
        mtu = 23
    }

    // Bluetooth du téléphone éteint puis rallumé (mode avion, nuit…) : le serveur GATT et l'annonce
    // sont perdus, il faut les recréer.
    private val btStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    Log.i(TAG, "Bluetooth éteint")
                    closeGattServer()
                    forgetDevice()
                    main.removeCallbacks(advertiseRetry); advertiseRetryPending = false
                    advertising = false
                    updateNotification("Bluetooth du téléphone éteint")
                }
                BluetoothAdapter.STATE_ON -> {
                    Log.i(TAG, "Bluetooth rallumé")
                    if (destroyed) return
                    if (gattServer == null) startGattServer()
                    advertising = false
                    advertiseFailures = 0
                    startAdvertising()
                    updateNotification("En attente de l'ESP32…")
                }
            }
        }
    }

    // Filet de sécurité : sans ESP32 abonné, on vérifie que le serveur et l'annonce tournent.
    // L'annonce n'est arrêtée puis relancée que toutes les 5 min (au cas où Android l'aurait coupée
    // sans prévenir) : la relancer toutes les 30 s fatiguait la pile Bluetooth de certains téléphones.
    private val watchdog = object : Runnable {
        override fun run() {
            if (destroyed) return
            val adapter = getSystemService(BluetoothManager::class.java).adapter
            if (device == null && adapter?.isEnabled == true) {
                if (gattServer == null) startGattServer()
                val now = SystemClock.elapsedRealtime()
                if (advertising && now - lastAdvertiseRestart > ADVERTISE_RESTART_MS) {
                    lastAdvertiseRestart = now
                    stopAdvertising()
                }
                if (!advertiseRetryPending) startAdvertising()
            }
            main.postDelayed(this, WATCHDOG_MS)
        }
    }

    private fun handleCommand(cmd: String) {
        Log.i(TAG, "Commande ESP32 : $cmd")
        when {
            cmd.startsWith(Protocol.CMD_HELLO) -> {
                // « HELLO <taille icône> [<carte> <version>] » : les anciens firmwares n'envoient que la taille.
                val parts = cmd.split(' ').filter { it.isNotEmpty() }
                parts.getOrNull(1)?.toIntOrNull()?.takeIf { it in 32..512 }?.let { NavBridge.iconSize = it }
                NavBridge.espBoard = parts.getOrNull(2)
                NavBridge.espVersion = parts.getOrNull(3)
                sendCurrentState()
            }
            // OPEN_MAPS (anciens firmwares) : ignoré, l'appli n'ouvre plus Google Maps d'elle-même.
            cmd.startsWith(Protocol.CMD_OTA_ACK) -> onOtaAck(cmd.substringAfter(' ', "").trim().toIntOrNull() ?: 0)
            cmd == Protocol.CMD_OTA_OK -> {
                otaDone("Mise à jour réussie, l'indicateur redémarre.")
                // L'ESP32 redémarre : il annoncera sa nouvelle version en se reconnectant.
                NavBridge.espVersion = null
            }
            cmd.startsWith(Protocol.CMD_SPEED_MODE) ->
                NavBridge.espSpeedMode = cmd.substringAfter(' ', "").trim().toIntOrNull() ?: -1
            cmd.startsWith(Protocol.CMD_OTA_ERR) -> otaDone("Échec de la mise à jour : ${cmd.substringAfter(' ', "?")}")
        }
    }

    // ------------------------------------------------------------------ mise à jour du firmware

    private var otaData: ByteArray? = null
    private val otaTimeout = Runnable { otaDone("Échec de la mise à jour : l'indicateur ne répond plus.") }

    /**
     * Envoie un nouveau firmware (application seule) à l'ESP32 connecté ; false si impossible maintenant.
     * À appeler depuis le fil principal.
     */
    fun startOta(firmware: ByteArray): Boolean {
        if (device == null || !subscribed || otaData != null) return false
        otaData = firmware
        NavBridge.otaProgress = 0
        NavBridge.otaStatus = ""
        val size = firmware.size
        val begin = byteArrayOf(size.toByte(), (size shr 8).toByte(), (size shr 16).toByte(), (size shr 24).toByte())
        sendMessage(Protocol.MSG_OTA_BEGIN, begin)
        main.removeCallbacks(otaTimeout)
        main.postDelayed(otaTimeout, OTA_TIMEOUT_MS)
        return true
    }

    /** L'ESP32 a écrit `received` octets : morceau suivant, ou fin. */
    private fun onOtaAck(received: Int) {
        val data = otaData ?: return
        main.removeCallbacks(otaTimeout)
        main.postDelayed(otaTimeout, OTA_TIMEOUT_MS)
        NavBridge.otaProgress = (received.toLong() * 100 / data.size).toInt()
        if (received >= data.size) {
            sendMessage(Protocol.MSG_OTA_END, ByteArray(0))
        } else {
            sendMessage(Protocol.MSG_OTA_DATA, data.copyOfRange(received, minOf(data.size, received + Protocol.OTA_CHUNK)))
        }
    }

    private fun otaDone(status: String) {
        Log.i(TAG, status)
        main.removeCallbacks(otaTimeout)
        otaData = null
        NavBridge.otaProgress = -1
        NavBridge.otaStatus = status
    }

    // ------------------------------------------------------------------ envoi

    /** Découpe un message en notifications : 1 octet d'en-tête + données. */
    private fun sendMessage(type: Int, payload: ByteArray) {
        val chunk = minOf(mtu - 3, 512) - 1
        var off = 0
        do {
            val len = minOf(chunk, payload.size - off)
            var hdr = 0
            if (off == 0) hdr = hdr or Protocol.FRAME_START or type
            if (off + len >= payload.size) hdr = hdr or Protocol.FRAME_END
            val frame = ByteArray(len + 1)
            frame[0] = hdr.toByte()
            System.arraycopy(payload, off, frame, 1, len)
            queue.addLast(frame)
            off += len
        } while (off < payload.size)
        pump()
    }

    private fun pump() {
        if (sending || !subscribed || destroyed) return
        // File bornée : si l'ESP32 n'absorbe plus rien, on ne garde que les messages récents.
        while (queue.size > MAX_QUEUE) queue.removeFirst()
        val dev = device ?: return
        val ch = dataChar ?: return
        val server = gattServer ?: return
        val frame = queue.removeFirstOrNull() ?: return
        sending = true
        val ok = if (Build.VERSION.SDK_INT >= 33) {
            server.notifyCharacteristicChanged(dev, ch, false, frame) == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            ch.value = frame
            @Suppress("DEPRECATION")
            server.notifyCharacteristicChanged(dev, ch, false)
        }
        if (!ok) {
            sending = false
            sendFailures++
            if (sendFailures > MAX_SEND_FAILURES) {
                // La liaison ne répond plus (ESP32 éteint ou hors de portée sans déconnexion signalée) :
                // on la coupe au lieu de solliciter la pile Bluetooth en boucle.
                Log.w(TAG, "Envois refusés en boucle : liaison avec l'ESP32 coupée")
                try { server.cancelConnection(dev) } catch (_: Exception) {}
                forgetDevice()
                updateNotification("En attente de l'ESP32…")
                startAdvertising()
                return
            }
            // pile Bluetooth occupée : on retente un peu plus tard, de plus en plus espacé
            queue.addFirst(frame)
            main.removeCallbacks(pumpRetry)
            main.postDelayed(pumpRetry, minOf(20L * sendFailures, 500L))
        }
    }

    private val pumpRetry = Runnable { pump() }

    private fun sendCurrentState() {
        sentIconId = null
        sentThenId = null
        sentLanesId = null
        lastNavKey = null
        val nav = NavBridge.lastNav
        if (nav != null) sendNavNow(nav) else lastPositionJson?.let {
            sendMessage(Protocol.MSG_POSITION, it.toByteArray(Charsets.UTF_8))
        }
        lastDataJson = null
        sendDataNow()
        sendThenNow()
    }

    // ------------------------------------------------------------------ « puis »

    private var sentThenId: Int? = null
    private var sentLanesId: Int? = null

    fun sendThen() = main.post { sendThenNow() }

    /** Flèche « puis » et flèches de voies lues à l'écran de Maps (service d'accessibilité). */
    private fun sendThenNow() {
        if (device == null || !subscribed) return
        val nav = NavBridge.lastNav != null
        val then = NavBridge.thenBitmap.takeIf { nav && NavBridge.thenText.isNotEmpty() }
            ?.let { IconEncoder.encode(it, NavBridge.iconSize) }
        if ((then?.id ?: 0) != sentThenId) {
            sentThenId = then?.id ?: 0
            sendMessage(Protocol.MSG_THEN, then?.toPayload() ?: ByteArray(0))
        }
        val lanes = NavBridge.lanesBitmap.takeIf { nav }?.let { IconEncoder.encode(it, NavBridge.iconSize) }
        if ((lanes?.id ?: 0) != sentLanesId) {
            sentLanesId = lanes?.id ?: 0
            sendMessage(Protocol.MSG_LANES, lanes?.toPayload() ?: ByteArray(0))
        }
    }

    fun sendData() = main.post { sendDataNow() }

    /** Choix du mode d'affichage de la vitesse sur l'indicateur (0..3) ; false s'il n'est pas connecté. */
    fun sendSpeedMode(mode: Int): Boolean {
        if (device == null || !subscribed) return false
        sendMessage(Protocol.MSG_SETTINGS, JSONObject().put("speed_mode", mode).toString().toByteArray(Charsets.UTF_8))
        NavBridge.espSpeedMode = mode
        return true
    }

    /**
     * Écrans « data » de l'ESP32 : trajet Google Maps (arrivée, temps et distance restants,
     * instruction, textes de la notification) + vitesse, rue, coordonnées et heure du téléphone.
     */
    private fun sendDataNow() {
        if (device == null || !subscribed) return
        val now = System.currentTimeMillis()
        val info = NavBridge.mapsInfo
        val loc = lastLocation
        val json = JSONObject()
            .put("nav", info != null)
            .put("instr", info?.instruction.orEmpty().take(150))
            .put("eta", info?.eta.orEmpty())
            .put("left_t", info?.leftTime.orEmpty())
            .put("left_d", info?.leftDist.orEmpty())
            .put("lines", org.json.JSONArray((info?.lines ?: emptyList()).take(4).map { it.take(90) }))
            .put("time", java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(java.util.Date(now)))
            .put("speed", if (loc != null && loc.hasSpeed() && now - loc.time < 10_000) Math.round(loc.speed * 3.6f) else -1)
            .put("vref", Math.round(steadySpeed.reference))  // dernière vitesse constante, -1 si aucune
            .put("limit", NavBridge.currentSpeedLimit())  // limitation lue à l'écran de Maps / Waze, 0 si aucune
            // Maps ou Waze affiché à l'écran du téléphone il y a peu (mode « limitation seule » sans limitation lue)
            .put("app_on", SystemClock.elapsedRealtime() - NavBridge.screenDumpElapsed < 15_000)
            .put("street", lastStreet)
            .put("city", lastCity)
            .put("fix", loc != null)
            .put("lat", loc?.latitude ?: 0.0)
            .put("lon", loc?.longitude ?: 0.0)
            .put("alt", if (loc != null && loc.hasAltitude()) Math.round(loc.altitude) else -9999)
            .put("acc", if (loc != null && loc.hasAccuracy()) Math.round(loc.accuracy) else -1)
            .toString()
        if (json == lastDataJson) return
        // au plus un envoi par seconde : le guidage reste prioritaire
        if (now - lastDataTime < 1000) {
            main.removeCallbacks(dataRetry)
            main.postDelayed(dataRetry, 1000 - (now - lastDataTime))
            return
        }
        lastDataJson = json
        lastDataTime = now
        sendMessage(Protocol.MSG_DATA, json.toByteArray(Charsets.UTF_8))
    }

    private val dataRetry = Runnable { sendDataNow() }

    // Met à jour l'heure affichée même quand rien ne bouge.
    private val dataTick = object : Runnable {
        override fun run() {
            sendDataNow()
            main.postDelayed(this, 10_000)
        }
    }

    fun sendNav(update: NavUpdate) = main.post { sendNavNow(update) }

    private fun sendNavNow(update: NavUpdate) {
        if (device == null || !subscribed) return
        // Le « puis » n'est lu que quand Maps est à l'écran : sans lecture récente, on l'efface.
        if (SystemClock.elapsedRealtime() - NavBridge.screenSeen > 15_000) {
            NavBridge.thenText = ""
            NavBridge.thenBitmap = null
            NavBridge.lanesBitmap = null
        }
        sendThenNow()
        var icon = update.icon
        // Icône préparée pour une autre taille d'écran : on la refait à la taille demandée.
        if (icon != null && maxOf(icon.width, icon.height) > NavBridge.iconSize) {
            icon = NavBridge.lastIconBitmap?.let { IconEncoder.encode(it, NavBridge.iconSize) }
        }
        if (icon != null && icon.id != sentIconId) {
            sendMessage(Protocol.MSG_ICON, icon.toPayload())
            sentIconId = icon.id
        }
        val key = "${update.dist}|${update.unit}|${icon?.id}|${update.exit}|${update.road}"
        if (key == lastNavKey) return
        lastNavKey = key
        val json = JSONObject()
            .put("dist", update.dist)
            .put("unit", update.unit)
            .put("m", update.meters)
            .put("icon", icon?.id ?: 0)
            .put("exit", update.exit)
            .put("road", update.road)
        sendMessage(Protocol.MSG_NAV, json.toString().toByteArray(Charsets.UTF_8))
    }

    fun sendNavEnd() = main.post {
        lastNavKey = null
        if (device != null && subscribed) {
            sendMessage(Protocol.MSG_NAV_END, ByteArray(0))
            NavBridge.thenText = ""
            NavBridge.thenBitmap = null
            NavBridge.lanesBitmap = null
            sendThenNow()
            lastPositionJson?.let { sendMessage(Protocol.MSG_POSITION, it.toByteArray(Charsets.UTF_8)) }
        }
        sendDataNow()
    }

    // ------------------------------------------------------------------ position

    private val locationListener = LocationListener { loc -> onLocation(loc) }

    private fun startLocation() {
        if (locationManager != null || !Permissions.locationGranted(this)) return
        val lm = getSystemService(LocationManager::class.java)
        locationManager = lm
        for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            if (lm.isProviderEnabled(provider)) {
                lm.requestLocationUpdates(provider, 1000L, 0f, locationListener, Looper.getMainLooper())
                lm.getLastKnownLocation(provider)?.let { onLocation(it) }
            }
        }
        if (lastPositionJson == null) lastPositionJson = JSONObject().put("fix", false).toString()
    }

    private fun stopLocation() {
        locationManager?.removeUpdates(locationListener)
        locationManager = null
    }

    private fun onLocation(loc: Location) {
        // On garde la position GPS de préférence à celle du réseau, moins précise.
        val prevLoc = lastLocation
        if (prevLoc == null || loc.provider == LocationManager.GPS_PROVIDER ||
            prevLoc.provider != LocationManager.GPS_PROVIDER || loc.time - prevLoc.time > 5000
        ) {
            lastLocation = loc
            if (loc.hasSpeed()) steadySpeed.add(loc.time, loc.speed * 3.6f)
        }
        sendDataNow()
        val prev = lastGeocoded
        if (prev == null || prev.distanceTo(loc) > 25 || loc.time - prev.time > 30_000) {
            lastGeocoded = loc
            geoExecutor.execute { geocode(loc) }
        }
        publishPosition(loc)
    }

    private fun geocode(loc: Location) {
        if (!Geocoder.isPresent()) return
        try {
            @Suppress("DEPRECATION")
            val a = Geocoder(this, Locale.getDefault()).getFromLocation(loc.latitude, loc.longitude, 1)?.firstOrNull()
                ?: return
            val street = listOfNotNull(a.subThoroughfare, a.thoroughfare).joinToString(" ")
            val city = a.locality ?: a.subAdminArea ?: ""
            main.post {
                lastStreet = street
                lastCity = city
                publishPosition(loc)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Géocodage impossible", e)
        }
    }

    private fun publishPosition(loc: Location) {
        val json = JSONObject()
            .put("fix", true)
            .put("street", lastStreet)
            .put("city", lastCity)
            .put("lat", loc.latitude)
            .put("lon", loc.longitude)
            .toString()
        if (json == lastPositionJson) return
        lastPositionJson = json
        if (device != null && subscribed && NavBridge.lastNav == null) {
            sendMessage(Protocol.MSG_POSITION, json.toByteArray(Charsets.UTF_8))
        }
    }

    companion object {
        private const val TAG = "NavBleService"
        private const val OLD_CHANNEL_ID = "service"
        private const val CHANNEL_ID = "service_discret"
        private const val CHANNEL_CONNECTED_ID = "connexion"
        private const val CHANNEL_ALERT_ID = "maps"
        private const val NOTIF_ID = 1
        private const val NOTIF_MAPS_ID = 2
        private const val NOTIF_CONNECTED_ID = 3
        private const val WATCHDOG_MS = 30_000L
        private const val ADVERTISE_RESTART_MS = 5 * 60_000L
        private const val MAX_SEND_FAILURES = 40
        private const val MAX_QUEUE = 400
        private const val AUTO_STOP_CHECK_MS = 10_000L
        private const val NAV_APP_GONE_MS = 60_000L
        private const val NEVER_OPENED_MS = 10 * 60_000L
        private const val OTA_TIMEOUT_MS = 20_000L

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, NavBleService::class.java))
        }
    }
}

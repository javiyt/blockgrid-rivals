package dev.javiyt.blockgridrivals.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import dev.javiyt.blockgridrivals.app.duel.bluetooth.AndroidBluetoothPermissions
import dev.javiyt.blockgridrivals.app.duel.bluetooth.AndroidBluetoothRadio
import dev.javiyt.blockgridrivals.app.duel.bluetooth.AndroidBluetoothRfcomm
import dev.javiyt.blockgridrivals.app.duel.bluetooth.AndroidBluetoothTransport
import dev.javiyt.blockgridrivals.app.duel.bluetooth.AndroidPairedDeviceSource
import dev.javiyt.blockgridrivals.app.duel.bluetooth.BluetoothPermissionRequest
import dev.javiyt.blockgridrivals.app.duel.wifip2p.AndroidWifiP2pDiscovery
import dev.javiyt.blockgridrivals.app.duel.wifip2p.AndroidWifiP2pHardware
import dev.javiyt.blockgridrivals.app.duel.wifip2p.AndroidWifiP2pPermissions
import dev.javiyt.blockgridrivals.app.duel.wifip2p.AndroidWifiP2pSockets
import dev.javiyt.blockgridrivals.app.duel.wifip2p.AndroidWifiP2pTransport
import dev.javiyt.blockgridrivals.app.duel.wifip2p.WifiP2pPermissionRequest
import dev.javiyt.blockgridrivals.app.duel.DuelRoomViewModel
import dev.javiyt.blockgridrivals.app.duel.lan.AndroidLanTransport
import dev.javiyt.blockgridrivals.app.duel.lan.AndroidLocalNetworkProbe
import dev.javiyt.blockgridrivals.app.duel.lan.AndroidNetworkWatcher
import dev.javiyt.blockgridrivals.app.duel.lan.AndroidNsdService
import dev.javiyt.blockgridrivals.app.save.DataStoreGameSaveStore
import dev.javiyt.blockgridrivals.duel.DuelClock
import dev.javiyt.blockgridrivals.engine.campaign.Campaign
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult

/**
 * Single Activity of the app (docs/ARCHITECTURE.md): it hosts the
 * [AppRoot] container since T15 (docs/tasks/T15.md) — home, chapter
 * map and the game share one Activity, one ViewModel and one
 * declarative interface. The campaign catalog is read once from the
 * packaged asset through [AssetCampaignTextSource] (docs/tasks/T12.md)
 * and feeds the in-memory progress model (T15, point 3); a catalog
 * failure leaves Free available (T12, point 3). The [GameViewModel] is
 * created through its Factory and survives configuration changes such
 * as rotation, so the session and the progress are preserved (AC-1 of
 * T08). The root consumes the system bar insets so that nothing is
 * cropped (AC-2 of T08). Offline, without permissions and without
 * telemetry (AGENTS.md).
 */
class MainActivity : ComponentActivity() {

    // T24 (docs/tasks/T24.md, point 2): the short original non-musical
    // tones of placing and clearing. The generator is created
    // defensively and released on exit (AC-6); the system settings
    // (volume, silent mode) are respected by the platform stream, and
    // a device without audio hardware turns the calls into no-ops —
    // the game never depends on the hardware (AC-2).
    private val gameSound: GameSound = ToneGameSound()

    // T36 (docs/tasks/T36.md, issue #36 point 1): the BLUETOOTH_CONNECT
    // runtime prompt (API ≥ 31 only). The launcher is registered once;
    // the request runs **only when the user selects the Bluetooth duel
    // mode** (the lobby join entry), never before — the T33 precedent.
    // On API ≤ 30 the install-time legacy permissions cover the path
    // and the request resolves immediately as granted.
    private var pendingBluetoothPermission: ((Boolean) -> Unit)? = null

    private val bluetoothPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        pendingBluetoothPermission?.invoke(granted)
        pendingBluetoothPermission = null
    }

    /** The permission gate handed to the duel room screen (T36). */
    private val bluetoothPermissionRequest = BluetoothPermissionRequest { onResult ->
        val needsPrompt = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        if (needsPrompt) {
            pendingBluetoothPermission = onResult
            bluetoothPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            onResult(true)
        }
    }

    // T37 (docs/tasks/T37.md, issue #37 point 1): the Wi-Fi Direct
    // discovery prompt — NEARBY_WIFI_DEVICES on API ≥ 33,
    // ACCESS_FINE_LOCATION below (the manifest caps the location
    // permission at SDK 32). The launcher is registered once; the
    // request runs **only when the user selects the Wi-Fi Direct duel
    // mode** (the lobby entries), never before — the T36 precedent.
    private var pendingWifiP2pPermission: ((Boolean) -> Unit)? = null

    private val wifiP2pPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        pendingWifiP2pPermission?.invoke(granted)
        pendingWifiP2pPermission = null
    }

    /** The permission gate handed to the duel room screen (T37). */
    private val wifiP2pPermissionRequest = WifiP2pPermissionRequest { onResult ->
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.NEARBY_WIFI_DEVICES
        } else {
            Manifest.permission.ACCESS_FINE_LOCATION
        }
        val needsPrompt = checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED
        if (needsPrompt) {
            pendingWifiP2pPermission = onResult
            wifiP2pPermissionLauncher.launch(permission)
        } else {
            onResult(true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The catalog is loaded once per Activity: the reader is pure
        // and the asset is deterministic, so a rotation re-reads the
        // same content. The progress model lives in the ViewModel
        // (AppRoot reads viewModel.progressStore), so recreation
        // keeps the same instance and the same progress.
        val campaignResult = loadCampaign(AssetCampaignTextSource(this))
        val progressStore = (campaignResult as? CampaignLoadResult.Success)
            ?.campaign
            ?.levels
            ?.let { levels -> CampaignProgressStore(levels.map { level -> level.id }) }
        // Constructor injection (docs/ARCHITECTURE.md): on recreation the
        // same store re-resolves the same instance with the same session.
        // T17 (docs/tasks/T17.md): the versioned save store is a process
        // singleton — DataStore forbids two live instances per file and the
        // Activity is recreated on rotation. T18 (docs/tasks/T18.md) reads
        // the saved document at construction and saves after every accepted
        // move, so the session survives the process.
        val saveStore = DataStoreGameSaveStore.shared(applicationContext)
        // T20 (docs/tasks/T20.md): the daily stamp calendar is process
        // data like the progress model — the ViewModel records the
        // event date of every daily victory and every save document
        // carries the calendar, so the wins survive the process.
        val stampStore = StampStore()
        // T22 (docs/tasks/T22.md): the tutorial is isolated from the
        // game session — its only persistence is the single «already
        // offered» boolean, in a DataStore file separate from the save
        // document. Process singleton like the save store (DataStore
        // forbids two live instances per file; rotation re-resolves it).
        val tutorialOfferStore = DataStoreTutorialOfferStore.shared(applicationContext)
        val tutorialViewModel: TutorialViewModel = ViewModelProvider(
            this,
            TutorialViewModel.Factory(tutorialOfferStore),
        )[TutorialViewModel::class.java]
        val viewModel: GameViewModel = ViewModelProvider(
            this,
            GameViewModel.Factory(RandomSeedSource(), progressStore, stampStore, saveStore),
        )[GameViewModel::class.java]
        // T33 (docs/tasks/T33.md, issue #33): the duel room gets its
        // real transport — the LAN adapter (NSD discovery, the manual
        // ip:port path and the verified pairing of docs/DUELS.md).
        // The seams take the application context: the transport
        // outlives the Activity across rotations, so it never holds an
        // Activity reference. Production has no in-memory channel
        // source (the T32 test seam); the room ViewModel lives in the
        // ViewModelProvider cache and survives the recreation.
        val duelCampaign: Campaign? =
            (campaignResult as? CampaignLoadResult.Success)?.campaign
        val duelRoomViewModel: DuelRoomViewModel? = duelCampaign?.let { campaign ->
            val lanTransport = AndroidLanTransport(
                nsd = AndroidNsdService(applicationContext),
                networkProbe = AndroidLocalNetworkProbe(applicationContext),
                networkWatcher = AndroidNetworkWatcher(applicationContext),
            )
            // T36 (docs/tasks/T36.md, issue #36): the classic Bluetooth
            // transport — paired devices + secure RFCOMM over the system
            // link with the fixed service UUID. The seams take the
            // application context like the LAN transport: the transport
            // outlives the Activity across rotations.
            val bluetoothTransport = AndroidBluetoothTransport(
                radio = AndroidBluetoothRadio(applicationContext),
                permissions = AndroidBluetoothPermissions(applicationContext),
                devices = AndroidPairedDeviceSource(applicationContext),
                rfcomm = AndroidBluetoothRfcomm(applicationContext),
            )
            // T37 (docs/tasks/T37.md, issue #37): the Wi-Fi Direct
            // transport — the system P2P discovery + TCP over the group
            // link with the T33 verified pairing, no router. The seams
            // take the application context like the other transports:
            // the transport outlives the Activity across rotations.
            val wifiP2pTransport = AndroidWifiP2pTransport(
                hardware = AndroidWifiP2pHardware(applicationContext),
                permissions = AndroidWifiP2pPermissions(applicationContext),
                discovery = AndroidWifiP2pDiscovery(applicationContext),
                sockets = AndroidWifiP2pSockets(),
            )
            ViewModelProvider(
                this,
                DuelRoomViewModel.Factory(
                    channelSource = null,
                    campaign = campaign,
                    lanTransport = lanTransport,
                    // T35 (docs/tasks/T35.md, issue #35): the recovery
                    // clock — a monotonic millisecond source. The :duel
                    // module never reads a real clock (docs/DUELS.md):
                    // the app injects it and the session's heartbeat,
                    // silence and recovery window compare against it.
                    recoveryClock = DuelClock { System.nanoTime() / 1_000_000L },
                    // T36 (docs/tasks/T36.md, issue #36): the Bluetooth
                    // transport of the duel room.
                    bluetoothTransport = bluetoothTransport,
                    // T37 (docs/tasks/T37.md, issue #37): the Wi-Fi
                    // Direct transport of the duel room.
                    wifiP2pTransport = wifiP2pTransport,
                ),
            )[DuelRoomViewModel::class.java]
        }
        setContent {
            // T21 (docs/tasks/T21.md): the visual identity of the app —
            // the ink/ivory/turquoise/amber scheme instead of the
            // default Material 3 colors.
            BlockGridTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    AppRoot(
                        viewModel = viewModel,
                        campaignResult = campaignResult,
                        tutorialViewModel = tutorialViewModel,
                        sound = gameSound,
                        // T33 (docs/tasks/T33.md, issue #33): the duel
                        // room is available in production with the LAN
                        // transport; the Home duel entry opens it only
                        // when the catalog loaded (a catalog failure
                        // leaves the entry disabled, the T32 honesty).
                        duelRoomViewModel = duelRoomViewModel,
                        // T36 (docs/tasks/T36.md, issue #36): the
                        // BLUETOOTH_CONNECT gate of the Bluetooth duel
                        // mode (API ≥ 31 only, prompted on demand).
                        bluetoothPermissionRequest = bluetoothPermissionRequest,
                        // T37 (docs/tasks/T37.md, issue #37): the Wi-Fi
                        // Direct discovery-permission gate (API ≥ 33:
                        // NEARBY_WIFI_DEVICES, below: ACCESS_FINE_LOCATION).
                        wifiP2pPermissionRequest = wifiP2pPermissionRequest,
                        modifier = Modifier.safeDrawingPadding(),
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        // T24, AC-6: the audio resources are released on exit; the
        // release is idempotent, so a rotation never double-frees.
        gameSound.release()
        super.onDestroy()
    }
}
package com.pampa.store.ui

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pampa.store.ComposeHostRule
import com.pampa.store.R
import com.pampa.store.account.AccountTestApplication
import com.pampa.store.account.PeoplePhone
import com.pampa.store.account.SecondDevice
import com.pampa.store.account.TestCredentials
import com.pampa.store.data.AppEntry
import com.pampa.store.data.AppThemeMode
import com.pampa.store.data.StoreApp
import com.pampa.store.data.StorePreferences
import com.pampa.store.data.StoreUiState
import dev.antigravity.fluidengine.account.host.HostSession
import dev.antigravity.fluidengine.account.host.PlaceAccess
import dev.antigravity.fluidengine.account.host.custody.RecoveryCode
import dev.antigravity.fluidengine.people.testing.FakePeopleServer
import dev.antigravity.fluidengine.qr.ProvideFluidQr
import dev.antigravity.fluidengine.security.FluidAppLock
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidNotificationHostState
import dev.antigravity.fluidengine.ui.glass.backdrop.FluidGlassDiagnostics
import dev.antigravity.fluidengine.ui.theme.FluidScreenSurface
import dev.antigravity.fluidengine.vault.FluidVault
import dev.antigravity.fluidengine.vault.MemoryVaultKeystore
import java.io.File
import java.util.Calendar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** Un telefono con memoria vera: senza, il vetro sceglie il ripiego piatto e le foto non dicono niente. */
class ShotApplication : AccountTestApplication() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        shadowOf(getSystemService(ActivityManager::class.java)).apply {
            setIsLowRamDevice(false)
            setMemoryClass(1024)
            setMemoryInfo(ActivityManager.MemoryInfo().apply { totalMem = 8L shl 30; availMem = 4L shl 30; threshold = 128L shl 20 })
        }
    }
}

/**
 * Le foto delle pagine dell'account, vere e col server finto, in `PAMPA_SHOTS_DIR`; senza la variabile non gira.
 * `PAMPA_SHOTS_ONLY` sceglie le scene per nome, separate da virgola. Testo al doppio e scrittura da destra hanno le loro prove.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = ShotApplication::class)
class AccountShots {
    @get:Rule val folder = TemporaryFolder()
    @get:Rule(order = 0) val host = ComposeHostRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val out = System.getenv("PAMPA_SHOTS_DIR")
    private val only = System.getenv("PAMPA_SHOTS_ONLY")?.split(',')?.toSet()

    /** In che condizioni è l'account. */
    private enum class Case { SignedOut, Complete, NoCode, Locked, LockedWaiting, Deleting, Waiting, Offline, CodeReady, CodeWaiting, SignedOff, ClosingOthers, Recovery, Recovered, KeyDue, TwoWaits, RecoveryDeleting, RecoveryOffline, DeleteStarted, Tampered, Forgotten, Gone, Confirm, PasskeyHere, Receiving, TooYoung, Working, WorkingKey }

    /** [taps] sono le voci da toccare, in ordine, prima della foto: così si vedono anche gli avvisi e i passi dopo il primo. */
    private class Scene(val name: String, val route: String, val case: Case = Case.Complete, @param:StringRes vararg val taps: Int)

    private val scenes = listOf(
        Scene("01-ingresso", Routes.Account, Case.SignedOut),
        Scene("02-casa", Routes.Account),
        Scene("03-casa-manca-codice", Routes.Account, Case.NoCode),
        Scene("04-casa-dati-chiusi", Routes.Account, Case.Locked),
        Scene("05-sicurezza", Routes.AccountSecurity),
        Scene("06-sicurezza-dati-chiusi", Routes.AccountSecurity, Case.Locked),
        Scene("07-passkey", Routes.AccountMethods),
        Scene("08-dispositivi", Routes.AccountDevices),
        Scene("09-app", Routes.AccountApps),
        Scene("10-backup", Routes.AccountBackup),
        Scene("11-codice", Routes.AccountRecoveryCode, Case.CodeReady),
        Scene("12-codice-crea", Routes.AccountRecoveryCode, Case.NoCode),
        Scene("13-passaggio", Routes.AccountQrTransfer),
        Scene("14-attivita", Routes.AccountActivity),
        Scene("15-profilo", Routes.AccountProfile),
        Scene("16-profilo-eliminazione", Routes.AccountProfile, Case.Deleting),
        Scene("17-accedi", Routes.AccountSignIn, Case.SignedOut),
        Scene("18-crea-account", Routes.AccountRegister, Case.SignedOut),
        Scene("19-casa-senza-rete", Routes.Account, Case.Offline),
        Scene("20-dispositivi-senza-rete", Routes.AccountDevices, Case.Offline),
        Scene("21-impostazioni-store", Routes.StoreSettings),
        Scene("22-download", Routes.StoreDownloads),
        Scene("23-luoghi", Routes.AccountPlaces),
        Scene("24-persone", Routes.AccountPeople),
        Scene("25-chat", Routes.AccountChat),
        Scene("26-sicurezza-attesa", Routes.AccountSecurity, Case.Waiting),
        Scene("27-perso", Routes.AccountLost),
        Scene("28-elimina", Routes.AccountProfile, Case.Complete, R.string.hub_delete_account),
        Scene("29-esci", Routes.AccountProfile, Case.Complete, R.string.hub_signout),
        Scene("30-accedi-codice", Routes.AccountSignIn, Case.SignedOut, R.string.hub_signin_recovery),
        Scene("31-passaggio-qr", Routes.AccountQrTransfer, Case.Locked, R.string.hub_show_qr),
        Scene("33-sicurezza-senza-rete", Routes.AccountSecurity, Case.Offline),
        Scene("34-aspetto", Routes.AccountAppearance),
        Scene("35-dispositivi-esito", Routes.AccountDevices, Case.SignedOff),
        Scene("36-persone-dati-chiusi", Routes.AccountPeople, Case.Locked),
        Scene("37-esci-senza-codice", Routes.AccountProfile, Case.NoCode, R.string.hub_signout),
        Scene("38-backup-dati-chiusi", Routes.AccountBackup, Case.Locked),
        Scene("39-codice-salvato", Routes.AccountRecoveryCode, Case.CodeReady, R.string.hub_code_seen),
        Scene("40-passaggio-dati-chiusi", Routes.AccountQrTransfer, Case.Locked),
        Scene("41-casa-attesa", Routes.Account, Case.Waiting),
        Scene("42-casa-dati-chiusi-attesa", Routes.Account, Case.LockedWaiting),
        Scene("43-casa-recupero", Routes.Account, Case.Recovery),
        Scene("44-sicurezza-recupero", Routes.AccountSecurity, Case.Recovery),
        Scene("45-dispositivi-recupero", Routes.AccountDevices, Case.Recovery),
        Scene("46-perso-recupero", Routes.AccountLost, Case.Recovery),
        Scene("47-dispositivi-dati-chiusi", Routes.AccountDevices, Case.Locked),
        Scene("48-perso-dati-chiusi", Routes.AccountLost, Case.Locked),
        Scene("49-sicurezza-fuori", Routes.AccountSecurity, Case.SignedOut),
        Scene("50-esci-codice-da-salvare", Routes.AccountProfile, Case.CodeReady, R.string.hub_signout),
        Scene("51-cambia-chiave", Routes.AccountDevices, Case.ClosingOthers, R.string.hub_signout_others, R.string.acct_signout_others_confirm),
        Scene("53-app-recupero", Routes.AccountApps, Case.Recovery),
        Scene("54-crea-account-no", Routes.AccountRegister, Case.TooYoung),
        Scene("52-passaggio-ricevuto", Routes.AccountQrTransfer, Case.Receiving, R.string.hub_show_qr),
        Scene("55-casa-eliminazione", Routes.Account, Case.Deleting),
        Scene("56-dispositivi-eliminazione", Routes.AccountDevices, Case.Deleting),
        Scene("57-sicurezza-eliminazione", Routes.AccountSecurity, Case.Deleting),
        Scene("58-profilo-recupero", Routes.AccountProfile, Case.Recovery),
        Scene("59-passkey-recupero", Routes.AccountMethods, Case.Recovery),
        Scene("60-esci-recupero", Routes.AccountProfile, Case.Recovery, R.string.hub_signout),
        Scene("61-codice-in-attesa", Routes.AccountRecoveryCode, Case.CodeWaiting),
        Scene("62-anno-da-controllare", Routes.AccountRegister, Case.SignedOut, R.string.hub_create_passkey),
        Scene("63-nome-dispositivo", Routes.AccountSignIn, Case.SignedOut, R.string.acct_device_will_be),
        Scene("64-codice-dopo-recupero", Routes.AccountRecoveryCode, Case.Recovered),
        Scene("65-chiave-da-cambiare", Routes.AccountSecurity, Case.KeyDue),
        Scene("66-casa-due-attese", Routes.Account, Case.TwoWaits),
        Scene("72-profilo-eliminazione-cominciata", Routes.AccountProfile, Case.DeleteStarted),
        Scene("73-esci-in-eliminazione", Routes.AccountProfile, Case.Deleting, R.string.hub_signout),
        Scene("74-passkey-scelta", Routes.AccountMethods, Case.Complete, R.string.acct_passkey_enters),
        Scene("77-rientra", Routes.Account, Case.Forgotten),
        Scene("81-esci-eliminato", Routes.AccountProfile, Case.Gone),
        Scene("82-perso-codice-in-attesa", Routes.AccountLost, Case.CodeWaiting),
        Scene("83-conferma", Routes.AccountSecurity, Case.Confirm),
        Scene("84-passkey-gia-qui", Routes.AccountMethods, Case.PasskeyHere),
        Scene("79-account-eliminato", Routes.Account, Case.Gone),
        Scene("80-dispositivi-rientra", Routes.AccountDevices, Case.Forgotten),
        Scene("78-rientra-pagina", Routes.AccountSignIn, Case.Forgotten),
        Scene("75-allarme-dati-chiusi", Routes.AccountSecurity, Case.Tampered),
        Scene("76-riapri-col-codice", Routes.AccountSecurity, Case.Locked, R.string.hub_reopen_recovery),
        Scene("71-passkey-dati-in-attesa", Routes.AccountMethods, Case.RecoveryOffline),
        Scene("69-codice-dati-chiusi", Routes.AccountRecoveryCode, Case.Locked),
        Scene("70-perso-in-attesa", Routes.AccountLost, Case.TwoWaits),
        Scene("68-passkey-eliminazione-recupero", Routes.AccountMethods, Case.RecoveryDeleting),
        Scene("85-codice-in-corso", Routes.AccountRecoveryCode, Case.Working, R.string.hub_create_recovery),
        Scene("87-riga-in-corso", Routes.AccountDevices, Case.Working, R.string.hub_signout_others, R.string.acct_signout_others_confirm),
        Scene("86-chiave-in-corso", Routes.AccountSecurity, Case.WorkingKey, R.string.acct_key_next_yes),
        Scene("67-disconnetti-recupero", Routes.AccountDevices, Case.Recovery, R.string.hub_signout_others),
    ).filter { only == null || it.name in only }

    @Before
    fun glass() {
        assumeTrue(out != null)
        FluidGlassDiagnostics.resetForTesting()
        FluidGlassDiagnostics.forceShaderVerdictsForTesting(accept = true)
    }

    @After
    fun cleanup() {
        FluidGlassDiagnostics.resetForTesting()
        scope.cancel()
    }

    @Test @Config(qualifiers = "it-rIT-w412dp-h1400dp-xhdpi")
    fun phone() = shoot("telefono", wide = false)

    @Test @Config(qualifiers = "it-rIT-w1205dp-h753dp-land-xhdpi")
    fun tablet() = shoot("tablet", wide = true)

    @Test @Config(qualifiers = "it-rIT-w412dp-h2600dp-xhdpi")
    fun largeText() = shoot("testo200", wide = false, font = 2f, themes = listOf(AppThemeMode.LIGHT))

    @Test @Config(qualifiers = "it-rIT-w412dp-h1400dp-xhdpi")
    fun rightToLeft() = shoot("destra", wide = false, direction = LayoutDirection.Rtl, themes = listOf(AppThemeMode.DARK))

    @Test @Config(qualifiers = "it-rIT-w412dp-h840dp-xhdpi")
    fun profileStates() {
        assumeTrue(scenes.any { it.name == "02-casa" })
        shoot(
            "profilo", wide = false,
            scenes = listOf("centro", "volo", "barra").map { Scene(it, Routes.Account) },
        )
    }

    @Test @Config(qualifiers = "it-rIT-w780dp-h360dp-land-xhdpi")
    fun profileLandscape() {
        assumeTrue(scenes.any { it.name == "02-casa" })
        shoot("profilo-orizzontale", wide = true, scenes = listOf(Scene("barra", Routes.Account)))
    }

    private fun shoot(
        device: String,
        wide: Boolean,
        font: Float = 1f,
        direction: LayoutDirection = LayoutDirection.Ltr,
        themes: List<AppThemeMode> = listOf(AppThemeMode.LIGHT, AppThemeMode.DARK),
        scenes: List<Scene> = this.scenes,
    ) {
        // I dialoghi hanno una finestra loro e leggono la scala dal sistema, non dalla pagina.
        RuntimeEnvironment.setFontScale(font)
        val phones = scenes.map(Scene::case).distinct().associateWithTo(mutableMapOf(), ::phoneFor)
        val lock = compose.runOnIdle { FluidAppLock(compose.activity.application, FluidVault.create(folder.newFolder(), MemoryVaultKeystore())) }
        // Il numero cambia a ogni foto: così la pagina si compone da capo anche se scena e tema sono gli stessi.
        var shot by mutableStateOf(Triple(scenes.first(), themes.first(), 0))
        compose.setContent {
            key(shot) {
                val (scene, theme) = shot
                val phone = phones.getValue(scene.case)
                val preferences = StorePreferences(themeMode = theme.name)
                val state = StoreUiState(isLoading = false, preferences = preferences, apps = catalogue)
                val notices = rememberFluidNotificationHostState()
                CompositionLocalProvider(
                    LocalFluidNotificationHostState provides notices,
                    LocalDensity provides Density(LocalDensity.current.density, font),
                    LocalStoreLayout provides StoreLayout(wide),
                    LocalLayoutDirection provides direction,
                ) {
                    PampaTheme(preferences) {
                        ProvideFluidQr {
                            FluidScreenSurface(Modifier.fillMaxSize()) {
                                val session by phone.host.session.state.collectAsStateWithLifecycle()
                                val hub by phone.host.controller.state.collectAsStateWithLifecycle()
                                val signedIn = session is HostSession.SignedIn
                                when (scene.route) {
                                    Routes.Account -> AccountScreen(
                                        state, {}, {}, session.asAccountState(hub), hub,
                                        rememberAccountOverview(phone.host, signedIn), rememberPeopleSummary(phone.host, signedIn),
                                    )
                                    Routes.StoreSettings -> StoreSettingsPage(state, {}, {}, {}, {}, {}, {}, {}, {})
                                    Routes.StoreDownloads -> StoreDownloadsPage(state, {}, {}, {})
                                    else -> AccountHubPage(scene.route, phone.host, state, lock, {}, {})
                                }
                                Box(Modifier.fillMaxSize()) { FluidNotificationHost(notices, Modifier.align(Alignment.TopCenter)) }
                            }
                        }
                    }
                }
            }
        }
        for (scene in scenes) for (theme in themes) {
            // Chi ha ricevuto i dati non li riceve un'altra volta, e gli altri si fanno uscire una volta sola: qui il dispositivo è nuovo.
            if (scene.case in setOf(Case.Receiving, Case.ClosingOthers, Case.Working, Case.WorkingKey)) phones[scene.case] = phoneFor(scene.case)
            compose.runOnIdle { shot = Triple(scene, theme, shot.third + 1) }
            settle(phones.getValue(scene.case))
            if (device.startsWith("profilo")) {
                if (device == "profilo" && scene.name in setOf("volo", "barra")) {
                    val distance = if (scene.name == "volo") 68f else 155f
                    compose.onNode(hasScrollToNodeAction()).performTouchInput {
                        down(center)
                        moveBy(Offset(0f, -distance * compose.activity.resources.displayMetrics.density), 250)
                        if (scene.name == "barra") {
                            advanceEventTime(200)
                            up()
                        }
                    }
                }
                compose.mainClock.advanceTimeBy(1_200)
                compose.waitForIdle()
            }
            // L'esito arriva a pagina aperta: entrando, quello di prima si cancella.
            if (scene.case == Case.SignedOff) {
                compose.runOnIdle { phones.getValue(scene.case).host.controller.done(R.string.acct_event_device_out) }
                compose.mainClock.advanceTimeBy(1_500)
            }
            if (scene.name.startsWith("62")) listOf("Marta Bianchi", "2016").forEachIndexed { field, value ->
                compose.onAllNodes(hasSetTextAction())[field].performTextReplacement(value)
            }
            for (label in scene.taps) {
                val target = hasText(compose.activity.getString(label)) and hasClickAction()
                // Sul tablet, basso, la voce può stare sotto il bordo: una lista pigra non l'ha ancora composta.
                if (compose.onAllNodes(target).fetchSemanticsNodes().isEmpty()) compose.onNode(hasScrollToNodeAction()).performScrollToNode(target)
                compose.onAllNodes(target)[0].performSemanticsAction(SemanticsActions.OnClick)
                settle(phones.getValue(scene.case))
            }
            if (scene.case == Case.Receiving) {
                checkNotNull(pair).firstScans(photograph(compose.activity.window), compose.onNodeWithTag("hub-transfer-qr").fetchSemanticsNode().boundsInWindow)
                compose.waitUntil(15_000) { phones.getValue(scene.case).host.controller.state.value.run { hasCustody && !transferPolling } }
                settle(phones.getValue(scene.case))
            }
            // Il segno che lavora e l'avviso in basso compaiono poco dopo il tocco.
            if (scene.case == Case.Working || scene.case == Case.WorkingKey) compose.mainClock.advanceTimeBy(1_500)
            if (device == "telefono" && theme == themes.first()) read(scene)
            val image = photograph(compose.activity.window)
            // Un avviso vive in una finestra sua: si posa sopra, col velo che ci metterebbe il telefono.
            ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.let { window ->
                val over = photograph(window)
                Canvas(image).apply {
                    drawColor(Color.argb((window.attributes.dimAmount * 255).toInt(), 0, 0, 0))
                    drawBitmap(over, (image.width - over.width) / 2f, (image.height - over.height) / 2f, null)
                }
                over.recycle()
            }
            val name = "${scene.name}-$device-${if (theme == AppThemeMode.LIGHT) "chiaro" else "scuro"}.png"
            File(checkNotNull(out)).apply { mkdirs() }.resolve(name).outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
            if (scene.name == "volo") compose.onNode(hasScrollToNodeAction()).performTouchInput { up() }
        }
    }

    /**
     * Quello che direbbe TalkBack, una riga per nodo e nell'ordine in cui lo si incontra scorrendo, in `<scena>.lettura.txt`.
     * Ogni cosa che si tocca deve avere un nome e 48 dp, e nessun nodo può dire due volte la stessa frase.
     */
    private fun read(scene: Scene) {
        val lines = mutableListOf<String>()
        val density = compose.activity.resources.displayMetrics.density
        fun visit(node: SemanticsNode) {
            val config = node.config
            val said = config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() } +
                config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text } +
                listOfNotNull(config.getOrNull(SemanticsProperties.EditableText)?.text?.let { "campo «$it»" })
            val click = SemanticsActions.OnClick in config
            if (said.isNotEmpty() || click) {
                lines += listOfNotNull(
                    "titolo".takeIf { SemanticsProperties.Heading in config },
                    config.getOrNull(SemanticsProperties.Role)?.toString() ?: "tocco".takeIf { click },
                    "spento".takeIf { SemanticsProperties.Disabled in config },
                ).joinToString(" ", "[", "] ") + said.joinToString(" | ")
            }
            // Quello che la lista ha composto sotto il bordo non ha ancora una misura.
            if (click && !node.boundsInRoot.isEmpty) {
                assertTrue("${scene.name}: un comando senza nome in ${node.boundsInRoot}", said.any(String::isNotBlank))
                assertTrue(
                    "${scene.name}: «${said.first()}» si tocca in ${node.touchBoundsInRoot.size / density}",
                    node.touchBoundsInRoot.height >= 47.5f * density && node.touchBoundsInRoot.width >= 47.5f * density,
                )
            }
            assertEquals("${scene.name}: detto due volte in «${said.joinToString(" | ")}»", said.size, said.distinct().size)
            node.children.forEach(::visit)
        }
        compose.onAllNodes(isRoot()).fetchSemanticsNodes().forEach(::visit)
        File(checkNotNull(out)).apply { mkdirs() }.resolve("${scene.name}.lettura.txt").writeText(lines.joinToString("\n", postfix = "\n"))
    }

    /** Le righe arrivano da un altro filo: si aspetta che il server finto taccia per tre giri di fila. */
    private fun settle(phone: PeoplePhone) {
        var quiet = 0
        var seen = -1
        repeat(60) {
            compose.waitForIdle()
            val now = phone.account.requests.size
            quiet = if (now == seen && phone.host.controller.state.value.run { !busy && !refreshing }) quiet + 1 else 0
            seen = now
            if (quiet >= 3) return
            Thread.sleep(30)
        }
    }

    /** Gli ultimi due dispositivi dello stesso account: il primo serve a inquadrare il QR del secondo. */
    private var pair: TwoDevices? = null

    private fun phoneFor(case: Case): PeoplePhone {
        if (case == Case.Recovery || case == Case.PasskeyHere || case == Case.Recovered || case == Case.RecoveryDeleting || case == Case.RecoveryOffline || case == Case.Receiving) {
            val devices = TwoDevices(compose.activity.applicationContext, { folder.newFolder() }, scope, withRecoveryCode = case != Case.Receiving) {
                if (case == Case.RecoveryOffline) it.before = { request -> if (request == "GET /v1/keys") throw java.io.IOException("Synthetic offline") }
            }
            pair = devices
            devices.second.account.extraRoutes = routes(case)
            runBlocking {
                devices.second.host.controller.run {
                    perform { refreshProfile() }
                    if (case == Case.Recovered) perform { addPasskey("Galaxy S25", TestCredentials()) }
                    if (case == Case.PasskeyHere) perform { addPasskey(null, TestCredentials(exists = true)) }
                    clearNotice()
                }
            }
            return devices.second.also { it.host.deviceName.choose("Galaxy S25") }
        }
        val phone = PeoplePhone(compose.activity.applicationContext, folder.newFolder(), FakePeopleServer(), scope)
        phone.host.deviceName.choose("Galaxy S25")
        if (case == Case.TooYoung) phone.host.ageGate.allows(Calendar.getInstance().get(Calendar.YEAR) - 10)
        if (case == Case.SignedOut || case == Case.TooYoung) return phone
        phone.account.displayName = "Marta Bianchi"
        phone.signIn()
        runBlocking {
            val controller = phone.host.controller
            if (case != Case.Locked && case != Case.LockedWaiting && case != Case.Tampered) {
                controller.perform { controller.startEncryption(TestCredentials()) }
                if (case != Case.CodeReady && case != Case.CodeWaiting) controller.perform { controller.recoveryCodeSeen() }
            }
            phone.account.extraRoutes = routes(case)
            controller.perform { controller.refreshProfile() }
            if (case == Case.Confirm) {
                // Rientrato, ma la porta di questo dispositivo non è arrivata al server.
                phone.account.nextDevice = SecondDevice
                phone.account.strongRoute = "PUT /v1/keys/doors/device:$SecondDevice"
                phone.signIn(SecondDevice)
                controller.refreshNow()
            }
            if (case == Case.Gone) phone.host.deletionMark.keep((System.currentTimeMillis() - 60_000).toString())
            if (case == Case.Forgotten || case == Case.Gone) {
                phone.account.nextDevice = SecondDevice
                phone.account.forgotten = true
                controller.refreshNow()
            }
            if (case == Case.Tampered) controller.perform { controller.openWithRecovery(RecoveryCode.generate().display, TestCredentials()) }
            if (case == Case.KeyDue || case == Case.WorkingKey) controller.perform { controller.signOutOthers(TestCredentials()) }
            // A metà del lavoro, con la conferma già data: il server non risponde finché la foto non è fatta.
            if (case == Case.Working || case == Case.WorkingKey) {
                controller.perform { controller.openWithPasskey(TestCredentials()) }
                phone.account.before = { if (it in setOf("POST /v1/recovery", "POST /v1/keys/epochs", "POST /v1/devices/sign-out-others")) awaitCancellation() }
            }
            controller.clearNotice()
            if (case == Case.Offline) {
                // Lo Store riaperto senza rete: di prima restano il nome e le chiavi, il server tace.
                phone.restart()
                phone.account.offline = true
                phone.host.controller.refreshNow()
            }
            if (case == Case.Complete || case == Case.ClosingOthers) {
                phone.host.people.activate("Marta Bianchi")
                phone.host.preparePlaces()
                phone.host.placesStore.setAccess("dev.pampa.fluidweather", PlaceAccess.READ)
            }
        }
        return phone
    }

    private fun routes(case: Case): Map<String, JsonObject> {
        val now = System.currentTimeMillis()
        val day = now / 86_400_000
        val hour = 3_600_000L
        fun json(text: String) = Json.parseToJsonElement(text) as JsonObject
        // Entrando col codice il server lo cancella: dopo, finché non se ne fa un altro, non c'è.
        val recovery = case != Case.NoCode && case != Case.Working && case != Case.Recovery && case != Case.PasskeyHere && case != Case.Recovered && case != Case.RecoveryDeleting && case != Case.RecoveryOffline
        val pending = when (case) {
            Case.TwoWaits -> """{"id":"pnd_3","action":"devices.sign_out_others","executeAt":${now + 22 * hour}},
                {"id":"pnd_2","action":"recovery.replace","executeAt":${now + 20 * hour}}"""
            Case.Waiting, Case.LockedWaiting, Case.CodeWaiting -> """{"id":"pnd_2","action":"recovery.replace","executeAt":${now + 20 * hour}}"""
            else -> ""
        }
        return mapOf(
            "GET /v1/account" to json(
                """{"displayName":"Marta Bianchi","createdAt":${now - 92 * 24 * hour},"status":${if (case == Case.Deleting || case == Case.RecoveryDeleting || case == Case.DeleteStarted) """"deleting","deleteAfter":${if (case == Case.DeleteStarted) now - hour else now + 7 * 24 * hour}""" else "\"active\""},
                "methods":{"passkeys":2,"syncedPasskeys":2,"google":false,"recovery":$recovery},"e2e":{"enabled":true,"keyVersion":1},"pending":[$pending]}""",
            ),
            "GET /v1/methods" to json(
                """{"recovery":$recovery,"passkeys":[{"id":"dGVzdA","nickname":null,"provider":"google","synced":true,"createdAt":${now - 92 * 24 * hour},"lastUsedDay":$day,"prfDoor":true},
                {"id":"c-2","nickname":null,"provider":"samsung","synced":true,"createdAt":${now - 11 * 24 * hour},"prfDoor":false}]}""",
            ),
            "GET /v1/devices" to json(
                """{"devices":[{"id":"d1","name":"Galaxy S25","current":true,"lastSeenDay":$day},{"id":"d2","name":"Galaxy Tab S9","lastSeenDay":${day - 1}},
                {"id":"d3","name":"Pixel di casa","lastSeenDay":${day - 23}}]}""",
            ),
            "GET /v1/apps" to json(
                """{"apps":[{"package":"dev.pampa.pampanotes","name":"Pampa Notes","lastDay":$day,"connected":true},
                {"package":"dev.pampa.fluidweather","name":"Fluid Weather","lastDay":$day,"connected":true},
                {"package":"dev.pampa.mail","name":"Pampa Mail","lastDay":${day - 1},"connected":true},
                {"package":"dev.pampa.pampasounds","name":"Pampa Sounds","lastDay":${day - 4},"connected":true},
                {"package":"dev.pampa.fluidify","name":"Fluidify","lastDay":${day - 40},"connected":false}]}""",
            ),
            "GET /v1/backups" to json(
                """{"backups":[{"package":"com.pampa.store","n":7,"epoch":1,"size":18432,"createdAt":${now - 2 * hour}},
                {"package":"com.pampa.store","n":6,"epoch":1,"size":18100,"createdAt":${now - 26 * hour}},
                {"package":"dev.pampa.fluidweather","n":3,"epoch":1,"size":412000,"createdAt":${now - 5 * hour}},
                {"package":"dev.pampa.mail","n":4,"epoch":1,"size":1890000,"createdAt":${now - 27 * hour}},
                {"package":"dev.pampa.pampasounds","n":2,"epoch":1,"size":3120000,"createdAt":${now - 4 * 24 * hour}}]}""",
            ),
            "GET /v1/sync/usage" to json("""{"app":{"bytes":52000,"records":31,"cap":20971520},"account":{"bytes":9120000,"cap":52428800}}"""),
            "GET /v1/security-events" to json(
                """{"events":[{"id":"e6","kind":"sign_in","at":${now - hour},"deviceId":"d2","detail":{"method":"passkey"}},
                {"id":"e5","kind":"action_cancelled","at":${now - 3 * hour},"deviceId":"d1","detail":{"action":"recovery.replace","reason":"seals_mismatch"}},
                {"id":"e4","kind":"device_removed","at":${now - 25 * hour},"deviceId":"d1","detail":{"reason":"lost"}},
                {"id":"e3","kind":"keys_rotated","at":${now - 25 * hour},"deviceId":"d1","detail":{"epoch":2,"kind":"lost"}},
                {"id":"e2","kind":"app_connected","at":${now - 26 * hour},"deviceId":"d1","detail":{"package":"com.pampa.notes"}},
                {"id":"e1","kind":"passkey_added","at":${now - 11 * 24 * hour},"deviceId":"d2","detail":null}]}""",
            ),
        )
    }

    private val catalogue = listOf(
        StoreApp(AppEntry(id = "notes", name = "Pampa Notes", packageName = "dev.pampa.pampanotes"), installedVersion = "2.0.0"),
        StoreApp(AppEntry(id = "weather", name = "Fluid Weather", packageName = "dev.pampa.fluidweather"), installedVersion = "3.1.0"),
        StoreApp(AppEntry(id = "mail", name = "Pampa Mail", packageName = "dev.pampa.mail")),
    )
}

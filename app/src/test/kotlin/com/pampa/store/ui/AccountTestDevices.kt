package com.pampa.store.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Window
import androidx.compose.ui.geometry.Rect
import com.pampa.store.account.HubTestServer
import com.pampa.store.account.PeoplePhone
import com.pampa.store.account.SecondDevice
import com.pampa.store.account.TestCredentials
import dev.antigravity.fluidengine.people.testing.FakePeopleServer
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.robolectric.Shadows.shadowOf

/** Due dispositivi dello stesso account finto: [first] ha la cifratura accesa e legge i dati, [second] è appena entrato. */
internal class TwoDevices(context: Context, folder: () -> File, scope: CoroutineScope, withRecoveryCode: Boolean = false, beforeTheCode: (HubTestServer) -> Unit = {}) {
    val first = PeoplePhone(context, folder(), FakePeopleServer(), scope).apply { account.displayName = "Marta Bianchi"; signIn() }
    val second = PeoplePhone(context, folder(), FakePeopleServer(), scope, account = first.account)

    init {
        runBlocking {
            val old = first.host.controller
            val code = checkNotNull(old.perform { old.startEncryption(TestCredentials()) })
            old.perform { old.recoveryCodeSeen() }
            val new = second.host.controller
            if (withRecoveryCode) {
                first.account.nextDevice = SecondDevice
                beforeTheCode(first.account)
                assertNotNull(new.perform { new.recoveryLogin(code.display) })
            } else {
                second.signIn(SecondDevice)
                new.perform { new.refreshProfile() }
            }
        }
    }

    /** Il primo dispositivo inquadra il QR che il secondo mostra in [area] dello schermo, e dice di sì. */
    fun firstScans(screen: Bitmap, area: Rect) {
        // Si legge prima di agire: dentro l'azione un codice illeggibile passerebbe per un rifiuto dell'account.
        val code = readQr(Bitmap.createBitmap(screen, area.left.toInt(), area.top.toInt(), area.width.toInt(), area.height.toInt()))
        runBlocking {
            val controller = first.host.controller
            assertNotNull(controller.perform { controller.confirmTransfer(controller.inspectTransfer(code), TestCredentials()) })
        }
    }
}

internal fun photograph(window: Window): Bitmap {
    val view = window.decorView
    val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
    var result = -1
    PixelCopy.request(window, image, { result = it }, Handler(Looper.getMainLooper()))
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(PixelCopy.SUCCESS, result)
    return image
}

/**
 * Lo stesso lettore della fotocamera, e come lei più inquadrature un po' storte. Su un'immagine perfettamente dritta ZXing non
 * trova circa un codice su venti, a qualunque misura; inclinati di pochi gradi, come in mano, si leggono tutti.
 */
private fun readQr(image: Bitmap): String = checkNotNull(listOf(3f, 7f, 11f, 15f).firstNotNullOfOrNull { degrees ->
    val frame = Bitmap.createBitmap(image, 0, 0, image.width, image.height, Matrix().apply { postRotate(degrees) }, true)
    val pixels = IntArray(frame.width * frame.height).also { frame.getPixels(it, 0, frame.width, 0, 0, frame.width, frame.height) }
    QrImageDecoder.decode(ByteArray(pixels.size) { (pixels[it] shr 8 and 0xff).toByte() }, frame.width, frame.height, 0)
}) { "Nessuna inquadratura ha letto il QR" }

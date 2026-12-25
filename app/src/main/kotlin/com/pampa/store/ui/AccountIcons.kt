package com.pampa.store.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.ContinuousCornerShape

/**
 * Il colore di un argomento dell'account: uno per argomento, lo stesso in chiaro e in scuro, sulla piastrella e mai sulla riga.
 * Viola app e sincronizzazione, blu accesso e backup, verde acqua dispositivi, verde persone, arancio luoghi e recupero, rosa
 * aspetto e avvisi, ardesia servizio. Il rosso vuol dire solo pericolo e l'ambra solo attenzione.
 *
 * [ink] è il segno: almeno 3:1 anche sul punto più chiaro della piastrella (`AccountIconsTest`).
 */
internal enum class AccountHue(val top: Color, val bottom: Color, val ink: Color = Color.White) {
    Violet(Color(0xFF9A7CFF), Color(0xFF6B45EA)),
    Blue(Color(0xFF4C93FF), Color(0xFF1E62E6)),
    Teal(Color(0xFF14A0A9), Color(0xFF087C8C)),
    Green(Color(0xFF22A65A), Color(0xFF0E8046)),
    Orange(Color(0xFFE96E1A), Color(0xFFD9520C)),
    Pink(Color(0xFFF2568F), Color(0xFFD42F72)),
    Slate(Color(0xFF7C89A1), Color(0xFF57637B)),
    Red(Color(0xFFF25548), Color(0xFFD42F2B)),
    Amber(Color(0xFFFFC83D), Color(0xFFF0A010), ink = Color(0xFF4A2C00)),
}

/** Un livello di un glifo su una griglia di 24: riempito, o a tratto quando [line] è maggiore di zero. */
internal class GlyphLayer(val path: String, val alpha: Float, val line: Float = 0f, val round: Boolean = true)

private const val SoftAlpha = 0.5f

private fun full(path: String) = GlyphLayer(path, 1f)
private fun soft(path: String) = GlyphLayer(path, SoftAlpha)
private fun fullLine(width: Float, path: String, round: Boolean = true) = GlyphLayer(path, 1f, width, round)
private fun softLine(width: Float, path: String, round: Boolean = true) = GlyphLayer(path, SoftAlpha, width, round)

/**
 * Le icone dell'account, disegnate per lo Store: due luci dello stesso segno, quella piena dice la cosa e quella tenue la
 * completa. Il significato sta sempre nella luce piena, perché la tenue non arriva al contrasto di un segno.
 */
internal enum class AccountGlyph(val hue: AccountHue, vararg val layers: GlyphLayer) {
    Profile(
        AccountHue.Violet,
        soft("M6,4.5h12a4,4 0 0 1 4,4v7a4,4 0 0 1 -4,4h-12a4,4 0 0 1 -4,-4v-7a4,4 0 0 1 4,-4z"),
        full("M6.1,10a2.3,2.3 0 1 1 4.6,0a2.3,2.3 0 1 1 -4.6,0z"),
        full("M4.4,15.9C4.4,14.7 6,13.1 8.4,13.1C10.8,13.1 12.4,14.7 12.4,15.9a1,1 0 0 1 -1,1H5.4a1,1 0 0 1 -1,-1z"),
        fullLine(1.9f, "M15,10.2h3.4M15,14.2h2"),
    ),
    Apps(
        AccountHue.Violet,
        full("M5.7,3h2.8a2.7,2.7 0 0 1 2.7,2.7v2.8a2.7,2.7 0 0 1 -2.7,2.7h-2.8a2.7,2.7 0 0 1 -2.7,-2.7v-2.8a2.7,2.7 0 0 1 2.7,-2.7z"),
        soft("M12.8,7.1a4.1,4.1 0 1 1 8.2,0a4.1,4.1 0 1 1 -8.2,0z"),
        soft("M5.7,12.8h2.8a2.7,2.7 0 0 1 2.7,2.7v2.8a2.7,2.7 0 0 1 -2.7,2.7h-2.8a2.7,2.7 0 0 1 -2.7,-2.7v-2.8a2.7,2.7 0 0 1 2.7,-2.7z"),
        full("M15.5,12.8h2.8a2.7,2.7 0 0 1 2.7,2.7v2.8a2.7,2.7 0 0 1 -2.7,2.7h-2.8a2.7,2.7 0 0 1 -2.7,-2.7v-2.8a2.7,2.7 0 0 1 2.7,-2.7z"),
    ),
    Sync(
        AccountHue.Violet,
        fullLine(2.5f, "M4.7,10.6A7.5,7.5 0 0 1 18.7,8.4M19.4,4v4.8h-4.8"),
        softLine(2.5f, "M19.3,13.4A7.5,7.5 0 0 1 5.3,15.6M4.6,20v-4.8h4.8"),
    ),
    Backup(
        AccountHue.Blue,
        soft("M7.3,18.6a4.9,4.9 0 0 1 -.8,-9.73a6.1,6.1 0 0 1 11.7,1.2a4.35,4.35 0 0 1 -.9,8.53z"),
        fullLine(2.5f, "M12,21V12.6M8.6,15.4L12,12l3.4,3.4"),
    ),
    Devices(
        AccountHue.Teal,
        soft("M5.2,4h10a3,3 0 0 1 2.9,2.4H14.6a4,4 0 0 0 -4,4V17H5.2a3,3 0 0 1 -3,-3V7a3,3 0 0 1 3,-3z"),
        full("M14.9,7.8h4a2.9,2.9 0 0 1 2.9,2.9v8a2.9,2.9 0 0 1 -2.9,2.9h-4a2.9,2.9 0 0 1 -2.9,-2.9v-8a2.9,2.9 0 0 1 2.9,-2.9zM16.05,18.1h1.7a0.75,0.75 0 0 1 0.75,0.75v0a0.75,0.75 0 0 1 -0.75,0.75h-1.7a0.75,0.75 0 0 1 -0.75,-0.75v0a0.75,0.75 0 0 1 0.75,-0.75z"),
    ),
    Security(
        AccountHue.Blue,
        full("M12,2.2V8.1A2.3,2.3 0 0 0 10.8,12.36V15A1.2,1.2 0 0 0 12,16.2V21.8C6.9,20 3.5,16.4 3.5,11.3V5.9a1,1 0 0 1 1,-1C7.2,4.8 9.8,4 12,2.2z"),
        soft("M12,2.2C14.2,4 16.8,4.8 19.5,4.9a1,1 0 0 1 1,1V11.3C20.5,16.4 17.1,20 12,21.8V16.2A1.2,1.2 0 0 0 13.2,15V12.36A2.3,2.3 0 0 0 12,8.1z"),
    ),
    ShieldOk(
        AccountHue.Green,
        full("M12,2.2C14.2,4 16.8,4.8 19.5,4.9a1,1 0 0 1 1,1V11.3C20.5,16.4 17.1,20 12,21.8C6.9,20 3.5,16.4 3.5,11.3V5.9a1,1 0 0 1 1,-1C7.2,4.8 9.8,4 12,2.2zM8.81,11.19L10.86,13.24L15.25,8.42A1.15,1.15 0 0 1 16.95,9.98L10.94,16.56L7.19,12.81A1.15,1.15 0 0 1 8.81,11.19z"),
    ),
    ShieldWarning(
        AccountHue.Amber,
        full("M12,2.2C14.2,4 16.8,4.8 19.5,4.9a1,1 0 0 1 1,1V11.3C20.5,16.4 17.1,20 12,21.8C6.9,20 3.5,16.4 3.5,11.3V5.9a1,1 0 0 1 1,-1C7.2,4.8 9.8,4 12,2.2zM12,6.9a1.25,1.25 0 0 1 1.25,1.25v4.2a1.25,1.25 0 0 1 -2.5,0v-4.2a1.25,1.25 0 0 1 1.25,-1.25zM10.6,16.2a1.4,1.4 0 1 1 2.8,0a1.4,1.4 0 1 1 -2.8,0z"),
    ),
    Passkey(
        AccountHue.Blue,
        soft("M4.6,7.4a4,4 0 1 1 8,0a4,4 0 1 1 -8,0z"),
        soft("M1.8,18.4C1.8,15.2 4.8,13 8.6,13c1.5,0 2.8,.3 4,.9c.4,.9 1,1.6 1.8,2.1V18.6a1.5,1.5 0 0 1 -1.5,1.5H3.3a1.5,1.5 0 0 1 -1.5,-1.7z"),
        full("M14.1,10.2a3.9,3.9 0 1 1 7.8,0a3.9,3.9 0 1 1 -7.8,0zM16.75,9.2a1.25,1.25 0 1 1 2.5,0a1.25,1.25 0 1 1 -2.5,0z"),
        full("M16.7,13.4h2.6v1.5l1.5,1.4l-1.5,1.4l1.5,1.5l-2.7,2.7l-1.4,-1.4z"),
    ),
    Recovery(
        AccountHue.Orange,
        softLine(5.6f, "M18.28,9.4A6.8,6.8 0 0 1 18.28,14.6M14.6,18.28A6.8,6.8 0 0 1 9.4,18.28M5.72,14.6A6.8,6.8 0 0 1 5.72,9.4M9.4,5.72A6.8,6.8 0 0 1 14.6,5.72", round = false),
        fullLine(5.6f, "M18.28,14.6A6.8,6.8 0 0 1 14.6,18.28M9.4,18.28A6.8,6.8 0 0 1 5.72,14.6M5.72,9.4A6.8,6.8 0 0 1 9.4,5.72M14.6,5.72A6.8,6.8 0 0 1 18.28,9.4", round = false),
    ),
    People(
        AccountHue.Green,
        soft("M13.8,8.8a3.1,3.1 0 1 1 6.2,0a3.1,3.1 0 1 1 -6.2,0z"),
        soft("M15.5,13.6C19.6,13 22.3,15.2 22.3,18V18.3a1.5,1.5 0 0 1 -1.5,1.5H17.4V18.6C17.4,16.7 16.7,15 15.5,13.6z"),
        full("M4.8,7.7a4,4 0 1 1 8,0a4,4 0 1 1 -8,0z"),
        full("M1.7,18.4C1.7,14.9 4.54,13.3 8.8,13.3C13.06,13.3 15.9,14.9 15.9,18.4a1.6,1.6 0 0 1 -1.6,1.6H3.3a1.6,1.6 0 0 1 -1.6,-1.6z"),
    ),
    Chat(
        AccountHue.Green,
        soft("M12.6,2.8H18a3.7,3.7 0 0 1 3.7,3.7V10.9a3.7,3.7 0 0 1 -3.1,3.65V12.4a5,5 0 0 0 -5,-5H8.9V6.5a3.7,3.7 0 0 1 3.7,-3.7z"),
        full("M6.2,8.9h7a4,4 0 0 1 4,4v2a4,4 0 0 1 -4,4h-7a4,4 0 0 1 -4,-4v-2a4,4 0 0 1 4,-4zM5.05,13.9a1.15,1.15 0 1 1 2.3,0a1.15,1.15 0 1 1 -2.3,0zM8.55,13.9a1.15,1.15 0 1 1 2.3,0a1.15,1.15 0 1 1 -2.3,0zM12.05,13.9a1.15,1.15 0 1 1 2.3,0a1.15,1.15 0 1 1 -2.3,0z"),
        full("M4.6,17.4V21.3a.7,.7 0 0 0 1.15,.54L9.6,18.6z"),
    ),
    Places(
        AccountHue.Orange,
        soft("M6.9,16.9C4.3,17.4 2.8,18.4 2.8,19.5c0,1.7 4.1,2.9 9.2,2.9s9.2,-1.2 9.2,-2.9c0,-1.1 -1.5,-2.1 -4.1,-2.6c-1,1.2 -2,2.2 -2.9,3a3.3,3.3 0 0 1 -4.4,0c-.9,-.8 -1.9,-1.8 -2.9,-3z"),
        full("M12,1.8a7,7 0 0 1 7,7c0,4.3 -3.7,7.6 -6,9.8a1.45,1.45 0 0 1 -2,0c-2.3,-2.2 -6,-5.5 -6,-9.8a7,7 0 0 1 7,-7zM9.3,8.8a2.7,2.7 0 1 1 5.4,0a2.7,2.7 0 1 1 -5.4,0z"),
    ),
    Appearance(
        AccountHue.Pink,
        full("M12,2.4A9.6,9.6 0 0 0 12,21.6zM12,7.4A4.6,4.6 0 0 0 12,16.6z"),
        soft("M12,2.4A9.6,9.6 0 0 1 12,21.6V16.6A4.6,4.6 0 0 0 12,7.4z"),
        full("M12,7.4A4.6,4.6 0 0 1 12,16.6z"),
    ),
    Activity(
        AccountHue.Slate,
        softLine(2f, "M4.2,6.6A9.4,9.4 0 1 1 2.7,13.4M3.6,2.6v4.4h4.4"),
        full("M5.3,12a6.7,6.7 0 1 1 13.4,0a6.7,6.7 0 1 1 -13.4,0zM12,7.6a1.05,1.05 0 0 1 1.05,1.05V11.5l2.1,1.4a1.05,1.05 0 0 1 -1.16,1.75l-2.57,-1.7a1.05,1.05 0 0 1 -.47,-.88V8.65A1.05,1.05 0 0 1 12,7.6z"),
    ),
    Qr(
        AccountHue.Teal,
        full("M5.3,2.8h3.2a2.5,2.5 0 0 1 2.5,2.5v3.2a2.5,2.5 0 0 1 -2.5,2.5h-3.2a2.5,2.5 0 0 1 -2.5,-2.5v-3.2a2.5,2.5 0 0 1 2.5,-2.5zM6.3,5.4h1.2a0.9,0.9 0 0 1 0.9,0.9v1.2a0.9,0.9 0 0 1 -0.9,0.9h-1.2a0.9,0.9 0 0 1 -0.9,-0.9v-1.2a0.9,0.9 0 0 1 0.9,-0.9z"),
        full("M15.5,2.8h3.2a2.5,2.5 0 0 1 2.5,2.5v3.2a2.5,2.5 0 0 1 -2.5,2.5h-3.2a2.5,2.5 0 0 1 -2.5,-2.5v-3.2a2.5,2.5 0 0 1 2.5,-2.5zM16.5,5.4h1.2a0.9,0.9 0 0 1 0.9,0.9v1.2a0.9,0.9 0 0 1 -0.9,0.9h-1.2a0.9,0.9 0 0 1 -0.9,-0.9v-1.2a0.9,0.9 0 0 1 0.9,-0.9z"),
        full("M5.3,13h3.2a2.5,2.5 0 0 1 2.5,2.5v3.2a2.5,2.5 0 0 1 -2.5,2.5h-3.2a2.5,2.5 0 0 1 -2.5,-2.5v-3.2a2.5,2.5 0 0 1 2.5,-2.5zM6.3,15.6h1.2a0.9,0.9 0 0 1 0.9,0.9v1.2a0.9,0.9 0 0 1 -0.9,0.9h-1.2a0.9,0.9 0 0 1 -0.9,-0.9v-1.2a0.9,0.9 0 0 1 0.9,-0.9z"),
        soft("M14.1,13h1.4a1.1,1.1 0 0 1 1.1,1.1v1.4a1.1,1.1 0 0 1 -1.1,1.1h-1.4a1.1,1.1 0 0 1 -1.1,-1.1v-1.4a1.1,1.1 0 0 1 1.1,-1.1zM18.7,17.6h1.4a1.1,1.1 0 0 1 1.1,1.1v1.4a1.1,1.1 0 0 1 -1.1,1.1h-1.4a1.1,1.1 0 0 1 -1.1,-1.1v-1.4a1.1,1.1 0 0 1 1.1,-1.1zM18.7,13h1.4a1.1,1.1 0 0 1 1.1,1.1v1.4a1.1,1.1 0 0 1 -1.1,1.1h-1.4a1.1,1.1 0 0 1 -1.1,-1.1v-1.4a1.1,1.1 0 0 1 1.1,-1.1zM14.1,17.6h1.4a1.1,1.1 0 0 1 1.1,1.1v1.4a1.1,1.1 0 0 1 -1.1,1.1h-1.4a1.1,1.1 0 0 1 -1.1,-1.1v-1.4a1.1,1.1 0 0 1 1.1,-1.1z"),
    ),
    Lost(
        AccountHue.Red,
        soft("M9,1.8h6a3.8,3.8 0 0 1 3.8,3.8v12.8a3.8,3.8 0 0 1 -3.8,3.8h-6a3.8,3.8 0 0 1 -3.8,-3.8v-12.8a3.8,3.8 0 0 1 3.8,-3.8z"),
        full("M12,5.9a1.25,1.25 0 0 1 1.25,1.25v5.2a1.25,1.25 0 0 1 -2.5,0v-5.2a1.25,1.25 0 0 1 1.25,-1.25z"),
        full("M10.5,17a1.5,1.5 0 1 1 3,0a1.5,1.5 0 1 1 -3,0z"),
    ),
    SignOut(
        AccountHue.Slate,
        soft("M6.2,2.6h6a3,3 0 0 1 3,3V7.6L13.6,9.2H10.4a2.8,2.8 0 0 0 0,5.6h3.2l1.6,1.6v2a3,3 0 0 1 -3,3h-6a3,3 0 0 1 -3,-3V5.6a3,3 0 0 1 3,-3z"),
        fullLine(2.5f, "M10.6,12H20.4M17,8.4l3.6,3.6l-3.6,3.6"),
    ),
    Delete(
        AccountHue.Red,
        soft("M9.2,2.2h5.6a1.2,1.2 0 0 1 1.1,.75L16.6,4.6H20a1.35,1.35 0 0 1 0,2.7H4a1.35,1.35 0 0 1 0,-2.7H7.4L8.1,2.95A1.2,1.2 0 0 1 9.2,2.2z"),
        full("M5.1,8.7h13.8l-.85,10.6a2.7,2.7 0 0 1 -2.7,2.5H8.65a2.7,2.7 0 0 1 -2.7,-2.5zM9.75,11.6h0a0.95,0.95 0 0 1 0.95,0.95v5.1a0.95,0.95 0 0 1 -0.95,0.95h0a0.95,0.95 0 0 1 -0.95,-0.95v-5.1a0.95,0.95 0 0 1 0.95,-0.95zM14.25,11.6h0a0.95,0.95 0 0 1 0.95,0.95v5.1a0.95,0.95 0 0 1 -0.95,0.95h0a0.95,0.95 0 0 1 -0.95,-0.95v-5.1a0.95,0.95 0 0 1 0.95,-0.95z"),
    ),
    Store(
        AccountHue.Violet,
        softLine(2.3f, "M8,9V6.6a4,4 0 0 1 8,0V9"),
        full("M6.2,7.6h11.6a2,2 0 0 1 2,1.8l.9,9.2a2.8,2.8 0 0 1 -2.8,3.1H6.1a2.8,2.8 0 0 1 -2.8,-3.1l.9,-9.2a2,2 0 0 1 2,-1.8zM12,10.8a1.15,1.15 0 0 0 -1.15,1.15v2.7H9.5a.75,.75 0 0 0 -.55,1.26l2.5,2.7a.75,.75 0 0 0 1.1,0l2.5,-2.7a.75,.75 0 0 0 -.55,-1.26h-1.35v-2.7A1.15,1.15 0 0 0 12,10.8z"),
    ),
    Downloads(
        AccountHue.Blue,
        soft("M3.6,14h3.2a1.5,1.5 0 0 1 1.4,1l.3,.8a1.5,1.5 0 0 0 1.4,1h4.2a1.5,1.5 0 0 0 1.4,-1l.3,-.8a1.5,1.5 0 0 1 1.4,-1h3.2a1.4,1.4 0 0 1 1.4,1.4v3a3.2,3.2 0 0 1 -3.2,3.2H5.4a3.2,3.2 0 0 1 -3.2,-3.2v-3a1.4,1.4 0 0 1 1.4,-1.4z"),
        fullLine(2.5f, "M12,2.8V12.2M8,8.6l4,4l4,-4"),
    ),
    Link(
        AccountHue.Blue,
        fullLine(2.6f, "M13.9,10.1a4.2,4.2 0 0 0 -5.94,0L4.7,13.36a4.2,4.2 0 0 0 5.94,5.94l1,-1"),
        softLine(2.6f, "M10.1,13.9a4.2,4.2 0 0 0 5.94,0L19.3,10.64a4.2,4.2 0 0 0 -5.94,-5.94l-1,1"),
    ),
    Lock(
        AccountHue.Blue,
        softLine(2.4f, "M7.6,10V7.2a4.4,4.4 0 0 1 8.8,0V10"),
        full("M7.8,9.6h8.4a3.8,3.8 0 0 1 3.8,3.8v4.4a3.8,3.8 0 0 1 -3.8,3.8h-8.4a3.8,3.8 0 0 1 -3.8,-3.8v-4.4a3.8,3.8 0 0 1 3.8,-3.8zM12,12.9a1.8,1.8 0 0 1 .95,3.33V17.6a.95,.95 0 0 1 -1.9,0V16.23A1.8,1.8 0 0 1 12,12.9z"),
    ),
    Install(
        AccountHue.Slate,
        soft("M6.5,2.8h11a2,2 0 0 1 1.8,1.15L21,7.6H3L4.7,3.95A2,2 0 0 1 6.5,2.8z"),
        full("M2.8,9h18.4v9a3.2,3.2 0 0 1 -3.2,3.2H6a3.2,3.2 0 0 1 -3.2,-3.2zM9.7,11.8h4.6a1.1,1.1 0 0 1 1.1,1.1v0a1.1,1.1 0 0 1 -1.1,1.1h-4.6a1.1,1.1 0 0 1 -1.1,-1.1v0a1.1,1.1 0 0 1 1.1,-1.1z"),
    ),
    Notifications(
        AccountHue.Pink,
        full("M12,2a6.5,6.5 0 0 1 6.5,6.5v3.3l1.9,3.1a1.4,1.4 0 0 1 -1.2,2.1H4.8a1.4,1.4 0 0 1 -1.2,-2.1l1.9,-3.1V8.5A6.5,6.5 0 0 1 12,2z"),
        soft("M8.8,18.6h6.4a3.2,3.2 0 0 1 -6.4,0z"),
    ),
    Watch(
        AccountHue.Teal,
        soft("M9.2,1.6h5.6a1,1 0 0 1 1,.8l.5,2.5a8.4,8.4 0 0 0 -8.6,0l.5,-2.5a1,1 0 0 1 1,-.8z"),
        soft("M9.2,22.4h5.6a1,1 0 0 0 1,-.8l.5,-2.5a8.4,8.4 0 0 1 -8.6,0l.5,2.5a1,1 0 0 0 1,.8z"),
        full("M5.1,12a6.9,6.9 0 1 1 13.8,0a6.9,6.9 0 1 1 -13.8,0zM12,7.8a1.05,1.05 0 0 1 1.05,1.05V11.5l2.1,1.4a1.05,1.05 0 0 1 -1.16,1.75l-2.57,-1.7a1.05,1.05 0 0 1 -.47,-.88V8.85A1.05,1.05 0 0 1 12,7.8z"),
    ),
    Licences(
        AccountHue.Slate,
        soft("M8.6,2.2H17a3.4,3.4 0 0 1 3.4,3.4V15.4a3,3 0 0 1 -2,2.8V9.4a5,5 0 0 0 -5,-5H6.2A3,3 0 0 1 8.6,2.2z"),
        full("M6.8,5.8h6.8a3.2,3.2 0 0 1 3.2,3.2v9.6a3.2,3.2 0 0 1 -3.2,3.2h-6.8a3.2,3.2 0 0 1 -3.2,-3.2v-9.6a3.2,3.2 0 0 1 3.2,-3.2zM7.7,10h5a0.9,0.9 0 0 1 0.9,0.9v0a0.9,0.9 0 0 1 -0.9,0.9h-5a0.9,0.9 0 0 1 -0.9,-0.9v0a0.9,0.9 0 0 1 0.9,-0.9zM7.7,13.6h5a0.9,0.9 0 0 1 0.9,0.9v0a0.9,0.9 0 0 1 -0.9,0.9h-5a0.9,0.9 0 0 1 -0.9,-0.9v0a0.9,0.9 0 0 1 0.9,-0.9zM7.7,17.2h2.2a0.9,0.9 0 0 1 0.9,0.9v0a0.9,0.9 0 0 1 -0.9,0.9h-2.2a0.9,0.9 0 0 1 -0.9,-0.9v0a0.9,0.9 0 0 1 0.9,-0.9z"),
    ),
    Waiting(
        AccountHue.Amber,
        soft("M6.8,4h10.4V7c0,2.6 -3.5,3.6 -3.5,5s3.5,2.4 3.5,5v3H6.8V17c0,-2.6 3.5,-3.6 3.5,-5S6.8,9.6 6.8,7z"),
        full("M8.4,19.4c0,-2.6 2.1,-3.4 3.6,-5c1.5,1.6 3.6,2.4 3.6,5z"),
        fullLine(2.4f, "M5.6,3.4h12.8M5.6,20.6h12.8"),
    ),
    Offline(
        AccountHue.Slate,
        soft("M7.3,18.6a4.9,4.9 0 0 1 -.8,-9.73a6.1,6.1 0 0 1 11.7,1.2a4.35,4.35 0 0 1 -.9,8.53z"),
        fullLine(2.5f, "M4.6,4.4L19.8,20.2"),
    ),
    Warning(
        AccountHue.Amber,
        full("M9.6,3.6a2.8,2.8 0 0 1 4.8,0l7.5,13a2.8,2.8 0 0 1 -2.4,4.2H4.5a2.8,2.8 0 0 1 -2.4,-4.2zM12,7.4a1.25,1.25 0 0 1 1.25,1.25v4.2a1.25,1.25 0 0 1 -2.5,0v-4.2a1.25,1.25 0 0 1 1.25,-1.25zM10.6,17a1.4,1.4 0 1 1 2.8,0a1.4,1.4 0 1 1 -2.8,0z"),
    ),
    Settings(
        AccountHue.Slate,
        softLine(2.4f, "M3.5,7.5h17M3.5,16.5h17"),
        full("M12.1,7.5a3.4,3.4 0 1 1 6.8,0a3.4,3.4 0 1 1 -6.8,0zM5.1,16.5a3.4,3.4 0 1 1 6.8,0a3.4,3.4 0 1 1 -6.8,0z"),
    ),
    Channel(
        AccountHue.Teal,
        // Un'ampolla: le versioni che si provano prima.
        soft("M9.6,3.4h4.8V8.9L19.3,17.3A2.9,2.9 0 0 1 16.8,21.6H7.2A2.9,2.9 0 0 1 4.7,17.3L9.6,8.9z"),
        full("M7.6,13.8h8.8L18.9,18.1A2.3,2.3 0 0 1 16.9,21.6H7.1A2.3,2.3 0 0 1 5.1,18.1z"),
        fullLine(2.3f, "M8.6,3.4h6.8"),
    ),
    Info(
        AccountHue.Blue,
        full("M2.6,12a9.4,9.4 0 1 1 18.8,0a9.4,9.4 0 1 1 -18.8,0zM10.55,7.7a1.45,1.45 0 1 1 2.9,0a1.45,1.45 0 1 1 -2.9,0zM12,10.6h0a1.15,1.15 0 0 1 1.15,1.15v4.5a1.15,1.15 0 0 1 -1.15,1.15h0a1.15,1.15 0 0 1 -1.15,-1.15v-4.5a1.15,1.15 0 0 1 1.15,-1.15z"),
    ),
    Add(
        AccountHue.Blue,
        full("M2.6,12a9.4,9.4 0 1 1 18.8,0a9.4,9.4 0 1 1 -18.8,0zM12,6.9a1.2,1.2 0 0 1 1.2,1.2V10.8h2.7a1.2,1.2 0 0 1 0,2.4H13.2v2.7a1.2,1.2 0 0 1 -2.4,0V13.2H8.1a1.2,1.2 0 0 1 0,-2.4h2.7V8.1A1.2,1.2 0 0 1 12,6.9z"),
    ),
    Scan(
        AccountHue.Teal,
        fullLine(2.4f, "M3.6,8.2V6.4A2.8,2.8 0 0 1 6.4,3.6H8.2M15.8,3.6h1.8a2.8,2.8 0 0 1 2.8,2.8V8.2M20.4,15.8v1.8a2.8,2.8 0 0 1 -2.8,2.8H15.8M8.2,20.4H6.4a2.8,2.8 0 0 1 -2.8,-2.8V15.8"),
        soft("M9.6,7.8h4.8a1.8,1.8 0 0 1 1.8,1.8v4.8a1.8,1.8 0 0 1 -1.8,1.8h-4.8a1.8,1.8 0 0 1 -1.8,-1.8v-4.8a1.8,1.8 0 0 1 1.8,-1.8z"),
    ),
    Restore(
        AccountHue.Blue,
        soft("M7.3,18.6a4.9,4.9 0 0 1 -0.8,-9.73a6.1,6.1 0 0 1 11.7,1.2a4.35,4.35 0 0 1 -0.9,8.53z"),
        fullLine(2.5f, "M12,11.4V20M8.6,17L12,20.4l3.4,-3.4"),
    ),
    PersonAdd(
        AccountHue.Green,
        soft("M4.6,7.7a4,4 0 1 1 8,0a4,4 0 1 1 -8,0zM1.5,18.4C1.5,14.9 4.34,13.3 8.6,13.3C12.86,13.3 15.7,14.9 15.7,18.4a1.6,1.6 0 0 1 -1.6,1.6H3.1a1.6,1.6 0 0 1 -1.6,-1.6z"),
        fullLine(2.6f, "M18.5,5.9v6.6M15.2,9.2h6.6"),
    ),
    Find(
        AccountHue.Green,
        soft("M4,10.2a6.2,6.2 0 1 1 12.4,0a6.2,6.2 0 1 1 -12.4,0z"),
        fullLine(2.5f, "M3.6,10.2a6.6,6.6 0 1 1 13.2,0a6.6,6.6 0 1 1 -13.2,0zM15.4,15.4L20.4,20.4"),
    ),
    Nearby(
        AccountHue.Teal,
        full("M9.2,12a2.8,2.8 0 1 1 5.6,0a2.8,2.8 0 1 1 -5.6,0z"),
        fullLine(2.3f, "M7.9,7.9A5.8,5.8 0 0 0 7.9,16.1M16.1,7.9A5.8,5.8 0 0 1 16.1,16.1"),
        softLine(2.3f, "M5.1,5.1A9.76,9.76 0 0 0 5.1,18.9M18.9,5.1A9.76,9.76 0 0 1 18.9,18.9"),
    ),
    Block(
        AccountHue.Slate,
        soft("M4,12a8,8 0 1 1 16,0a8,8 0 1 1 -16,0z"),
        fullLine(2.5f, "M3.6,12a8.4,8.4 0 1 1 16.8,0a8.4,8.4 0 1 1 -16.8,0zM6.2,6.2L17.8,17.8"),
    ),
    Words(
        AccountHue.Green,
        soft("M6.4,3h11.2a4.2,4.2 0 0 1 4.2,4.2v6.4a4.2,4.2 0 0 1 -4.2,4.2h-4.6L8.6,21.5a.85,.85 0 0 1 -1.4,-.65V17.8H6.4a4.2,4.2 0 0 1 -4.2,-4.2V7.2A4.2,4.2 0 0 1 6.4,3z"),
        fullLine(2.4f, "M8,8.6h8M8,12.4h8"),
    ),
    Keys(
        AccountHue.Blue,
        fullLine(2.7f, "M4,15.6a4.2,4.2 0 1 1 8.4,0a4.2,4.2 0 1 1 -8.4,0zM11.4,12.6L19.8,4.2"),
        softLine(2.7f, "M15.6,9.4l2.7,2.7M18.8,6.2l2,2"),
    ),
    AppLock(
        AccountHue.Blue,
        soft("M9,1.8h6a3.8,3.8 0 0 1 3.8,3.8v12.8a3.8,3.8 0 0 1 -3.8,3.8h-6a3.8,3.8 0 0 1 -3.8,-3.8v-12.8a3.8,3.8 0 0 1 3.8,-3.8z"),
        fullLine(1.8f, "M10,11V9.4a2,2 0 0 1 4,0V11"),
        full("M9.6,10.8h4.8a1.6,1.6 0 0 1 1.6,1.6v2.8a1.6,1.6 0 0 1 -1.6,1.6h-4.8a1.6,1.6 0 0 1 -1.6,-1.6v-2.8a1.6,1.6 0 0 1 1.6,-1.6z"),
    ),
    Read(
        AccountHue.Green,
        fullLine(2.5f, "M2.8,12.8l4,4L14.6,8"),
        softLine(2.5f, "M12.4,16.4l.4,.4L20.9,8"),
    ),
    Typing(
        AccountHue.Green,
        soft("M6.4,3.6h11.2a4.2,4.2 0 0 1 4.2,4.2v5.6a4.2,4.2 0 0 1 -4.2,4.2h-4.6L8.6,21.3a.85,.85 0 0 1 -1.4,-.65V17.6H6.4a4.2,4.2 0 0 1 -4.2,-4.2V7.8A4.2,4.2 0 0 1 6.4,3.6z"),
        full("M5.9,10.6a1.5,1.5 0 1 1 3,0a1.5,1.5 0 1 1 -3,0zM10.5,10.6a1.5,1.5 0 1 1 3,0a1.5,1.5 0 1 1 -3,0zM15.1,10.6a1.5,1.5 0 1 1 3,0a1.5,1.5 0 1 1 -3,0z"),
    ),
    Online(
        AccountHue.Green,
        soft("M6.4,7.4a4.2,4.2 0 1 1 8.4,0a4.2,4.2 0 1 1 -8.4,0zM2.6,18.6C2.6,15 5.7,13.3 10.6,13.3c1.3,0 2.5,.1 3.5,.4a5.6,5.6 0 0 0 -1.2,6.5H4.2a1.6,1.6 0 0 1 -1.6,-1.6z"),
        full("M14.2,17.6a3.8,3.8 0 1 1 7.6,0a3.8,3.8 0 1 1 -7.6,0z"),
    ),
    ;

    /** Una freccia che esce, dove si scrive da destra, esce dall'altra parte. */
    private val mirrored get() = this == SignOut

    val image: ImageVector by lazy(LazyThreadSafetyMode.PUBLICATION) {
        ImageVector.Builder("account.$name", 24.dp, 24.dp, 24f, 24f, autoMirror = mirrored).apply {
            for (layer in layers) {
                val paint = SolidColor(Color.Black)
                val filled = layer.line == 0f
                addPath(
                    pathData = addPathNodes(layer.path),
                    pathFillType = PathFillType.EvenOdd,
                    fill = paint.takeIf { filled },
                    fillAlpha = layer.alpha,
                    stroke = paint.takeUnless { filled },
                    strokeAlpha = layer.alpha,
                    strokeLineWidth = layer.line,
                    strokeLineCap = if (layer.round) StrokeCap.Round else StrokeCap.Butt,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()
    }
}

/** Il lato di serie: quello di una riga dell'account. */
internal val AccountIconSize: Dp = 40.dp

/** La piastrella con l'icona. Decorativa: la riga o il titolo accanto dicono già che cos'è. */
@Composable
internal fun AccountIcon(
    glyph: AccountGlyph,
    modifier: Modifier = Modifier,
    size: Dp = AccountIconSize,
    hue: AccountHue = glyph.hue,
) {
    val shape = remember(size) { ContinuousCornerShape(size * 0.3125f) }
    val fill = remember(hue) { Brush.verticalGradient(listOf(hue.top, hue.bottom)) }
    Box(
        modifier
            .size(size)
            .background(fill, shape)
            .border(size / 80, EdgeLight, shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(glyph.image, contentDescription = null, modifier = Modifier.size(size * 0.62f), tint = hue.ink)
    }
}

/** Il filo di luce sul bordo alto della piastrella, come sul vetro dell'engine. */
private val EdgeLight = Brush.verticalGradient(0f to Color.White.copy(alpha = 0.38f), 0.5f to Color.Transparent)

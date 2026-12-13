package com.hacknyang.pvm.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import com.hacknyang.pvm.R
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The HackNyang series look, in the colour of this product. Every product of the series has one
 * accent; 금고냥 takes orange (owner's choice, 2026-12-12), which no other member uses (red, sky, cyan, yellow, green, purple).
 */
object Brand {
    /** Header band and lock screen, as on the series cards. */
    val Night = Color(0xFF111827)
    val NightRaised = Color(0xFF1C2537)

    /**
     * The working colour is a calm trust blue, as most security apps use (HackNyang, 2026-12-13: orange
     * everywhere read as childish). Light blue on the dark band; [AccentDeep] is ink on white, 7:1.
     */
    val Accent = Color(0xFF60A5FA)
    val AccentDeep = Color(0xFF1D4ED8)
    val AccentMist = Color(0xFFEAF1FF)

    /** The series mark only: the orange of the cat's padlock, "PVC" and the paw. Nowhere else. */
    val Mark = Color(0xFFFFA01E)

    val Ink = Color(0xFF1A2030)
    val Slate = Color(0xFF5F6778)
    val Line = Color(0xFFE8EBF1)
    val Page = Color(0xFFEBF0F7)
    val Card = Color.White

    val Danger = Color(0xFFC62F2F)
    val DangerMist = Color(0xFFFDEDED)
    /**
     * Safety green, pale and calm (HackNyang, 2026-12-13: deep green reads childish). Used only for
     * "safe / passed" signals, never as a brand colour. [Good] for icons and bars, [GoodInk] for
     * words on white (4.5:1), [GoodMist] as a soft ground.
     */
    val Good = Color(0xFF3DAE7C)
    val GoodInk = Color(0xFF1F7A55)
    val GoodMist = Color(0xFFEAF7F0)

    // Robot head
    internal val Helmet = Color(0xFFEEF1F5)
    internal val HelmetShade = Color(0xFFB9C0CC)
    internal val Visor = Color(0xFF151B27)
}

/**
 * 금고냥 himself: HackNyang's own picture (2026-12-13), cut out of the series card, used as it is.
 * Kept with the picture's own navy ground, in a rounded tile, so its edges stay clean on light\n * screens too. [badge] is kept for callers; the padlock is part of the picture.
 */
@Composable
fun Mascot(size: Dp, modifier: Modifier = Modifier, @Suppress("UNUSED_PARAMETER") badge: Boolean = true) {
    Image(
        painter = painterResource(R.drawable.mascot),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier.size(size).clip(RoundedCornerShape(size * 0.22f)),
    )
}
/** The series paw, filled. */
@Composable
fun Paw(size: Dp, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        val s = this.size.width / 24f
        drawOval(color, Offset(6.5f * s, 11.5f * s), Size(11f * s, 9f * s))
        drawOval(color, Offset(3f * s, 7.5f * s), Size(4f * s, 5f * s))
        drawOval(color, Offset(17f * s, 7.5f * s), Size(4f * s, 5f * s))
        drawOval(color, Offset(7.5f * s, 3f * s), Size(4f * s, 5.5f * s))
        drawOval(color, Offset(12.5f * s, 3f * s), Size(4f * s, 5.5f * s))
    }
}

/** Thin line icons on a 24 grid, as on the series cards. Tinted by Icon(). */
object LineIcons {
    private fun icon(name: String, vararg paths: String): ImageVector {
        val b = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        for (d in paths) {
            b.addPath(
                addPathNodes(d),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
        return b.build()
    }

    val Lock = icon("lock", "M6 11h12a1 1 0 0 1 1 1v7a2 2 0 0 1 -2 2H7a2 2 0 0 1 -2 -2v-7a1 1 0 0 1 1 -1z", "M8 11V7.5a4 4 0 0 1 8 0V11", "M12 15v2.5")
    val Key = icon("key", "M8 9.5a4.5 4.5 0 1 0 0.01 0", "M11.2 12.6L20 4", "M16.5 7.5l2 2", "M14.5 9.5l1.5 1.5")
    val Shield = icon("shield", "M12 3l7 3v5c0 4.6 -3 8.4 -7 10c-4 -1.6 -7 -5.4 -7 -10V6z", "M9 12l2 2l4 -4.5")
    val Copy = icon("copy", "M10 9h9a1 1 0 0 1 1 1v9a1 1 0 0 1 -1 1h-9a1 1 0 0 1 -1 -1v-9a1 1 0 0 1 1 -1z", "M15 9V5a1 1 0 0 0 -1 -1H5a1 1 0 0 0 -1 1v9a1 1 0 0 0 1 1h4")
    val Search = icon("search", "M10.5 4a6.5 6.5 0 1 0 0.01 0", "M15.5 15.5L20 20")
    val Sliders = icon("sliders", "M4 7h4", "M12 7h8", "M10 5a2 2 0 1 0 0.01 0", "M4 12h10", "M18 12h2", "M16 10a2 2 0 1 0 0.01 0", "M4 17h2", "M10 17h10", "M8 15a2 2 0 1 0 0.01 0")
    val Star = icon("star", "M12 3.5l2.6 5.3l5.8 0.8l-4.2 4.1l1 5.8L12 16.8l-5.2 2.7l1 -5.8l-4.2 -4.1l5.8 -0.8z")
    val Eye = icon("eye", "M2.5 12c2.2 -4.2 5.5 -6.5 9.5 -6.5s7.3 2.3 9.5 6.5c-2.2 4.2 -5.5 6.5 -9.5 6.5S4.7 16.2 2.5 12z", "M12 9a3 3 0 1 0 0.01 0")
    val EyeOff = icon("eyeoff", "M2.5 12c2.2 -4.2 5.5 -6.5 9.5 -6.5s7.3 2.3 9.5 6.5c-2.2 4.2 -5.5 6.5 -9.5 6.5S4.7 16.2 2.5 12z", "M12 9a3 3 0 1 0 0.01 0", "M4 4l16 16")
    val Pencil = icon("pencil", "M4 20l1 -4.5L15.5 5a2 2 0 0 1 3 3L8 18.5z", "M13.5 7l3 3")
    val Plus = icon("plus", "M12 5v14", "M5 12h14")
    val Trash = icon("trash", "M4.5 7h15", "M9.5 7V4.5h5V7", "M6.5 7l1 13h9l1 -13", "M10 11v5", "M14 11v5")
    val Fingerprint = icon(
        "fingerprint",
        "M6.5 17.5c-1 -1.8 -1.5 -3.8 -1.5 -6a7 7 0 0 1 14 0c0 1.5 -0.2 3 -0.6 4.5",
        "M9.5 20c-0.8 -2.2 -1.3 -4.8 -1.3 -8.5a3.8 3.8 0 0 1 7.6 0c0 2.6 -0.3 4.8 -0.9 6.8",
        "M12 11.5v2.5c0 2.3 -0.4 4.3 -1.1 6.2",
    )
    val Download = icon("download", "M12 4v11", "M7.5 10.5L12 15l4.5 -4.5", "M5 19.5h14")
    val Restore = icon("restore", "M4.5 12a7.5 7.5 0 1 0 2.2 -5.3", "M4.5 4.5v4.5H9")
    val Card = icon("card", "M5 6h14a2 2 0 0 1 2 2v8a2 2 0 0 1 -2 2H5a2 2 0 0 1 -2 -2V8a2 2 0 0 1 2 -2z", "M7 11h4", "M7 14h7")
    val ChevronRight = icon("chev", "M9.5 6l6 6l-6 6")
    val Check = icon("check", "M12 3a9 9 0 1 0 0.01 0", "M8 12.5l2.8 2.8L16 9.8")
    val Swap = icon("swap", "M5 8h13", "M15 5l3 3l-3 3", "M19 16H6", "M9 13l-3 3l3 3")
    val Alert = icon("alert", "M12 4l9 15.5H3z", "M12 10v4", "M12 17v0.2")
    val Info = icon("info", "M12 3a9 9 0 1 0 0.01 0", "M12 11v5.5", "M12 7.8v0.2")
    val Globe = icon("globe", "M12 3a9 9 0 1 0 0.01 0", "M3 12h18", "M12 3c2.5 2.6 3.7 5.6 3.7 9s-1.2 6.4 -3.7 9c-2.5 -2.6 -3.7 -5.6 -3.7 -9S9.5 5.6 12 3z")
    val Clock = icon("clock", "M12 3a9 9 0 1 0 0.01 0", "M12 7v5l3.5 2")
    val Sparkle = icon("sparkle", "M12 3v4", "M12 17v4", "M3 12h4", "M17 12h4", "M6 6l2.5 2.5", "M15.5 15.5L18 18", "M6 18l2.5 -2.5", "M15.5 8.5L18 6")
    val Logout = icon("logout", "M14 4h4a2 2 0 0 1 2 2v12a2 2 0 0 1 -2 2h-4", "M10 8l-4 4l4 4", "M6 12h10")
    val Import = icon("import", "M10 4H6a2 2 0 0 0 -2 2v12a2 2 0 0 0 2 2h4", "M14 8l4 4l-4 4", "M18 12H8")
    val Off = icon("off", "M12 3a9 9 0 1 0 0.01 0", "M5.7 5.7l12.6 12.6")
    val Box = icon("box", "M4 7.5L12 4l8 3.5v9L12 20l-8 -3.5z", "M4 7.5L12 11l8 -3.5", "M12 11v9")
}

package com.shaderlay.app.ui

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.border
import androidx.compose.runtime.collectAsState
import com.shaderlay.app.core.AppIcon
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shaderlay.app.R

/** True-black flat: elevation by lightness, colour only on data. */
object Ink {
    val ground = Color(0xFF000000)
    val surface = Color(0xFF111111)
    val raised = Color(0xFF2A2A2A)
    val control = Color(0xFF444444)
    val text = Color(0xFFFFFFFF)
    val muted = Color(0xFFB4B4B4)
    val faint = Color(0xFF949494)
    val nav = Color(0xFFBBBBBB)

    /** P1 phosphor green: the one data hue (the game area, live status). Never on buttons or tabs. */
    val phosphor = Color(0xFF5CF08A)
    val phosphorDim = Color(0xFF13281A)
    val negative = Color(0xFFE5566F)
    val negativeBg = Color(0xFF2C1A20)
}

object Shapes {
    val card = RoundedCornerShape(20.dp)
    val inner = RoundedCornerShape(12.dp)
    val pill = RoundedCornerShape(999.dp)
}

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun inter(weight: Int) = Font(
    R.font.inter,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

val InterFamily = FontFamily(inter(400), inter(500), inter(600))

object Type {
    private fun s(size: Int, weight: Int, line: Int, color: Color = Ink.text) = TextStyle(
        fontFamily = InterFamily,
        fontSize = size.sp,
        lineHeight = line.sp,
        fontWeight = FontWeight(weight),
        color = color,
        textAlign = TextAlign.Start,
    )
    val title = s(26, 600, 32)
    val section = s(18, 600, 24)
    val tab = s(16, 500, 22)
    val body = s(15, 400, 22)
    val bodyMedium = s(15, 500, 22)
    val small = s(13, 400, 18, Ink.muted)
    val figure = s(15, 500, 22).copy(fontFeatureSettings = "tnum")
    val stat = s(20, 500, 26).copy(fontFeatureSettings = "tnum")
}

@Composable
fun ShaderlayTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Ink.text,
            onPrimary = Ink.ground,
            background = Ink.ground,
            surface = Ink.ground,
            onSurface = Ink.text,
            onSurfaceVariant = Ink.muted,
            surfaceContainer = Ink.surface,
            surfaceContainerHigh = Ink.raised,
            outline = Ink.control,
            error = Ink.negative,
        ),
        typography = Typography(
            bodyLarge = Type.body,
            bodyMedium = Type.body,
            labelLarge = Type.bodyMedium,
        ),
        content = content,
    )
}

/** Easing curves. Entrances use [out] or [expo]; nothing overshoots. */
object Motion {
    /** Entrances and moves under ~600 ms. */
    val out = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

    /** Long reveals: the wordmark, a step arriving, a bar filling. */
    val expo = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)

    /** Something leaving for good; short. */
    val exit = CubicBezierEasing(0.55f, 0.055f, 0.675f, 0.19f)

    /** Whether the system lets apps animate ("Remove animations" off, duration scale above 0). */
    fun enabled(context: Context): Boolean =
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
}

/** A visible ring in the icon's color when a control has controller or keyboard focus. */
fun Modifier.focusRing(shape: Shape = Shapes.pill): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    val hue by AppIcon.current.collectAsState()
    this
        .onFocusChanged { focused = it.isFocused }
        .then(if (focused) Modifier.border(2.dp, hue.hue, shape) else Modifier)
}

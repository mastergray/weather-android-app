package com.mastergray.weather

import androidx.compose.foundation.Image  // Displays a drawable in the Compose layout
import androidx.compose.foundation.background  // Paints a surface behind content
import androidx.compose.foundation.clickable  // Attaches tap handling to a Compose element
import androidx.compose.foundation.interaction.MutableInteractionSource  // Tracks interactions with a control
import androidx.compose.foundation.interaction.collectIsPressedAsState  // Exposes pressed state for button feedback
import androidx.compose.foundation.layout.*  // Sizes, spaces, and arranges screen elements
import androidx.compose.material3.Text  // Displays labels and weather readings
import androidx.compose.runtime.*  // Tracks composition state and manages effects
import androidx.compose.ui.Alignment  // Positions content within its layout
import androidx.compose.ui.Modifier  // Configures layout, drawing, and interaction
import androidx.compose.ui.draw.drawBehind  // Renders custom decoration behind content
import androidx.compose.ui.graphics.PathEffect  // Defines the dashed focus outline
import androidx.compose.ui.graphics.drawscope.Stroke  // Draws an outline with the requested width
import androidx.compose.ui.geometry.Size  // Specifies dimensions for custom drawing
import androidx.compose.ui.geometry.Offset  // Specifies coordinates for custom drawing
import androidx.compose.ui.graphics.Color  // Defines colors for window chrome and content
import androidx.compose.ui.res.painterResource  // Loads pixel artwork from drawable resources
import androidx.compose.ui.semantics.Role  // Identifies the kind of control to accessibility services
import androidx.compose.ui.text.font.FontWeight  // Sets emphasis for text
import androidx.compose.ui.unit.*  // Supplies density-independent sizes and text units

internal val navy = Color(0xff000080)
internal val silver = Color(0xffc3c3c3)
internal val desktop = Color(0xff008080)
private val shadow = Color(0xff777777)

// :: modifier.(BOOL) -> modifier
// Draws raised or recessed two-tone edges around the modified element.
internal fun Modifier.bevel(inset: Boolean = false) = drawBehind {
    val px = 1.dp.toPx().coerceAtLeast(1f)
    // :: INT, color, color -> UNIT
    // Paints one pair of highlight and shadow edges at the given inset.
    fun edges(n: Int, upper: Color, lower: Color) {
        val a = (n + 0.5f) * px
        val right = size.width - a
        val bottom = size.height - a
        drawLine(upper, Offset(a, bottom), Offset(a, a), px)
        drawLine(upper, Offset(a, a), Offset(right, a), px)
        drawLine(lower, Offset(right, a), Offset(right, bottom), px)
        drawLine(lower, Offset(right, bottom), Offset(a, bottom), px)
    }
    edges(0, if (inset) shadow else Color.White, if (inset) Color.White else Color.Black)
    edges(1, if (inset) Color.Black else silver, if (inset) silver else shadow)
}

// :: modifier.(BOOL) -> modifier
// Draws the dotted focus rectangle on the active tab.
internal fun Modifier.tabFocus(selected: Boolean): Modifier {
    if (!selected) return this
    return drawBehind {
        val inset = 4.dp.toPx()
        val dash = 1.dp.toPx()
        drawRect(Color.DarkGray, Offset(inset, inset), Size(size.width - 2 * inset, size.height - 2 * inset),
            style = Stroke(width = dash, pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash))))
    }
}

// :: INT, dp, STRING? -> UNIT
// Displays a weather or command drawable at the requested size.
@Composable
internal fun PixelIcon(id: Int, size: Dp, description: String? = null) {
    Image(painterResource(id), contentDescription = description, Modifier.size(size))
}

// :: STRING, modifier, BOOL, INT?, (VOID -> UNIT) -> UNIT
// Renders a beveled command button with press feedback and accessible button semantics.
@Composable
internal fun Command(label: String, modifier: Modifier = Modifier, enabled: Boolean = true,
                     icon: Int? = null, action: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Row(modifier.heightIn(min = 48.dp).background(silver).bevel(pressed)
        .clickable(interactionSource = interaction, indication = null, enabled = enabled,
            role = Role.Button, onClick = action).padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)) {
        if (icon != null) PixelIcon(icon, 18.dp)
        Text(label, color = if (enabled) Color.Black else Color.DarkGray, fontSize = 15.sp, lineHeight = 18.sp)
    }
}

// :: STRING -> UNIT
// Draws a navy section header across its panel.
@Composable
internal fun Caption(title: String) {
    Text(title, Modifier.fillMaxWidth().background(navy).padding(horizontal = 8.dp, vertical = 3.dp),
        color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 20.sp)
}

// :: place.() -> STRING
// Formats a ZIP with its custom name or resolved locality when available.
internal fun Place.displayLabel(): String {
    val label = name.takeIf { it.isNotBlank() && it != zip } ?: locality
    return label?.let { "$it ($zip)" } ?: "ZIP $zip"
}

// :: STRING, BOOL -> INT?
// Matches weather wording to a pixel icon, accounting for daylight.
internal fun conditionIcon(text: String, day: Boolean): Int? {
    val s = text.lowercase()
    return when {
        "tornado" in s -> R.drawable.w95_tornado
        "hurricane" in s || "tropical storm" in s -> R.drawable.w95_hurricane
        "thunder" in s || "t-storm" in s -> R.drawable.w95_storm
        "freezing rain" in s || "freezing drizzle" in s || "ice" in s -> R.drawable.w95_ice
        "mix" in s || "sleet" in s || ("rain" in s && "snow" in s) -> R.drawable.w95_mix
        "snow" in s || "flurr" in s || "blizzard" in s -> R.drawable.w95_snow
        "rain" in s || "drizzle" in s || "shower" in s -> R.drawable.w95_rain
        "fog" in s || "mist" in s || "haze" in s || "smoke" in s -> R.drawable.w95_fog
        "partly" in s || "mostly sunny" in s || "mostly clear" in s || "few cloud" in s ->
            if (day) R.drawable.w95_partly else R.drawable.w95_night_partly
        "cloud" in s || "overcast" in s -> if (day) R.drawable.w95_cloud else R.drawable.w95_night_cloud
        "sun" in s || "clear" in s || "fair" in s -> if (day) R.drawable.w95_sun else R.drawable.w95_moon
        "wind" in s || "breez" in s -> R.drawable.w95_wind
        else -> null
    }
}

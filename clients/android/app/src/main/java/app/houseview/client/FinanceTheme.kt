package app.houseview.client

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Finance web's dark palette. Keep the brighter blue for labels on navy.
internal val Ink = Color(0xFF111522)
internal val Deep = Color(0xFF171D2E)
internal val Raised = Color(0xFF222A41)
internal val Hairline = Color(0xFF2D354B)
internal val Ice = Color(0xFF91A6FF)
internal val Cobalt = Color(0xFF2844F4)
internal val Selected = Color(0xFF28315B)
internal val Frost = Color(0xFFF0F3FF)
internal val Muted = Color(0xFFA6B1C8)
internal val Positive = Color(0xFF5BD6B2)
internal val Warning = Color(0xFFFF9481)
internal val Scheme = darkColorScheme(
    primary=Ice, onPrimary=Ink, primaryContainer=Selected, onPrimaryContainer=Frost,
    secondary=Ice, onSecondary=Ink, secondaryContainer=Raised, onSecondaryContainer=Frost,
    tertiary=Color(0xFFCE9EFF), onTertiary=Ink, error=Warning,
    background=Ink, onBackground=Frost, surface=Deep, onSurface=Frost,
    surfaceVariant=Raised, onSurfaceVariant=Muted, surfaceTint=Color.Transparent,
    surfaceContainerLowest=Ink, surfaceContainerLow=Deep, surfaceContainer=Deep,
    surfaceContainerHigh=Raised, surfaceContainerHighest=Hairline,
    outline=Color(0xFF53607E), outlineVariant=Hairline,
)
private fun type(size:Int, height:Int, weight:FontWeight, tracking:Float) =
    TextStyle(fontSize=size.sp, lineHeight=height.sp, fontWeight=weight,
        letterSpacing=tracking.sp, fontFeatureSettings="tnum")
internal val HouseType = Typography(
    headlineLarge=type(32,38,FontWeight.Bold,-1.0f),
    headlineSmall=type(25,31,FontWeight.Bold,-.8f),
    titleLarge=type(22,27,FontWeight.Bold,-.65f),
    titleMedium=type(16,21,FontWeight.SemiBold,-.3f),
    titleSmall=type(14,19,FontWeight.SemiBold,-.18f),
    bodyLarge=type(16,23,FontWeight.Normal,-.18f),
    bodyMedium=type(14,20,FontWeight.Normal,-.15f),
    bodySmall=type(12,16,FontWeight.Normal,-.1f),
    labelLarge=type(14,19,FontWeight.SemiBold,-.18f),
    labelMedium=type(12,16,FontWeight.SemiBold,.05f)
)
private val houseShapes=Shapes(small=RoundedCornerShape(9.dp), medium=RoundedCornerShape(12.dp),
    large=RoundedCornerShape(16.dp), extraLarge=RoundedCornerShape(20.dp))

@Composable internal fun HouseTheme(content:@Composable () -> Unit) {
    MaterialTheme(colorScheme=Scheme, typography=HouseType, shapes=houseShapes, content=content)
}

package tw.taichung.trafficreport.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val LightColors = lightColorScheme(
    primary = Color(0xFF0F4C81),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD6E6FA),
    onPrimaryContainer = Color(0xFF082B4B),
    secondary = Color(0xFF1E6F5C),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCFF2E7),
    onSecondaryContainer = Color(0xFF0A382E),
    tertiary = Color(0xFFD97706),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFEBC2),
    onTertiaryContainer = Color(0xFF472500),
    error = Color(0xFFC62828),
    background = Color(0xFFF6F8FB),
    surface = Color.White,
    surfaceVariant = Color(0xFFE8EEF5)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8CC4FF),
    onPrimary = Color(0xFF002E57),
    primaryContainer = Color(0xFF0D4475),
    onPrimaryContainer = Color(0xFFD6E6FA),
    secondary = Color(0xFF7CE0C3),
    onSecondary = Color(0xFF00382B),
    secondaryContainer = Color(0xFF0F5142),
    onSecondaryContainer = Color(0xFFCFF2E7),
    tertiary = Color(0xFFFFC15E),
    onTertiary = Color(0xFF452400),
    background = Color(0xFF0F1419),
    surface = Color(0xFF171E26),
    surfaceVariant = Color(0xFF232D38)
)

@Composable
fun TaichungTrafficTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val ctx = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}

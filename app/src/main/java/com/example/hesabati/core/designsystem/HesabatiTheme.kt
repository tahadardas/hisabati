package com.example.hesabati.core.designsystem

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R

// ======================== HESABATI EMERALD PREMIUM COLOR TOKENS ========================

object HesabatiPalette {
    val EmeraldDeep = Color(0xFF103E35)
    val EmeraldPrimary = Color(0xFF16856C)
    val EmeraldSoft = Color(0xFFE6F3EF)
    val AccentGold = Color(0xFFD5B36D)
    val AccentGoldSoft = Color(0xFFFBF5E7)

    val LightBackground = Color(0xFFF8F7F3)
    val LightSurface = Color(0xFFFFFFFF)
    val LightSurfaceVariant = Color(0xFFF0EFE9)
    val LightOutline = Color(0xFFDDE2DF)
    val LightTextPrimary = Color(0xFF172622)
    val LightTextSecondary = Color(0xFF677671)

    // Thoughtful Dark Emerald Identity (never pure #000000 black)
    val DarkBackground = Color(0xFF0C1614)
    val DarkSurface = Color(0xFF13221F)
    val DarkSurfaceVariant = Color(0xFF1B2F2B)
    val DarkOutline = Color(0xFF28423D)
    val DarkTextPrimary = Color(0xFFEDF3F1)
    val DarkTextSecondary = Color(0xFF9EB0AA)
    val DarkEmeraldAccent = Color(0xFF2CB596)

    // Semantic Financial Colors (FIX 37: >= 4.5:1 WCAG AA contrast pairs)
    val Income = Color(0xFF0B604C)
    val IncomeContainer = Color(0xFFE6F3EF)
    val OnIncomeContainer = Color(0xFF0B604C)
    val IncomeDark = Color(0xFF34C9A7)
    val IncomeContainerDark = Color(0xFF10382E)
    val OnIncomeContainerDark = Color(0xFF7CE8CC)

    val Expense = Color(0xFFA12C32)
    val ExpenseContainer = Color(0xFFFCEAEA)
    val OnExpenseContainer = Color(0xFFA12C32)
    val ExpenseDark = Color(0xFFEF6C6C)
    val ExpenseContainerDark = Color(0xFF3E191B)
    val OnExpenseContainerDark = Color(0xFFFFB4B4)

    val Warning = Color(0xFF79500B)
    val WarningContainer = Color(0xFFFBF1DB)
    val OnWarningContainer = Color(0xFF79500B)
    val WarningDark = Color(0xFFE5B153)
    val WarningContainerDark = Color(0xFF3B2B10)
    val OnWarningContainerDark = Color(0xFFFFD68A)

    val Transfer = Color(0xFF22578F)
    val TransferContainer = Color(0xFFEAF2FC)
    val OnTransferContainer = Color(0xFF22578F)
    val TransferDark = Color(0xFF68A7E8)
    val TransferContainerDark = Color(0xFF132D47)
    val OnTransferContainerDark = Color(0xFF9AC9F9)
}

@Immutable
data class HesabatiSemanticColors(
    val income: Color,
    val expense: Color,
    val warning: Color,
    val transfer: Color,
    val incomeContainer: Color = HesabatiPalette.IncomeContainer,
    val onIncomeContainer: Color = HesabatiPalette.OnIncomeContainer,
    val expenseContainer: Color = HesabatiPalette.ExpenseContainer,
    val onExpenseContainer: Color = HesabatiPalette.OnExpenseContainer,
    val warningContainer: Color = HesabatiPalette.WarningContainer,
    val onWarningContainer: Color = HesabatiPalette.OnWarningContainer,
    val transferContainer: Color = HesabatiPalette.TransferContainer,
    val onTransferContainer: Color = HesabatiPalette.OnTransferContainer,
    val gold: Color,
    val goldContainer: Color,
    val emeraldDeep: Color,
    val cardBorder: Color,
    val textSecondary: Color
)

val LocalHesabatiColors = staticCompositionLocalOf {
    HesabatiSemanticColors(
        income = HesabatiPalette.Income,
        expense = HesabatiPalette.Expense,
        warning = HesabatiPalette.Warning,
        transfer = HesabatiPalette.Transfer,
        gold = HesabatiPalette.AccentGold,
        goldContainer = HesabatiPalette.AccentGoldSoft,
        emeraldDeep = HesabatiPalette.EmeraldDeep,
        cardBorder = HesabatiPalette.LightOutline,
        textSecondary = HesabatiPalette.LightTextSecondary
    )
}

object HesabatiSpacing {
    val xs: Dp = 4.dp
    val sm: Dp = 8.dp
    val md: Dp = 16.dp
    val lg: Dp = 24.dp
    val xl: Dp = 32.dp
}

val IbmPlexArabicFamily = FontFamily(
    Font(R.font.ibm_plex_sans_arabic, FontWeight.Normal),
    Font(R.font.ibm_plex_sans_arabic, FontWeight.Medium),
    Font(R.font.ibm_plex_sans_arabic, FontWeight.SemiBold),
    Font(R.font.ibm_plex_sans_arabic, FontWeight.Bold)
)

val HesabatiTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = IbmPlexArabicFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        lineHeight = 36.sp
    ),
    headlineMedium = TextStyle(
        fontFamily = IbmPlexArabicFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 30.sp
    ),
    headlineSmall = TextStyle(
        fontFamily = IbmPlexArabicFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp,
        lineHeight = 26.sp
    ),
    titleLarge = TextStyle(
        fontFamily = IbmPlexArabicFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 17.sp,
        lineHeight = 24.sp
    ),
    titleMedium = TextStyle(
        fontFamily = IbmPlexArabicFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    titleSmall = TextStyle(
        fontFamily = IbmPlexArabicFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = IbmPlexArabicFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = IbmPlexArabicFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontFamily = IbmPlexArabicFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 11.sp,
        lineHeight = 16.sp
    ),
    labelLarge = TextStyle(
        fontFamily = IbmPlexArabicFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontFamily = IbmPlexArabicFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 16.sp
    ),
    labelSmall = TextStyle(
        fontFamily = IbmPlexArabicFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 14.sp
    )
)

val HesabatiShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(26.dp)
)

private val LightColorScheme = lightColorScheme(
    primary = HesabatiPalette.EmeraldDeep,
    onPrimary = Color.White,
    primaryContainer = HesabatiPalette.EmeraldSoft,
    onPrimaryContainer = HesabatiPalette.EmeraldDeep,
    secondary = HesabatiPalette.EmeraldPrimary,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDDF1EB),
    onSecondaryContainer = HesabatiPalette.EmeraldDeep,
    tertiary = HesabatiPalette.AccentGold,
    onTertiary = HesabatiPalette.EmeraldDeep,
    tertiaryContainer = HesabatiPalette.AccentGoldSoft,
    onTertiaryContainer = Color(0xFF5D4615),
    background = HesabatiPalette.LightBackground,
    onBackground = HesabatiPalette.LightTextPrimary,
    surface = HesabatiPalette.LightSurface,
    onSurface = HesabatiPalette.LightTextPrimary,
    surfaceVariant = HesabatiPalette.LightSurfaceVariant,
    onSurfaceVariant = HesabatiPalette.LightTextSecondary,
    outline = HesabatiPalette.LightOutline,
    error = HesabatiPalette.Expense,
    onError = Color.White
)

private val DarkColorScheme = darkColorScheme(
    primary = HesabatiPalette.DarkEmeraldAccent,
    onPrimary = Color(0xFF06201A),
    primaryContainer = Color(0xFF164339),
    onPrimaryContainer = Color(0xFFC8EFE5),
    secondary = HesabatiPalette.AccentGold,
    onSecondary = Color(0xFF281D05),
    secondaryContainer = Color(0xFF3B2F15),
    onSecondaryContainer = Color(0xFFF6E3B6),
    tertiary = HesabatiPalette.AccentGold,
    onTertiary = Color(0xFF281D05),
    background = HesabatiPalette.DarkBackground,
    onBackground = HesabatiPalette.DarkTextPrimary,
    surface = HesabatiPalette.DarkSurface,
    onSurface = HesabatiPalette.DarkTextPrimary,
    surfaceVariant = HesabatiPalette.DarkSurfaceVariant,
    onSurfaceVariant = HesabatiPalette.DarkTextSecondary,
    outline = HesabatiPalette.DarkOutline,
    error = HesabatiPalette.ExpenseDark,
    onError = Color(0xFF3E0A0A)
)

@Composable
fun HesabatiTheme(
    darkTheme: Boolean = false,
    content: @Composable () -> Unit
) {
    val colors = if (darkTheme) DarkColorScheme else LightColorScheme
    val semantic = if (darkTheme) {
        HesabatiSemanticColors(
            income = HesabatiPalette.IncomeDark,
            expense = HesabatiPalette.ExpenseDark,
            warning = HesabatiPalette.WarningDark,
            transfer = HesabatiPalette.TransferDark,
            incomeContainer = HesabatiPalette.IncomeContainerDark,
            onIncomeContainer = HesabatiPalette.OnIncomeContainerDark,
            expenseContainer = HesabatiPalette.ExpenseContainerDark,
            onExpenseContainer = HesabatiPalette.OnExpenseContainerDark,
            warningContainer = HesabatiPalette.WarningContainerDark,
            onWarningContainer = HesabatiPalette.OnWarningContainerDark,
            transferContainer = HesabatiPalette.TransferContainerDark,
            onTransferContainer = HesabatiPalette.OnTransferContainerDark,
            gold = HesabatiPalette.AccentGold,
            goldContainer = Color(0xFF332914),
            emeraldDeep = Color(0xFF143C33),
            cardBorder = HesabatiPalette.DarkOutline,
            textSecondary = HesabatiPalette.DarkTextSecondary
        )
    } else {
        HesabatiSemanticColors(
            income = HesabatiPalette.Income,
            expense = HesabatiPalette.Expense,
            warning = HesabatiPalette.Warning,
            transfer = HesabatiPalette.Transfer,
            incomeContainer = HesabatiPalette.IncomeContainer,
            onIncomeContainer = HesabatiPalette.OnIncomeContainer,
            expenseContainer = HesabatiPalette.ExpenseContainer,
            onExpenseContainer = HesabatiPalette.OnExpenseContainer,
            warningContainer = HesabatiPalette.WarningContainer,
            onWarningContainer = HesabatiPalette.OnWarningContainer,
            transferContainer = HesabatiPalette.TransferContainer,
            onTransferContainer = HesabatiPalette.OnTransferContainer,
            gold = HesabatiPalette.AccentGold,
            goldContainer = HesabatiPalette.AccentGoldSoft,
            emeraldDeep = HesabatiPalette.EmeraldDeep,
            cardBorder = HesabatiPalette.LightOutline,
            textSecondary = HesabatiPalette.LightTextSecondary
        )
    }

    // Enforce true Arabic RTL across the entire UI tree
    CompositionLocalProvider(
        LocalLayoutDirection provides LayoutDirection.Rtl,
        LocalHesabatiColors provides semantic
    ) {
        MaterialTheme(
            colorScheme = colors,
            typography = HesabatiTypography,
            shapes = HesabatiShapes,
            content = content
        )
    }
}

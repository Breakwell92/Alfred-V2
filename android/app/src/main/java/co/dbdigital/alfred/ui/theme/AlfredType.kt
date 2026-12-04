package co.dbdigital.alfred.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import co.dbdigital.alfred.R

// Both families ship as one variable TTF each; every weight is a variation of it.
@OptIn(ExperimentalTextApi::class)
private fun variable(resId: Int, weight: Int) = Font(
    resId = resId,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

val SpaceGrotesk = FontFamily(
    variable(R.font.space_grotesk, 500),
    variable(R.font.space_grotesk, 600),
    variable(R.font.space_grotesk, 700),
)

val Inter = FontFamily(
    variable(R.font.inter, 400),
    variable(R.font.inter, 500),
    variable(R.font.inter, 600),
)

private fun heading(size: Int) = TextStyle(
    fontFamily = SpaceGrotesk,
    fontWeight = FontWeight.SemiBold,
    fontSize = size.sp,
    lineHeight = (size * 1.25f).sp,
)

private fun body(size: Int) = TextStyle(
    fontFamily = Inter,
    fontWeight = FontWeight.Normal,
    fontSize = size.sp,
    lineHeight = (size * 1.45f).sp,
)

val AlfredTypography = Typography(
    displaySmall = heading(28),
    headlineMedium = heading(28),
    titleLarge = heading(22),
    titleMedium = heading(17),
    titleSmall = body(14).copy(fontWeight = FontWeight.Medium),
    bodyLarge = body(15),
    bodyMedium = body(14),
    bodySmall = body(13),
    labelLarge = body(14).copy(fontWeight = FontWeight.Medium),
    labelMedium = body(12).copy(fontWeight = FontWeight.Medium),
    labelSmall = body(11).copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.12.em),
)

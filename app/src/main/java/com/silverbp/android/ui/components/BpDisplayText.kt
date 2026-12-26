package com.silverbp.android.ui.components

import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.silverbp.android.R
import com.silverbp.android.ui.theme.BpRedSbp
import com.silverbp.android.ui.theme.Typography

val BpReadingDisplay = Typography.displayLarge.copy(letterSpacing = (-1).sp)
val BpSlashSeparator = BpReadingDisplay.copy(fontWeight = FontWeight.Light, fontSize = 0.83.em)

@Composable
fun BpReadingValue(
    systolic: Int,
    diastolic: Int,
    modifier: Modifier = Modifier,
    sbpColor: Color = BpRedSbp,
    dbpColor: Color = MaterialTheme.colorScheme.onSurface,
    separatorColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    val a11yLabel = stringResource(R.string.a11y_blood_pressure_reading)
    // Keep both numbers together and let the unit move to a separate line first.
    Text(
        text = buildAnnotatedString {
            withStyle(SpanStyle(color = sbpColor)) { append(systolic.toString()) }
            withStyle(BpSlashSeparator.toSpanStyle().copy(color = separatorColor)) { append(" / ") }
            withStyle(SpanStyle(color = dbpColor)) { append(diastolic.toString()) }
        },
        style = BpReadingDisplay,
        autoSize = TextAutoSize.StepBased(minFontSize = 24.sp, maxFontSize = BpReadingDisplay.fontSize),
        maxLines = 1,
        modifier = modifier.clearAndSetSemantics {
            contentDescription = "$a11yLabel $systolic / $diastolic"
        },
    )
}

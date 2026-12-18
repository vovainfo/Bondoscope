package ru.bondmobile

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

private val receiptLocale = Locale.forLanguageTag("ru-RU")
private val monthTitle = DateTimeFormatter.ofPattern("LLLL yyyy", receiptLocale)
private val shortMonth = DateTimeFormatter.ofPattern("LLL", receiptLocale)
private val monthTick = DateTimeFormatter.ofPattern("LLL yy", receiptLocale)
private val principalColor = Color(0xFF527C98)
private val plotHeight = 128.dp
private val chartHeight = plotHeight + chartAxisInset * 2

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReceivedPaymentsChart(
    history: ReceiptHistory, period: ReceiptPeriod, type: IssuePaymentType,
    selectPeriod: (ReceiptPeriod) -> Unit, selectType: (IssuePaymentType) -> Unit
) {
    val months = history.months
    val receipts = history.monthly
    var selectedKey by rememberSaveable(type) { mutableStateOf<String?>(null) }
    val selected = months.find { it.toString() == selectedKey }
        ?: months.findLast { receipts[it]?.total != null } ?: receipts.keys.maxOrNull() ?: months.last()
    val chosen = receipts[selected] ?: MonthlyReceipt()
    val upper = receipts.values.mapNotNull { it.total }.maxOrNull() ?: BigDecimal.ZERO
    val scale = remember(upper) { ChartScale(BigDecimal.ZERO, upper) }

    Sheet {
        Text("История выплат", style = MaterialTheme.typography.titleLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ReceiptPeriod.entries.forEach { range ->
                FilterChip(range == period, { selectPeriod(range) }, { Text(range.label) })
            }
        }
        PaymentTypePicker(type, selectType, compact = true)
        if (type == IssuePaymentType.PRINCIPAL) {
            Text("Включая амортизацию и другие выплаты номинала", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        if (history.payments.isEmpty()) {
            Text("За этот период нет полученных выплат выбранного типа.", color = Muted)
        } else {
            InfoRow("По календарю Мосбиржи", rubles(history.totals.total))
            if (type == IssuePaymentType.ALL) ReceiptBreakdown(history.totals)
        }
        if (history.totals.incomplete) {
            Text("Итоги неполные. Выплаты под проверкой и неизвестные суммы исключены.", color = Amber)
        }
        if (history.payments.isEmpty()) return@Sheet
        AxisChart(scale, chartHeight) {
            Box(Modifier.fillMaxWidth()) {
                Canvas(Modifier.fillMaxWidth().height(chartHeight)) { drawChartGrid(scale) }
                Row(Modifier.fillMaxWidth()) {
                    months.forEach { month ->
                        ReceiptColumn(Modifier.weight(1f), month, receipts[month] ?: MonthlyReceipt(), type,
                            scale.maximumTick, month == selected) { selectedKey = month.toString() }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                if (months.size <= 6) {
                    months.forEach {
                        Text(it.format(shortMonth), Modifier.weight(1f), textAlign = TextAlign.Center,
                            color = Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                    }
                } else {
                    listOf(months.first(), months[months.size / 2], months.last()).forEach {
                        Text(it.format(monthTick), color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        HorizontalDivider(color = Divider)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ selectedKey = selected.minusMonths(1).toString() }, enabled = selected > months.first(),
                modifier = Modifier.semantics { contentDescription = "Предыдущий месяц" }) { Glyph(Symbol.BACK) }
            Text(selected.displayMonth(), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text(rubles(chosen.total), color = Forest, fontWeight = FontWeight.SemiBold)
            IconButton({ selectedKey = selected.plusMonths(1).toString() }, enabled = selected < months.last(),
                modifier = Modifier.semantics { contentDescription = "Следующий месяц" }) { Glyph(Symbol.NEXT) }
        }
        if (type == IssuePaymentType.ALL) ReceiptBreakdown(chosen)
        if (chosen.incomplete) Text("За этот месяц учтены только известные суммы.", color = Amber)
    }
}

@Composable
private fun ReceiptColumn(modifier: Modifier, month: YearMonth, amounts: MonthlyReceipt, type: IssuePaymentType, scale: BigDecimal,
                          selected: Boolean, select: () -> Unit) {
    val couponHeight = plotHeight * ratio(amounts.coupons, scale)
    val principalHeight = plotHeight * ratio(amounts.principal, scale)
    val description = buildString {
        append("${month.displayMonth()}.")
        if (type != IssuePaymentType.PRINCIPAL) append(" Купоны ${rubles(amounts.coupons)}.")
        if (type != IssuePaymentType.COUPONS) append(" Амортизация и погашения ${rubles(amounts.principal)}.")
        if (amounts.incomplete) append(" Суммы неполные.")
    }
    Box(modifier.height(chartHeight)
        .background(if (selected) Mint.copy(alpha = 0.5f) else Color.Transparent, RoundedCornerShape(8.dp))
        .selectable(selected, role = Role.Button, onClick = select)
        .semantics { contentDescription = description }, contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.padding(bottom = chartAxisInset).widthIn(max = 30.dp).fillMaxWidth(0.65f)) {
            if (principalHeight > 0.dp) Box(Modifier.fillMaxWidth().height(principalHeight).background(principalColor))
            if (couponHeight > 0.dp) Box(Modifier.fillMaxWidth().height(couponHeight).background(Forest))
            if (couponHeight == 0.dp && principalHeight == 0.dp) {
                Box(Modifier.fillMaxWidth().height(2.dp).background(if (amounts.incomplete) Amber else Divider))
            }
        }
    }
}

@Composable
private fun ReceiptBreakdown(amounts: MonthlyReceipt) {
    ReceiptLegend("Купоны", amounts.coupons, Forest)
    ReceiptLegend("Амортизация и погашения", amounts.principal, principalColor)
}

@Composable
private fun ReceiptLegend(label: String, value: BigDecimal?, color: Color) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(9.dp).background(color, CircleShape))
        Text(label, Modifier.weight(1f), color = Muted)
        Text(rubles(value), fontWeight = FontWeight.SemiBold)
    }
}

private fun ratio(value: BigDecimal?, scale: BigDecimal): Float = if (value == null || scale.signum() == 0) 0f
else (value.toDouble() / scale.toDouble()).toFloat()

private fun YearMonth.displayMonth() = format(monthTitle).replaceFirstChar { it.titlecase(receiptLocale) }

package ru.bondmobile

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth

private fun Quote?.pricePercentLabel(): String = this?.cleanPercent?.let { "${decimalLabel(it)} %" } ?: "—"

private fun percentLabel(value: BigDecimal?, estimated: Boolean = false, decimals: Int = 2): String = value?.let {
    val prefix = if (estimated) "≈" else ""
    prefix + it.setScale(decimals, RoundingMode.HALF_UP).toPlainString().replace('.', ',') + "\u00a0%"
} ?: "—"

internal fun CurrentCoupon.rateLabel() = percentLabel(rate, rateIsEstimated || forecast != null, if (rateIsEstimated) 1 else 2)

private fun Bond.couponTypeLabel(kind: CouponKind) =
    if (kind == CouponKind.OTHER) coupon?.typeDescription ?: kind.label else kind.label

internal val CouponTerms.benchmarkLabel: String?
    get() = if (usesKeyRate) "Ключевая ставка ЦБ" else benchmark

internal fun Bond.couponFormula(): String? {
    val benchmark = coupon?.benchmarkLabel ?: return null
    val spread = coupon.spread?.toBigDecimalOrNull() ?: return null
    if (spread.signum() == 0) return benchmark
    val sign = if (spread.signum() > 0) "+" else "−"
    return "$benchmark $sign ${decimalLabel(spread.abs().toPlainString())} п.п."
}

internal fun Bond.couponLabel(current: CurrentCoupon): String = buildList {
    add(couponTypeLabel(current.kind))
    if (current.rate != null) add("${current.rateLabel()} годовых")
    if (current.forecast != null) add("прогноз")
    if (current.rateIsEstimated || current.forecast != null || current.rate == null) couponFormula()?.let { add(it) }
    if (size == 1) add("ставка неизвестна")
}.joinToString(" · ")

@Composable
private fun SummaryPercent(label: String, value: BigDecimal?, estimated: Boolean = false) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, Modifier.weight(1f), color = Mint, style = MaterialTheme.typography.bodySmall)
        Text(percentLabel(value, estimated), color = Color.White, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun CouponSummaryRows(summary: CouponSummary, holdings: List<Holding>, details: () -> Unit) {
    if (holdings.isEmpty()) return
    if (summary.rateCount == 0 && holdings.all { it.bond.coupon == null }) {
        DetailLink("Условия купонов не загружены · Подробнее", Mint, details)
        return
    }
    val count = holdings.size
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        val approximate = summary.estimatedRateCount > 0 || summary.forecastCount > 0
        SummaryPercent("Средневзвешенная ставка купона", summary.averageRate, approximate)
        if (summary.fixedShare != null) {
            val shares = buildList {
                if (summary.fixedShare.signum() > 0 || summary.floatingShare?.signum() == 1) {
                    add("Фиксы ${percentLabel(summary.fixedShare)}")
                    add("Флоатеры ${percentLabel(summary.floatingShare)}")
                }
                summary.otherShare?.let { add("Прочие и неизвестные ${percentLabel(it)}") }
            }
            Text(shares.joinToString("  ·  "), color = Mint, style = MaterialTheme.typography.bodySmall)
        }
        if (summary.rateCount < count || summary.otherShare != null || summary.inferredCount > 0 || approximate) {
            val coverage = buildList {
                if (summary.forecastCount > 0) add("Прогнозных ставок · ${summary.forecastCount}")
                if (summary.estimatedRateCount > 0) add("Расчётных ставок · ${summary.estimatedRateCount}")
                if (summary.inferredCount > 0) add("Расчётных фиксов · ${summary.inferredCount}")
                if (summary.rateCount == 0) add("Нет данных для расчёта ставки")
                else if (summary.rateCount < count) add("Ставка по ${summary.rateCount} из $count позиций")
                if (summary.nominalCount == 0) add("Нет данных о номинале")
                else if (summary.nominalCount < count) add("Доли по ${summary.nominalCount} из $count позиций")
            }
            DetailLink(coverage.joinToString(" · ").ifEmpty { "Подробнее о типах купонов" }, Mint, details)
        }
    }
}

internal fun signedLabel(number: BigDecimal, format: (BigDecimal) -> String): String {
    val prefix = when (number.signum()) {
        1 -> "+"
        -1 -> "−"
        else -> ""
    }
    return prefix + format(number.abs())
}

internal fun changeColor(number: BigDecimal, darkBackground: Boolean = false): Color = when (number.signum()) {
    1 -> if (darkBackground) Color(0xFFA8F5C2) else Color(0xFF176640)
    -1 -> if (darkBackground) Color(0xFFFFB7B2) else Rust
    else -> if (darkBackground) Mint else Muted
}

@Composable
private fun DetailLink(label: String, color: Color, onClick: () -> Unit) {
    Text(label, Modifier.clickable(role = Role.Button, onClick = onClick),
        color = color, style = MaterialTheme.typography.bodySmall, textDecoration = TextDecoration.Underline)
}

@Composable
private fun PremiumChangeLabel(change: PortfolioPriceChange, onClick: () -> Unit) {
    val amount = change.amount?.setScale(2, RoundingMode.HALF_UP)
    val difference = amount?.let { signedLabel(it, ::rubles) } ?: "—"
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(Modifier.clickable(role = Role.Button, onClick = onClick),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(difference, color = amount?.let { changeColor(it, darkBackground = true) } ?: Mint,
                style = MaterialTheme.typography.titleMedium, textDecoration = TextDecoration.Underline)
            Glyph(Symbol.NEXT, color = Mint)
        }
        Text("На ${dateLabel(change.date.toString(), true)} к ${dateLabel(change.previousDate.toString(), true)}",
            color = Mint, style = MaterialTheme.typography.bodySmall)
        if (change.comparablePositions < change.issues.size) {
            Text("Сравнение по ${change.comparablePositions} из ${change.issues.size} позиций",
                color = Mint, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private enum class BreakdownKind { MARKET, CLEAN, RESULT, COUPON }

@Composable
internal fun PageList(content: LazyListScope.() -> Unit) {
    LazyColumn(
        Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 18.dp, top = 18.dp, end = 18.dp, bottom = 22.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), content = content
    )
}

@Composable
internal fun PortfolioPage(data: Dashboard, refreshProgress: QuoteRefreshProgress?, refresh: () -> Unit, add: () -> Unit,
                  openBond: (String) -> Unit, openPayments: () -> Unit, scopePicker: @Composable () -> Unit,
                  sort: PositionSort, ascending: Boolean, selectSort: (PositionSort) -> Unit, reverseSort: () -> Unit) {
    val total = data.overview
    val now = total.points.lastOrNull()
    val today = data.today.toString()
    val holdings = remember(data, sort, ascending) { data.math.sortedHoldings(total.holdings, sort, ascending, today) }
    val estimatedPriceCount = holdings.count { it.priceIsEstimated }
    val estimatedAccruedCount = holdings.count { it.estimatedAccrued != null }
    val defaultCount = holdings.count { it.bond.defaultStatus != null }
    var detailsDate by rememberSaveable(data.selectedAccount?.id) { mutableStateOf<String?>(null) }
    var breakdown by rememberSaveable(data.selectedAccount?.id) { mutableStateOf(BreakdownKind.MARKET) }
    var showPremiumChanges by rememberSaveable(data.selectedAccount?.id) { mutableStateOf(false) }
    var periodStart by rememberSaveable(data.selectedAccount?.id) { mutableStateOf<String?>(null) }
    var periodEnd by rememberSaveable(data.selectedAccount?.id) { mutableStateOf<String?>(null) }
    fun openDetails(day: LocalDate, kind: BreakdownKind) {
        breakdown = kind
        detailsDate = day.toString()
    }
    val trackedBonds = data.portfolio.trades.map { it.isin }.toSet()
    val closedBonds = data.portfolio.bonds.filter { it.isin in trackedBonds && holdings.none { h -> h.bond.isin == it.isin } }
    val calendarDate = data.portfolio.bonds.filter { it.isin in trackedBonds }.minOfOrNull { it.calendarUpdatedAt } ?: 0
    PageList {
        item {
            PageHeader("Портфель", "Облигации Московской биржи", refreshProgress,
                if (data.portfolio.trades.isNotEmpty()) refresh else null)
        }
        item { scopePicker() }
        item {
            Column(Modifier.fillMaxWidth().background(Forest, RoundedCornerShape(25.dp)).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Рыночная стоимость", color = Mint, style = MaterialTheme.typography.titleMedium)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val amount = if (now != null) now.value else BigDecimal.ZERO
                    Text(rubles(amount), color = Color.White,
                        fontSize = 35.sp, lineHeight = 42.sp, fontWeight = FontWeight.Bold)
                    Text("С учтённым НКД", color = Mint, style = MaterialTheme.typography.bodySmall)
                    if (now?.valueIsPartial == true) {
                        Text("Частичная оценка", color = Mint, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("Без НКД", color = Mint, style = MaterialTheme.typography.bodySmall)
                        Text(rubles(if (now != null) now.cleanValue else BigDecimal.ZERO),
                            color = Color.White, style = MaterialTheme.typography.titleMedium)
                        if (now != null && now.positionsWithCleanValue < now.openPositions) {
                            DetailLink("${now.positionsWithCleanValue} из ${now.openPositions} позиций", Mint) {
                                openDetails(now.date, BreakdownKind.CLEAN)
                            }
                        }
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("Учтённый НКД", color = Mint, style = MaterialTheme.typography.bodySmall)
                        Text(rubles(if (now != null) now.accruedValue else BigDecimal.ZERO),
                            color = Color.White, style = MaterialTheme.typography.titleMedium)
                        if (now != null && now.positionsWithAccrued < now.openPositions) {
                            DetailLink("${now.positionsWithAccrued} из ${now.openPositions} позиций", Mint) {
                                openDetails(now.date, BreakdownKind.MARKET)
                            }
                        }
                    }
                }
                if (now != null) {
                    SummaryPercent("Средневзвешенная цена", now.weightedPricePercent)
                    CouponSummaryRows(data.coupons, holdings) { openDetails(data.today, BreakdownKind.COUPON) }
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("Отклонение от номинала без НКД", color = Mint, style = MaterialTheme.typography.bodySmall)
                        Text(rubles(total.premium.amount), color = Color.White, style = MaterialTheme.typography.titleMedium)
                        if (total.premium.valuedPositions < holdings.size) {
                            Text("Оценено ${total.premium.valuedPositions} из ${holdings.size} позиций",
                                color = Mint, style = MaterialTheme.typography.bodySmall)
                        }
                        total.premiumChange?.let { PremiumChangeLabel(it) { showPremiumChanges = true } }
                    }
                }
                if (estimatedPriceCount > 0) {
                    Text("Позиции с расчётной ценой · $estimatedPriceCount", color = Mint)
                }
                if (estimatedAccruedCount > 0) {
                    Text("Позиции с расчётным НКД · $estimatedAccruedCount", color = Mint)
                }
                if (defaultCount > 0) {
                    Text("Выпуски с признаками дефолта · $defaultCount", color = Mint)
                }
                if (now?.valueIsPartial == true || now?.usesEstimatedValuation == true) {
                    TextButton(onClick = { openDetails(data.today, BreakdownKind.MARKET) }) {
                        Text("Подробности оценки", color = Color.White)
                        Glyph(Symbol.NEXT, color = Color.White)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("Финансовый результат", color = Mint, style = MaterialTheme.typography.bodySmall)
                        Text(rubles(now?.result), color = Color.White, style = MaterialTheme.typography.titleMedium)
                        if (now?.resultIsPartial == true) {
                            DetailLink("Частичный · ${now.issuesWithResult} из ${now.issuesTracked} выпусков", Mint) {
                                openDetails(now.date, BreakdownKind.RESULT)
                            }
                        }
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("Купоны по календарю", color = Mint, style = MaterialTheme.typography.bodySmall)
                        Text(rubles(total.receivedCoupons), color = Color.White, style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
        if (data.portfolio.trades.isEmpty()) item {
            EmptyCard(Symbol.PLUS, "Добавьте первую покупку", "Найдите облигацию по тикеру или ISIN и внесите данные сделки.",
                "Добавить покупку", add)
        } else {
            item {
                HistoryChart(total.points, data.keyRates, ::openDetails) { start, end ->
                    periodStart = start.toString()
                    periodEnd = end.toString()
                }
            }
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { SectionTitle("Позиции") }
                    TextButton(onClick = add) { Glyph(Symbol.PLUS); Text("Добавить") }
                }
            }
            if (holdings.isEmpty()) item { Sheet { Text("Открытых позиций нет", color = Muted) } }
            else item { PositionSortPicker(sort, ascending, selectSort, reverseSort) }
            items(holdings, key = { it.bond.isin }) { h ->
                val nominal = h.clean.nominal
                val change = remember(data, h.quote) { h.quote?.let(data.math::quoteChange) }
                val sortDate = when (sort) {
                    PositionSort.FIRST_TRADE -> "Первая сделка · ${dateLabel(data.math.firstTradeDate(h.bond.isin), true)}"
                    PositionSort.MATURITY -> "Погашение · ${dateLabel(data.math.maturityDate(h.bond), true)}"
                    PositionSort.OFFER -> "Ближайшая оферта · ${dateLabel(h.bond.upcomingOfferDate(today), true)}"
                    PositionSort.NAME, PositionSort.QUANTITY, PositionSort.PRICE -> null
                }
                Sheet(Modifier.clickable { openBond(h.bond.isin) }) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(h.bond.name, style = MaterialTheme.typography.titleMedium)
                            Text("${h.bond.secid} · ${h.quantity} шт.", color = Muted, style = MaterialTheme.typography.bodySmall)
                        }
                        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(h.quote.pricePercentLabel(), fontWeight = FontWeight.SemiBold, maxLines = 1)
                            change?.let {
                                val value = signedLabel(it.percentagePoints) { amount -> decimalLabel(amount.toPlainString()) }
                                Text("$value п.п.", color = changeColor(it.percentagePoints),
                                    style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                                Text("к ${dateLabel(it.previousDate, short = true)}", color = Muted,
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        Glyph(Symbol.NEXT, color = Forest)
                    }
                    Text("Номинал · ${nominal?.let { "${rubles(it)} / шт." } ?: "—"}",
                        color = Muted, style = MaterialTheme.typography.bodySmall)
                    Text(h.bond.couponLabel(data.currentCoupon(h.bond)), color = Forest,
                        style = MaterialTheme.typography.bodyMedium)
                    sortDate?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) }
                    h.quoteDate?.let {
                        val label = if (h.priceIsEstimated) "Расчётная цена · котировка от" else "Котировка от"
                        Text("$label ${dateLabel(it, short = true)}",
                            color = if (h.priceIsEstimated) Amber else Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    h.bond.defaultStatus?.let { Text(it.label, color = Amber, style = MaterialTheme.typography.bodySmall) }
                    h.cleanIssue?.let { Text(it.description(), color = Amber, style = MaterialTheme.typography.bodySmall) }
                    h.accruedIssue?.let { Text(it.description(), color = Amber, style = MaterialTheme.typography.bodySmall) }
                }
            }
            if (closedBonds.isNotEmpty()) {
                item { SectionTitle("Закрытые выпуски") }
                items(closedBonds, key = { it.isin }) { b ->
                    Sheet(Modifier.clickable { openBond(b.isin) }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(b.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            Glyph(Symbol.NEXT, color = Forest)
                        }
                    }
                }
            }
            item {
                val next = data.payments.filter { it.date > data.today.toString() }.minByOrNull { it.date }
                Sheet {
                    Text("Ближайшая выплата", style = MaterialTheme.typography.titleMedium)
                    Text(next?.let {
                        "${dateLabel(it.date)} · ${data.bondsByIsin[it.isin]?.name ?: it.isin} · ${it.kind.label.lowercase()}"
                    } ?: if (calendarDate == 0L) "Календарь ещё не загружен" else "В загруженном календаре ближайших выплат нет", color = Muted)
                    TextButton(onClick = openPayments) { Text("Открыть выплаты") }
                }
            }
        }
    }
    if (showPremiumChanges) {
        total.premiumChange?.let { change ->
            PriceChangeDialog(change, forPeriod = false, close = { showPremiumChanges = false }) { isin ->
                showPremiumChanges = false
                openBond(isin)
            }
        }
    }
    val start = periodStart
    val end = periodEnd
    if (start != null && end != null) {
        val changes by produceState<PortfolioPriceChange?>(null, data, start, end) {
            value = withContext(Dispatchers.Default) { data.math.cleanValueChange(LocalDate.parse(start), LocalDate.parse(end)) }
        }
        val close = {
            periodStart = null
            periodEnd = null
        }
        PriceChangeDialog(changes, forPeriod = true, close = close) { isin ->
            close()
            openBond(isin)
        }
    }
    detailsDate?.let { date ->
        val day = LocalDate.parse(date)
        val dismiss = { detailsDate = null }
        val showBond: (String) -> Unit = { isin ->
            dismiss()
            openBond(isin)
        }
        if (breakdown == BreakdownKind.RESULT) {
            val exclusions by produceState<List<ResultExclusion>?>(null, data, day) {
                value = null
                value = withContext(Dispatchers.Default) {
                    data.math.resultExclusions(day, total.holdings.takeIf { day == data.today })
                }
            }
            ResultDetailsDialog(exclusions, day, dismiss, showBond)
        } else {
            val details by produceState<List<Holding>?>(null, data, day) {
                value = null
                value = withContext(Dispatchers.Default) {
                    if (day == data.today) total.holdings else data.math.holdingsAt(day)
                }
            }
            if (breakdown == BreakdownKind.COUPON) CouponDetailsDialog(data, details, day, dismiss, showBond)
            else ValuationDetailsDialog(details, day.takeUnless { it == data.today }, dismiss, showBond,
                withoutAccrued = breakdown == BreakdownKind.CLEAN)
        }
    }
}

@Composable
private fun HistoryToggle(label: String, value: String, color: Color, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox, onValueChange = change)
        .padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Checkbox(checked, onCheckedChange = null, modifier = Modifier.size(20.dp),
            colors = CheckboxDefaults.colors(checkedColor = color))
        val tint = if (checked) color else Muted
        Text(label, Modifier.weight(1f), color = tint, style = MaterialTheme.typography.bodyMedium,
            textDecoration = if (checked) TextDecoration.None else TextDecoration.LineThrough)
        Text(value, color = tint, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun HistoryChart(
    points: List<PortfolioPoint>, keyRates: KeyRateHistory,
    openDetails: (LocalDate, BreakdownKind) -> Unit, openPeriod: (LocalDate, LocalDate) -> Unit
) {
    var showResult by rememberSaveable { mutableStateOf(false) }
    var showAmount by rememberSaveable { mutableStateOf(true) }
    var showPrice by rememberSaveable { mutableStateOf(true) }
    var showCoupon by rememberSaveable { mutableStateOf(true) }
    var showKey by rememberSaveable { mutableStateOf(true) }
    var range by rememberSaveable { mutableStateOf(90) }
    var selected by remember(points, range, showResult) { mutableStateOf<Int?>(null) }
    val visible = remember(points, range) { if (range == 0) points else points.takeLast(range) }
    val line = remember(visible, showResult, keyRates, showAmount, showPrice, showCoupon, showKey) {
        visible.map {
            if (showResult) LinePoint(it.date, it.result, it.resultIsPartial || it.resultUsesEstimatedValuation)
            else LinePoint(it.date, it.cleanValue.takeIf { showAmount }, it.cleanValueIsPartial || it.usesEstimatedCleanPrice,
                partial = it.cleanValueIsPartial, pricePercent = it.weightedPricePercent.takeIf { showPrice },
                keyRate = if (showKey) keyRates.rateOn(it.date) else null,
                couponRate = it.weightedCouponRate.takeIf { showCoupon })
        }
    }
    val firstKnown = remember(visible) { visible.indexOfFirst { it.cleanValue != null } }
    val lastKnown = remember(visible) { visible.indexOfLast { it.cleanValue != null } }
    val lastVisible = remember(line) { line.indexOfLast { it.hasValue } }
    val showValuation = !showResult && (showAmount || showPrice)
    Sheet {
        Text("Динамика", style = MaterialTheme.typography.titleLarge)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(!showResult, { showResult = false }, { Text("Стоимость без НКД") })
            FilterChip(showResult, { showResult = true }, { Text("Результат") })
        }
        if (visible.isEmpty() || showResult && lastVisible == -1) {
            Text("График появится, когда будет достаточно котировок и данных о сделках.", color = Muted)
        } else {
            val activeIndex = selected ?: lastVisible.takeIf { it >= 0 } ?: visible.lastIndex
            val selectedPoint = visible[activeIndex]
            val amount = line[activeIndex].value
            val date = dateLabel(selectedPoint.date.toString(), short = true)
            if (showResult) {
                Text("$date  ·  ${rubles(amount)}", style = MaterialTheme.typography.titleMedium)
            } else {
                Column {
                    Text(date, style = MaterialTheme.typography.titleMedium)
                    HistoryToggle("Стоимость без НКД", rubles(selectedPoint.cleanValue),
                        if (selectedPoint.cleanValueIsPartial) Amber else Forest, showAmount) { showAmount = it }
                    HistoryToggle("Средневзвешенная цена", percentLabel(selectedPoint.weightedPricePercent),
                        priceLineColor, showPrice) { showPrice = it }
                    HistoryToggle("Средневзвешенный купон",
                        percentLabel(selectedPoint.weightedCouponRate, selectedPoint.couponRateIsApproximate),
                        couponLineColor, showCoupon) { showCoupon = it }
                    HistoryToggle("Ключевая ставка ЦБ", percentLabel(keyRates.rateOn(selectedPoint.date)),
                        keyRateColor, showKey) { showKey = it }
                    val lastDate = keyRates.lastDate
                    if (showKey && lastDate != null && selectedPoint.date > lastDate) {
                        Text("Данные ЦБ на ${dateLabel(lastDate.toString(), true)}", color = Muted,
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (showCoupon && (selectedPoint.positionsWithCouponRate < selectedPoint.openPositions ||
                        selectedPoint.couponRateIsApproximate)) {
                    DetailLink("Купон по ${selectedPoint.positionsWithCouponRate} из ${selectedPoint.openPositions} позиций",
                        couponLineColor) { openDetails(selectedPoint.date, BreakdownKind.COUPON) }
                }
            }
            if (showResult && selectedPoint.resultIsPartial) {
                DetailLink("Частичный результат · ${selectedPoint.issuesWithResult} из ${selectedPoint.issuesTracked} выпусков", Amber) {
                    openDetails(selectedPoint.date, BreakdownKind.RESULT)
                }
            }
            if (showValuation && selectedPoint.cleanValueIsPartial) {
                DetailLink("Частичная стоимость · ${selectedPoint.positionsWithCleanValue} из ${selectedPoint.openPositions} позиций", Amber) {
                    openDetails(selectedPoint.date, BreakdownKind.CLEAN)
                }
            }
            if (showValuation && selectedPoint.usesEstimatedCleanPrice) {
                DetailLink("Точка включает расчётную цену", Amber) {
                    openDetails(selectedPoint.date, BreakdownKind.CLEAN)
                }
            }
            if (showResult && selectedPoint.resultUsesEstimatedValuation && amount != null) {
                Text("Точка включает расчётную стоимость", color = Amber, style = MaterialTheme.typography.bodySmall)
            }
            if (lastVisible >= 0) {
                val description = if (showResult) "График финансового результата" else "Динамика выбранных показателей портфеля"
                LineChart(line, activeIndex, ChartUnit.RUBLES, description) { selected = it }
            } else if (!showAmount && !showPrice && !showCoupon && !showKey) {
                Text("Нажмите на название показателя, чтобы показать линию.", color = Muted)
            } else Text("За этот период нет данных для выбранных линий.", color = Muted)
        }
        ChartPeriodPicker(range) { range = it }
        if (showValuation && firstKnown >= 0 && lastKnown > firstKnown) {
            TextButton(onClick = { openPeriod(line[firstKnown].date, line[lastKnown].date) }) {
                Text("Подробнее")
                Glyph(Symbol.NEXT, color = Forest)
            }
        }
    }
}

@Composable
private fun BondPriceChart(isin: String, quotes: List<Quote>) {
    var range by rememberSaveable(isin) { mutableStateOf(90) }
    val visible = remember(quotes, range) {
        if (range == 0 || quotes.isEmpty()) quotes else {
            val cutoff = LocalDate.parse(quotes.last().date).minusDays(range.toLong() - 1).toString()
            quotes.dropWhile { it.date < cutoff }
        }
    }
    val points = remember(visible) { visible.map { LinePoint(LocalDate.parse(it.date), it.cleanPercent?.toBigDecimal()) } }
    var selected by remember(visible) { mutableStateOf<Int?>(null) }
    Sheet {
        Text("Динамика цены", style = MaterialTheme.typography.titleLarge)
        Text("Чистая цена, % от номинала", color = Muted, style = MaterialTheme.typography.bodySmall)
        if (points.isEmpty()) {
            Text("График появится после загрузки котировок.", color = Muted)
        } else {
            val activeIndex = selected ?: points.lastIndex
            val quote = visible[activeIndex]
            Text("${dateLabel(quote.date, short = true)}  ·  ${quote.pricePercentLabel()}",
                style = MaterialTheme.typography.titleMedium)
            LineChart(points, activeIndex, ChartUnit.PERCENT, "График цены облигации в процентах") { selected = it }
        }
        ChartPeriodPicker(range) { range = it }
    }
}

@Composable
fun TradesPage(data: Dashboard, add: () -> Unit, edit: (Trade) -> Unit, scopePicker: @Composable () -> Unit) {
    PageList {
        item { PageHeader("Сделки", "История покупок и продаж") }
        item { scopePicker() }
        item { Button(onClick = add) { Glyph(Symbol.PLUS); Text("Добавить сделку") } }
        if (data.portfolio.trades.isEmpty()) item {
            EmptyCard(Symbol.LIST, "Сделок пока нет", "Каждая покупка и продажа появится в журнале.")
        }
        items(data.portfolio.trades.sortedByDescending { it.date }, key = { it.id }) { trade ->
            TradeRow(data, trade, { edit(trade) })
        }
    }
}

@Composable
private fun TradeRow(data: Dashboard, trade: Trade, edit: () -> Unit) {
    val title = if (trade.side == TradeSide.BUY) "Покупка" else "Продажа"
    Sheet(Modifier.clickable(onClick = edit)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(data.bondsByIsin[trade.isin]?.name ?: trade.isin, style = MaterialTheme.typography.titleMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("$title · ${trade.quantity} шт. · ${dateLabel(trade.date, true)}", color = Muted)
                if (data.selectedAccount == null && data.accountsById.size > 1) {
                    data.accountsById[trade.portfolioId]?.let { Text(it.name, color = Muted, style = MaterialTheme.typography.bodySmall) }
                }
            }
            Text(rubles(data.math.tradeValue(trade)), fontWeight = FontWeight.SemiBold)
            Glyph(Symbol.NEXT, color = Forest)
        }
        if (data.math.tradeValue(trade) == null) {
            Text("Для суммы сделки нужны НКД или номинал", color = Amber, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private enum class PayoutTab(val label: String, val status: PaymentStatus) {
    EXPECTED("Ожидаются", PaymentStatus.PLANNED),
    RECEIVED("Получены", PaymentStatus.BY_CALENDAR),
    UNVERIFIED("Под проверкой", PaymentStatus.UNVERIFIED)
}

@Composable
fun PaymentsPage(data: Dashboard, scopePicker: @Composable () -> Unit) {
    var tab by rememberSaveable { mutableStateOf(PayoutTab.EXPECTED) }
    val today = data.today.toString()
    val received = tab == PayoutTab.RECEIVED
    var period by rememberSaveable(data.selectedId) { mutableStateOf<ReceiptPeriod?>(null) }
    var type by rememberSaveable { mutableStateOf(IssuePaymentType.ALL) }
    val range = period ?: remember(data) {
        val latest = YearMonth.from(data.today)
        val last = data.receipts.filterNot { it.unverified }.maxOfOrNull { it.payment.date }
            ?.let { YearMonth.from(LocalDate.parse(it)) } ?: latest
        ReceiptPeriod.entries.first { it.start(latest, last) <= last }
    }
    val history = remember(data, received, range, type) {
        if (received && data.receipts.isNotEmpty()) ReceiptHistory(data.receipts, data.today, range, type) else null
    }
    val selected = history?.payments ?: remember(data, tab) {
        val matching = data.payments.filter { data.math.paymentStatus(it, today) == tab.status }
        if (tab == PayoutTab.EXPECTED) matching.sortedBy { it.date } else matching.sortedByDescending { it.date }
    }
    val isMissing = data.portfolio.bonds.any { bond ->
        bond.calendarUpdatedAt == 0L && data.portfolio.trades.any { it.isin == bond.isin }
    }
    PageList {
        item { PageHeader("Выплаты", "Купоны, амортизация и погашение") }
        item { scopePicker() }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                PayoutTab.entries.forEach { option -> FilterChip(tab == option, { tab = option }, { Text(option.label, maxLines = 1) }) }
            }
        }
        if (history != null) item(key = "received-plot") {
            ReceivedPaymentsChart(history, range, type, { period = it }, { type = it })
        }
        if (tab == PayoutTab.UNVERIFIED && selected.isNotEmpty()) item {
            Sheet {
                Text("Почему выплаты под проверкой", style = MaterialTheme.typography.titleMedium)
                Text("Здесь показаны плановые суммы, которые не вошли в полученные выплаты. " +
                    "Отметка о дефолте может относиться к другому выпуску эмитента. " +
                    "Сверьте зачисления с отчётом брокера.", color = Muted)
            }
        }
        if (selected.isEmpty() && history == null) item {
            EmptyCard(Symbol.CALENDAR, if (isMissing) "Календарь загружен не полностью" else "Выплат в этом списке пока нет",
                if (isMissing) "Обновите данные в портфеле, чтобы загрузить календарь с Мосбиржи."
                else "Купоны и погашения появятся по выпускам из вашего портфеля.")
        }
        items(selected, key = { it.id }) { payment -> PaymentRow(data, payment) }
    }
}

@Composable
private fun PaymentRow(data: Dashboard, payment: Payment) {
    val estimate = data.math.estimate(payment)
    val status = data.math.paymentStatus(payment, data.today.toString())
    val bond = data.bondsByIsin[payment.isin]
    Sheet {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(payment.kind.label, style = MaterialTheme.typography.titleMedium)
                Text(bond?.name ?: payment.isin, color = Muted)
            }
            Text(rubles(estimate.amount), fontWeight = FontWeight.SemiBold)
        }
        val date = dateLabel(payment.date)
        val dateText = if (status == PaymentStatus.BY_CALENDAR) date else "Плановая дата · $date"
        Text(dateText +
            (payment.amountPerBond?.toBigDecimal()?.let { " · ${rubles(it)} / шт." } ?: " · сумма на бумагу пока неизвестна"),
            color = Muted)
        if (status == PaymentStatus.UNVERIFIED) {
            val reason = when {
                payment.defaultDueDate == payment.date -> "В реестре Мосбиржи отмечена задержка этой выплаты."
                payment.defaultDueDate != null -> "Возможен перенос даты. В реестре указан срок ${dateLabel(payment.defaultDueDate)}."
                bond?.firstDefaultDate != null -> "Первое нарушение у эмитента — ${dateLabel(bond.firstDefaultDate)}. Зачисление требует сверки."
                else -> "Есть отметка о дефолте, но дату первого нарушения уточнить не удалось."
            }
            Text(reason, color = Amber)
        } else if (status == PaymentStatus.PLANNED) {
            bond?.defaultStatus?.let { Text(it.label, color = Amber) }
        }
        if (estimate.units == null) Text("Недостаточно данных об остатке бумаг", color = Amber)
        else if (payment.recordDate == null) {
            Text("${estimate.units} шт. по остатку на дату выплаты", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun BondDetails(data: Dashboard, bond: Bond, refreshProgress: QuoteRefreshProgress?, back: () -> Unit, refresh: () -> Unit,
                add: () -> Unit, edit: (Trade) -> Unit) {
    val context = LocalContext.current
    val today = data.today.toString()
    val nominal = remember(data, bond) { data.math.remainingNominal(bond, today) }
    val holding = data.overview.holdings.find { it.bond.isin == bond.isin }
    val recent = data.portfolio.quotes.filter { it.isin == bond.isin }.maxByOrNull { it.date }
    val priceQuotes = remember(data, bond.isin) { data.math.priceQuotes(bond.isin) }
    val trades = data.portfolio.trades.filter { it.isin == bond.isin }.sortedByDescending { it.date }
    var period by rememberSaveable(bond.isin) { mutableStateOf(IssuePaymentPeriod.PLANNED) }
    var plannedType by rememberSaveable(bond.isin) { mutableStateOf(IssuePaymentType.ALL) }
    var pastType by rememberSaveable(bond.isin) { mutableStateOf(IssuePaymentType.ALL) }
    val type = if (period == IssuePaymentPeriod.PLANNED) plannedType else pastType
    val payouts = remember(data, bond.isin, period, type) {
        data.math.issuePayments(bond.isin, today, period, type)
    }
    val offerDate = bond.upcomingOfferDate(today)
    PageList {
        item { PageHeader(bond.name, "${bond.secid} · ${bond.isin}", refreshProgress, refresh, back) }
        item {
            Sheet {
                InfoRow("В портфеле", "${holding?.quantity ?: 0} шт.")
                bond.defaultStatus?.let { InfoRow("Отметка Мосбиржи", it.label) }
                if (bond.hasDefaultHistory) {
                    InfoRow("Первое нарушение у эмитента по реестру", bond.firstDefaultDate?.let { dateLabel(it) } ?: "Дата неизвестна")
                }
                val valueLabel = when {
                    holding?.value != null && !holding.valueIsComplete -> "Частичная стоимость с учтённым НКД"
                    holding?.usesEstimatedValuation == true -> "Расчётная стоимость с НКД"
                    else -> "Рыночная стоимость с НКД"
                }
                InfoRow(valueLabel, rubles(holding?.value))
                if (holding?.priceIsEstimated == true) {
                    Text("Расчётная цена · котировка от ${dateLabel(holding.quoteDate, true)}", color = Amber)
                }
                holding?.cleanIssue?.let { Text(it.description(), color = Amber) }
                holding?.accruedIssue?.let { Text(it.description(), color = Amber) }
                holding?.estimatedAccrued?.let { InfoRow("НКД по календарю", rubles(it)) }
                InfoRow("Цена последней котировки", recent.pricePercentLabel())
                InfoRow("Непогашенный номинал", rubles(nominal))
                val current = data.currentCoupon(bond)
                val typeLabel = bond.couponTypeLabel(current.kind)
                if (current.kind == CouponKind.OTHER) {
                    Text(typeLabel, color = Muted)
                } else {
                    InfoRow("Тип купона", typeLabel)
                }
                InfoRow(if (current.forecast != null) "Прогноз купона, годовых" else "Ставка купона, годовых", current.rateLabel())
                current.forecast?.let { forecast ->
                    Text("Средняя ключевая ставка за период · ${percentLabel(forecast.average)}. " +
                        "Данные ЦБ по ${dateLabel(forecast.asOf.toString(), true)}. Далее ставка считается неизменной.",
                        color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                if (current.rateIsEstimated) {
                    Text("Ставка рассчитана по сумме выплаты за текущий купонный период.",
                        color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                current.matchedThrough?.let {
                    Text("Тип определён по календарю. Суммы купонов по ${dateLabel(it, true)} включительно " +
                        "совпадают с расчётом по текущей ставке.", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                val formula = bond.couponFormula()
                if (formula != null) Text("Формула купона · $formula", color = Forest)
                else bond.coupon?.benchmarkLabel?.let { Text("Базовая ставка · $it", color = Muted) }
                if (current.rate != null) InfoRow("Дата выплаты купона", dateLabel(data.math.currentCouponDate(bond, today), true))
                else if (bond.coupon == null) Text("Обновите данные выпуска, чтобы загрузить условия купона.", color = Muted)
                InfoRow("НКД по последней котировке", rubles(recent?.accrued?.toBigDecimalOrNull()))
                InfoRow("Дата последней котировки", dateLabel(recent?.date, true))
                InfoRow("Плановое погашение", dateLabel(data.math.maturityDate(bond), true))
                InfoRow("Ближайшая оферта", dateLabel(offerDate, true))
                InfoRow("Календарь обновлён", if (bond.calendarUpdatedAt > 0) instantLabel(bond.calendarUpdatedAt) else "Ещё не загружен")
                TextButton(onClick = {
                    val ticker = Uri.encode(bond.secid.lowercase())
                    context.startActivity(Intent(Intent.ACTION_VIEW, "https://www.moex.com/ru/bonds/$ticker".toUri()))
                }) { Text("Карточка на Мосбирже") }
                if (bond.hasDefaultHistory) {
                    TextButton(onClick = {
                        context.startActivity(Intent(Intent.ACTION_VIEW,
                            "https://www.moex.com/ru/listing/emidocs.aspx?pageNumber=0&type=4".toUri()))
                    }) { Text("Реестр дефолтов Мосбиржи") }
                }
            }
        }
        item { BondPriceChart(bond.isin, priceQuotes) }
        if (offerDate != null) {
            bond.offerDetails?.let { offer ->
                item { BondOfferDetails(offerDate, offer) }
            }
        }
        item { Button(onClick = add) { Glyph(Symbol.PLUS); Text("Добавить сделку") } }
        item { SectionTitle("Сделки") }
        items(trades, key = { it.id }) { item -> TradeRow(data, item) { edit(item) } }
        item { SectionTitle("Выплаты по выпуску") }
        item(key = "issue-payment-controls") {
            IssuePaymentControls(period, type, { period = it }) {
                if (period == IssuePaymentPeriod.PLANNED) plannedType = it else pastType = it
            }
        }
        if (payouts.isEmpty()) item {
            val message = when {
                bond.calendarUpdatedAt == 0L && data.payments.none { it.isin == bond.isin } -> "Календарь выплат ещё не загружен"
                type != IssuePaymentType.ALL -> "Выплат этого типа за выбранный период нет"
                period == IssuePaymentPeriod.PLANNED -> "Планируемых выплат пока нет"
                else -> "Прошедших выплат пока нет"
            }
            Sheet { Text(message, color = Muted) }
        }
        items(payouts, key = { it.id }) { item -> PaymentRow(data, item) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun IssuePaymentControls(
    period: IssuePaymentPeriod,
    type: IssuePaymentType,
    selectPeriod: (IssuePaymentPeriod) -> Unit,
    selectType: (IssuePaymentType) -> Unit
) {
    Sheet {
        SecondaryTabRow(selectedTabIndex = period.ordinal, containerColor = CardWhite) {
            IssuePaymentPeriod.entries.forEach { option ->
                Tab(selected = period == option, onClick = { selectPeriod(option) },
                    text = { Text(option.label) })
            }
        }
        PaymentTypePicker(type, selectType)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PaymentTypePicker(type: IssuePaymentType, selectType: (IssuePaymentType) -> Unit, compact: Boolean = false) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        IssuePaymentType.entries.forEach { option ->
            val label = if (compact && option == IssuePaymentType.PRINCIPAL) "Погашения" else option.label
            FilterChip(selected = type == option, onClick = { selectType(option) }, label = { Text(label) })
        }
    }
}

@Composable
private fun BondOfferDetails(date: String, offer: OfferDetails) {
    fun moneyLabel(amount: String): String = if (offer.currency?.isRubles() == true) rubles(amount.toBigDecimal())
        else listOfNotNull(decimalLabel(amount), offer.currency).joinToString(" ")

    Sheet {
        Text("Условия оферты", style = MaterialTheme.typography.titleLarge)
        InfoRow("Дата оферты", dateLabel(date, true))
        offer.type?.let { InfoRow("Тип оферты", it) }
        offer.startDate?.let { InfoRow("Подача заявок с", dateLabel(it, true)) }
        offer.endDate?.let { InfoRow("Подача заявок по", dateLabel(it, true)) }
        offer.pricePercent?.let { InfoRow("Цена выкупа", "${decimalLabel(it)} % от номинала") }
        offer.amount?.let { InfoRow("Сумма на бумагу", moneyLabel(it)) }
        offer.nominal?.let { InfoRow("Номинал по оферте", moneyLabel(it)) }
        offer.agent?.let { InfoRow("Агент", it) }
    }
}

@Composable
fun BackupPage(data: Portfolio, save: () -> Unit, open: () -> Unit, share: () -> Unit) {
    PageList {
        item { PageHeader("Резервная копия", "Перенос портфеля между устройствами") }
        item {
            Sheet {
                Text("Google Drive", style = MaterialTheme.typography.headlineMedium)
                Text("Выберите Google Drive в системном окне. Если Диск там недоступен, воспользуйтесь кнопкой «Поделиться копией» или скачайте файл из Диска перед восстановлением.", color = Muted)
                Button(onClick = save, modifier = Modifier.fillMaxWidth()) { Text("Сохранить копию") }
                OutlinedButton(onClick = open, modifier = Modifier.fillMaxWidth()) { Text("Открыть копию") }
                TextButton(onClick = share, modifier = Modifier.fillMaxWidth()) { Text("Поделиться копией") }
            }
        }
        item {
            Sheet {
                Text("В копию входят", style = MaterialTheme.typography.titleLarge)
                InfoRow("Портфели", data.accounts.size.toString())
                InfoRow("Сделки", data.trades.size.toString())
                InfoRow("События календаря", data.payments.count { it.isScheduled }.toString())
                InfoRow("Сохранённые котировки", data.quotes.size.toString())
            }
        }
    }
}

@Composable
fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = Muted)
        Text(value, fontWeight = FontWeight.SemiBold)
    }
}

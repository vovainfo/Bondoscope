package ru.bondmobile

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.NumberFormat
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToInt

internal val chartAxisInset = 10.dp
internal val priceLineColor = Color(0xFF315EC1)
internal val keyRateColor = Color(0xFFAD4B0B)
internal val couponLineColor = Color(0xFF8038A8)
private val cent = BigDecimal("0.01")
private val tickMultipliers = listOf("1", "2", "2.5", "5", "10").map(::BigDecimal)
private val axisUnits = listOf(12 to "трлн ₽", 9 to "млрд ₽", 6 to "млн ₽", 3 to "тыс. ₽")

internal enum class ChartUnit { RUBLES, PERCENT }

internal class ChartScale(minimum: BigDecimal, maximum: BigDecimal, unit: ChartUnit = ChartUnit.RUBLES) {
    val ticks: List<BigDecimal>
    val labels: List<String>
    val maximumTick: BigDecimal get() = ticks.first()
    private val range: Double

    init {
        val margin = if (minimum.compareTo(maximum) == 0) maximum.abs().movePointLeft(2).max(cent)
            else BigDecimal.ZERO
        val low = (minimum - margin).let { if (minimum.signum() >= 0) it.max(BigDecimal.ZERO) else it }
        val high = maximum + margin
        val roughStep = (high - low).divide(BigDecimal(4)).max(cent)
        val magnitude = roughStep.precision() - roughStep.scale() - 1
        val step = tickMultipliers.first { it.scaleByPowerOfTen(magnitude) >= roughStep }.scaleByPowerOfTen(magnitude)
        val bottom = low.divide(step, 0, RoundingMode.FLOOR) * step
        val top = high.divide(step, 0, RoundingMode.CEILING) * step
        range = (top - bottom).toDouble()
        ticks = generateSequence(top) { it - step }.takeWhile { it >= bottom }.toList()

        val largest = top.abs().max(bottom.abs())
        val (exponent, suffix) = when (unit) {
            ChartUnit.PERCENT -> 0 to "%"
            ChartUnit.RUBLES -> axisUnits.firstOrNull { (power, _) ->
                largest >= BigDecimal.ONE.scaleByPowerOfTen(power) && step >= BigDecimal.ONE.scaleByPowerOfTen(power - 2)
            } ?: (0 to "₽")
        }
        val formatter = NumberFormat.getNumberInstance(Locale.forLanguageTag("ru-RU"))
        labels = ticks.map { tick ->
            val scaled = tick.movePointLeft(exponent).stripTrailingZeros()
            formatter.maximumFractionDigits = scaled.scale().coerceAtLeast(0)
            formatter.format(scaled).replace('-', '−') + "\u00a0" + suffix
        }
    }

    fun y(value: BigDecimal, height: Float, inset: Float): Float =
        inset + ((maximumTick - value).toDouble() / range * (height - 2f * inset)).toFloat()

    fun percentLabels(): List<String> = listOf(maximumTick, (maximumTick + ticks.last()).divide(BigDecimal(2)), ticks.last())
        .map { decimalLabel(it.toPlainString()) + "\u00a0%" }
}

@Composable
internal fun AxisChart(
    scale: ChartScale?, height: Dp, priceScale: ChartScale? = null, rateScale: ChartScale? = null,
    rateColor: Color = keyRateColor,
    plot: @Composable () -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val axisWidth = maxWidth * if (priceScale == null && rateScale == null) 0.44f else 0.32f
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (scale != null) AxisLabels(scale, height, axisWidth)
            Column(Modifier.weight(1f)) { plot() }
            when {
                priceScale != null && rateScale != null -> {
                    val prices = priceScale.percentLabels()
                    val rates = rateScale.percentLabels()
                    Column(Modifier.widthIn(max = axisWidth).height(height), verticalArrangement = Arrangement.SpaceBetween) {
                        prices.indices.forEach { index ->
                            Column {
                                Text(prices[index], color = priceLineColor, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                                Text(rates[index], color = rateColor, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                            }
                        }
                    }
                }
                priceScale != null -> AxisLabels(priceScale, height, axisWidth, rightColor = priceLineColor)
                rateScale != null -> AxisLabels(rateScale, height, axisWidth, rightColor = rateColor)
            }
        }
    }
}

@Composable
private fun AxisLabels(scale: ChartScale, height: Dp, axisWidth: Dp, rightColor: Color? = null) {
    Layout(content = {
        scale.labels.forEach { label ->
            Text(label, color = rightColor ?: Muted, style = MaterialTheme.typography.bodySmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }, modifier = Modifier.widthIn(max = axisWidth).height(height)) { measurables, constraints ->
        val labels = measurables.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        val width = labels.maxOf { it.width }
        val chartHeight = constraints.maxHeight
        val inset = chartAxisInset.toPx()
        layout(width, chartHeight) {
            labels.forEachIndexed { index, label ->
                val center = scale.y(scale.ticks[index], chartHeight.toFloat(), inset).roundToInt()
                label.placeRelative(if (rightColor != null) 0 else width - label.width, center - label.height / 2)
            }
        }
    }
}

internal fun DrawScope.drawChartGrid(scale: ChartScale) {
    val inset = chartAxisInset.toPx()
    scale.ticks.forEach { tick ->
        val y = scale.y(tick, size.height, inset)
        drawLine(Divider, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
    }
}

@Composable
internal fun ChartPeriodPicker(days: Int, onSelect: (Int) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(7 to "Неделя", 30 to "1 мес", 90 to "3 мес", 365 to "1 год", 0 to "Всё").forEach { (range, label) ->
            FilterChip(days == range, { onSelect(range) }, { Text(label, maxLines = 1) })
        }
    }
}

internal data class LinePoint(
    val date: LocalDate,
    val value: BigDecimal?,
    val approximate: Boolean = false,
    val partial: Boolean = false,
    val pricePercent: BigDecimal? = null,
    val keyRate: BigDecimal? = null,
    val couponRate: BigDecimal? = null
) {
    val hasValue: Boolean get() = value != null || pricePercent != null || keyRate != null || couponRate != null
}

internal class LineScales(points: List<LinePoint>, unit: ChartUnit) {
    private fun scale(values: List<BigDecimal>, unit: ChartUnit = ChartUnit.PERCENT) =
        if (values.isEmpty()) null else ChartScale(values.min(), values.max(), unit)

    val primary = scale(points.mapNotNull { it.value }, unit)
    val price = scale(points.mapNotNull { it.pricePercent })
    val rates = scale(points.mapNotNull { it.keyRate } + points.mapNotNull { it.couponRate })
    val rateColor = when {
        points.none { it.couponRate != null } -> keyRateColor
        points.none { it.keyRate != null } -> couponLineColor
        else -> Muted
    }
}

@Composable
internal fun LineChart(points: List<LinePoint>, activeIndex: Int, unit: ChartUnit, description: String, select: (Int) -> Unit) {
    val scales = remember(points, unit) { LineScales(points, unit) }
    val scale = scales.primary
    val priceScale = scales.price
    val rateScale = scales.rates
    val paired = priceScale != null && rateScale != null
    val pairedLabelHeight = MaterialTheme.typography.bodySmall.lineHeight
    val start = points.first().date.toEpochDay()
    val offsets = remember(points, start) { points.map { (it.date.toEpochDay() - start).toFloat() } }
    val span = offsets.last()
    val plotHeight = if (paired) 190.dp else 150.dp
    val horizontalInset = 6.dp
    AxisChart(scale, plotHeight, priceScale, rateScale, scales.rateColor) {
        Canvas(Modifier.fillMaxWidth().height(plotHeight).semantics { contentDescription = description }
            .pointerInput(offsets, select) {
                detectTapGestures { tap ->
                    val inset = horizontalInset.toPx()
                    val width = (size.width - 2 * inset).coerceAtLeast(1f)
                    val target = ((tap.x - inset) / width).coerceIn(0f, 1f) * span
                    select(offsets.indices.minBy { kotlin.math.abs(offsets[it] - target) })
                }
            }) {
            val pad = horizontalInset.toPx()
            val inset = chartAxisInset.toPx()
            fun x(index: Int) = if (span == 0f) size.width / 2
                else pad + offsets[index] / span * (size.width - 2 * pad)
            if (scale != null) drawChartGrid(scale)
            else if (!paired) (priceScale ?: rateScale)?.let { drawChartGrid(it) }
            if (activeIndex in points.indices) {
                val selectedX = x(activeIndex)
                drawLine(Divider, Offset(selectedX, 0f), Offset(selectedX, size.height), 1.dp.toPx())
            }
            var previous: Offset? = null
            if (scale != null) points.forEachIndexed { index, point ->
                val here = point.value?.let { Offset(x(index), scale.y(it, size.height, inset)) }
                if (here != null) {
                    previous?.let {
                        val partial = point.partial || points[index - 1].partial
                        drawLine(if (partial) Amber else Forest, it, here, 2.dp.toPx(), StrokeCap.Round)
                    } ?: drawCircle(Forest, 2.dp.toPx(), here)
                    if (point.approximate) drawCircle(Amber, 2.dp.toPx(), here)
                }
                previous = here
            }
            // Each pair of labels has the price above the key rate.
            val labelOffset = if (paired) pairedLabelHeight.toPx() / 2 else 0f
            val percentInset = if (paired) pairedLabelHeight.toPx() else inset
            if (rateScale != null) {
                drawRates(points, rateScale, activeIndex, percentInset, labelOffset, ::x, keyRateColor) { it.keyRate }
                drawRates(points, rateScale, activeIndex, percentInset, labelOffset, ::x, couponLineColor) { it.couponRate }
            }
            if (priceScale != null) drawPrices(points, priceScale, activeIndex, percentInset, -labelOffset, ::x)
            val active = points.getOrNull(activeIndex)
            if (scale != null) active?.value?.let { value ->
                val position = Offset(x(activeIndex), scale.y(value, size.height, inset))
                drawCircle(if (active.approximate) Amber else Forest, 4.dp.toPx(), position)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val style = if (priceScale == null && rateScale == null) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall
            Text(dateLabel(points.first().date.toString(), short = true), color = Muted, style = style)
            if (span != 0f) Text(dateLabel(points.last().date.toString(), short = true), color = Muted, style = style)
        }
    }
}

private fun DrawScope.drawRates(
    points: List<LinePoint>, scale: ChartScale, activeIndex: Int, inset: Float, offset: Float, x: (Int) -> Float,
    color: Color, value: (LinePoint) -> BigDecimal?
) {
    val path = Path()
    var previousY: Float? = null
    val width = 2.dp.toPx()
    points.forEachIndexed { index, point ->
        val rate = value(point)
        if (rate == null) {
            previousY?.let { path.lineTo(x(index - 1), it) }
            previousY = null
            return@forEachIndexed
        }
        val y = scale.y(rate, size.height, inset) + offset
        val before = previousY
        if (before == null) {
            path.moveTo(x(index), y)
            drawCircle(color, width, Offset(x(index), y))
        } else if (y != before) {
            path.lineTo(x(index), before)
            path.lineTo(x(index), y)
        }
        if (index == activeIndex) drawCircle(color, 4.dp.toPx(), Offset(x(index), y))
        previousY = y
    }
    previousY?.let { path.lineTo(x(points.lastIndex), it) }
    drawPath(path, color, style = Stroke(width))
}

private fun DrawScope.drawPrices(
    points: List<LinePoint>, scale: ChartScale, activeIndex: Int, inset: Float, offset: Float, x: (Int) -> Float
) {
    val path = Path()
    points.forEachIndexed { index, point ->
        val price = point.pricePercent ?: return@forEachIndexed
        val position = Offset(x(index), scale.y(price, size.height, inset) + offset)
        if (points.getOrNull(index - 1)?.pricePercent == null) {
            path.moveTo(position.x, position.y)
            if (points.getOrNull(index + 1)?.pricePercent == null) drawCircle(priceLineColor, 2.dp.toPx(), position)
        } else {
            path.lineTo(position.x, position.y)
        }
        if (index == activeIndex) drawCircle(priceLineColor, 5.dp.toPx(), position, style = Stroke(2.dp.toPx()))
    }
    // Keep both lines visible when the portfolio nominal stays constant and the curves coincide.
    val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))
    drawPath(path, priceLineColor, style = Stroke(width = 2.dp.toPx(), pathEffect = dash))
}

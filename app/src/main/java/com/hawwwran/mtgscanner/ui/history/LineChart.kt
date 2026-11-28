package com.hawwwran.mtgscanner.ui.history

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.hawwwran.mtgscanner.data.Pricing
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** One line of a [LineChart]: [label] and a value at each of the chart's times. */
class ChartLine(val label: String, val color: Color, val values: List<Double>)

/**
 * Money over time: [times] ascending (epoch ms), every line with a value at each, placed by
 * time (retrievals days apart sit days apart). Above it the readout: the values at the time a tap
 * or a drag picked, the newest until then; with several lines it is the legend too. [marked]
 * puts a dot on every value where they don't crowd: the times are the only ones known (a card's
 * retrievals), the line between them is no price the app had.
 */
@Composable
fun LineChart(times: List<Long>, lines: List<ChartLine>, pricing: Pricing, modifier: Modifier = Modifier, marked: Boolean = false) {
    if (times.isEmpty() || lines.isEmpty()) return
    // Kept as a time, not an index: a value chart's last time is "now", new with every write to
    // the cards, and the pick mustn't jump back under the finger. A time gone shows the newest.
    var pickedAt by remember { mutableStateOf<Long?>(null) }
    val picked = pickedAt?.let { times.binarySearch(it) }?.takeIf { it >= 0 }
    val at = picked ?: times.lastIndex
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Readout(times[at], lines, at, pricing)
        Plot(times, lines, pricing, picked, marked, onPick = { pickedAt = times[it] })
    }
}

@Composable
private fun Readout(time: Long, lines: List<ChartLine>, at: Int, pricing: Pricing) {
    val date = remember(time) { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(time)) }
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    val single = lines.singleOrNull()
    if (single != null) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(pricing.format(single.values[at]), style = MaterialTheme.typography.titleLarge)
            Text(date, style = MaterialTheme.typography.bodySmall, color = secondary, modifier = Modifier.padding(bottom = 3.dp))
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(date, style = MaterialTheme.typography.bodySmall, color = secondary)
        lines.forEach { line ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                // A line key, not a box: the legend mirrors the mark.
                Canvas(Modifier.size(16.dp, 10.dp)) {
                    drawLine(line.color, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 2.dp.toPx(), StrokeCap.Round)
                }
                Spacer(Modifier.width(8.dp))
                Text(line.label, style = MaterialTheme.typography.bodyMedium, color = secondary, modifier = Modifier.weight(1f))
                Text(pricing.format(line.values[at]), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun Plot(times: List<Long>, lines: List<ChartLine>, pricing: Pricing, picked: Int?, marked: Boolean, onPick: (Int) -> Unit) {
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val grid = MaterialTheme.colorScheme.outlineVariant
    // The ring around a dot is the surface it sits on, so it stays clear of a line it crosses.
    val surface = MaterialTheme.colorScheme.surface
    val ticks = remember(lines) { niceTicks(lines.minOf { it.values.min() }, lines.maxOf { it.values.max() }) }
    val tickLabels = remember(ticks, pricing) {
        val decimals = tickDecimals(ticks[1] - ticks[0])
        ticks.map { pricing.format(it, decimals) }
    }
    val dates = remember(times) { axisDates(times) }
    val density = LocalDensity.current
    val pad = with(density) { 8.dp.toPx() }
    val gutter = remember(tickLabels, labelStyle, pad) { tickLabels.maxOf { measurer.measure(it, labelStyle).size.width } + pad }
    val dateHeight = remember(labelStyle) { measurer.measure("0", labelStyle).size.height.toFloat() }
    val frame = { width: Float, height: Float -> Frame(times, ticks, gutter, width, height, pad, dateHeight) }
    // The gestures read the newest through these, not keys: a value chart's last time is "now",
    // new whenever the cards change, and restarting them on it cut a drag short.
    val currentFrame by rememberUpdatedState(frame)
    val currentPick by rememberUpdatedState(onPick)
    Canvas(
        Modifier.fillMaxWidth().height(180.dp)
            .pointerInput(Unit) { detectTapGestures { currentPick(currentFrame(size.width.toFloat(), size.height.toFloat()).nearest(it.x)) } }
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    currentPick(currentFrame(size.width.toFloat(), size.height.toFloat()).nearest(change.position.x))
                }
            },
    ) {
        val f = frame(size.width, size.height)
        ticks.forEachIndexed { i, tick ->
            val y = f.y(tick)
            drawLine(grid, Offset(f.left, y), Offset(f.right, y), 1.dp.toPx())
            val label = measurer.measure(tickLabels[i], labelStyle)
            drawText(label, topLeft = Offset(f.left - label.size.width - 8.dp.toPx(), y - label.size.height / 2))
        }
        drawDates(measurer, dates, labelStyle, f)
        picked?.let { i -> drawLine(grid, Offset(f.x(times[i]), f.top), Offset(f.x(times[i]), f.bottom), 1.dp.toPx()) }
        lines.forEach { line ->
            if (times.size > 1) {
                val path = Path()
                times.forEachIndexed { i, t -> if (i == 0) path.moveTo(f.x(t), f.y(line.values[i])) else path.lineTo(f.x(t), f.y(line.values[i])) }
                drawPath(path, line.color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            val dot = { i: Int ->
                val center = Offset(f.x(times[i]), f.y(line.values[i]))
                drawCircle(surface, 6.dp.toPx(), center)
                drawCircle(line.color, 4.dp.toPx(), center)
            }
            if (marked && f.spacing() >= MIN_MARK_SPACING.toPx()) times.indices.forEach(dot) else dot(picked ?: times.lastIndex)
        }
    }
}

/** Where values and times land in a plot [width] by [height] px, its value labels left of [gutter]. */
private class Frame(
    private val times: List<Long>,
    ticks: List<Double>,
    gutter: Float,
    width: Float,
    height: Float,
    pad: Float,
    dateHeight: Float,
) {
    val left = gutter
    val right = width - pad
    val top = pad
    val bottom = height - dateHeight - pad
    private val low = ticks.first()
    private val high = ticks.last()

    fun x(t: Long): Float {
        val span = times.last() - times.first()
        return if (span == 0L) (left + right) / 2 else left + (right - left) * ((t - times.first()).toFloat() / span)
    }

    fun y(v: Double): Float = bottom - (bottom - top) * ((v - low) / (high - low)).toFloat()

    fun spacing(): Float = times.zipWithNext { a, b -> x(b) - x(a) }.minOrNull() ?: Float.MAX_VALUE

    fun nearest(px: Float): Int = times.indices.minBy { abs(x(times[it]) - px) }
}

/** Dots closer than this would run into one line. */
private val MIN_MARK_SPACING = 14.dp

/** The first and last times as dates, and the middle one where they fit. */
private class AxisDates(val first: String, val middle: String?, val middleAt: Long, val last: String?)

private fun axisDates(times: List<Long>): AxisDates {
    val year = { t: Long -> Calendar.getInstance().apply { timeInMillis = t }.get(Calendar.YEAR) }
    val skeleton = if (year(times.first()) != year(times.last())) "dMMMyy" else "dMMM"
    val format = SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(Locale.getDefault(), skeleton), Locale.getDefault())
    val middleAt = (times.first() + times.last()) / 2
    val span = times.last() - times.first()
    return AxisDates(
        format.format(Date(times.first())),
        // Two days apart at least, or the middle date repeats one of the ends.
        format.format(Date(middleAt)).takeIf { span >= 2 * 86_400_000L },
        middleAt,
        format.format(Date(times.last())).takeIf { span > 0 },
    )
}

private fun DrawScope.drawDates(measurer: TextMeasurer, dates: AxisDates, style: TextStyle, f: Frame) {
    val y = f.bottom + 4.dp.toPx()
    val first = measurer.measure(dates.first, style)
    val last = dates.last?.let { measurer.measure(it, style) }
    if (last == null) {
        drawText(first, topLeft = Offset((f.left + f.right - first.size.width) / 2, y))
        return
    }
    drawText(first, topLeft = Offset(f.left, y))
    drawText(last, topLeft = Offset(f.right - last.size.width, y))
    val middle = dates.middle?.let { measurer.measure(it, style) } ?: return
    val x = f.x(dates.middleAt) - middle.size.width / 2
    val gap = 16.dp.toPx()
    if (x > f.left + first.size.width + gap && x + middle.size.width < f.right - last.size.width - gap) drawText(middle, topLeft = Offset(x, y))
}

/**
 * Round values for an axis from [min] to [max], about [count] of them, spanning both; never below
 * zero for values that aren't. A flat line gets a span around it.
 */
internal fun niceTicks(min: Double, max: Double, count: Int = 4): List<Double> {
    var low = min
    var high = max
    if (high - low < 1e-9) {
        val pad = if (abs(high) > 1e-9) abs(high) * 0.1 else 1.0
        low -= pad
        high += pad
    }
    if (min >= 0) low = low.coerceAtLeast(0.0)
    // Money: no step under a cent, however flat the line.
    val step = maxOf(niceStep((high - low) / (count - 1)), 0.01)
    // A value on a tick mustn't floor or ceil past it: 0.3 / 0.1 is 2.9999999999999996.
    val start = floor(low / step + 1e-9) * step
    val end = ceil(high / step - 1e-9) * step
    val n = Math.round((end - start) / step).toInt().coerceAtLeast(1)
    // Rounded to the step's decimals: 0.1 * 3 isn't 0.3 in floating point.
    val decimals = (-floor(log10(step))).toInt().coerceAtLeast(0)
    val scale = 10.0.pow(decimals)
    return (0..n).map { Math.round((start + it * step) * scale) / scale }
}

/** Whole units for ticks that step by them, else cents, or as many decimals as tell the ticks apart. */
internal fun tickDecimals(step: Double): Int = if (step >= 1.0) 0 else ceil(-log10(step) - 1e-9).toInt().coerceAtLeast(2)

/** 1, 2 or 5 times a power of ten, nearest [rough]. */
private fun niceStep(rough: Double): Double {
    val magnitude = 10.0.pow(floor(log10(rough)))
    val f = rough / magnitude
    return magnitude * when {
        f < 1.5 -> 1.0
        f < 3.0 -> 2.0
        f < 7.0 -> 5.0
        else -> 10.0
    }
}

package io.github.valnrys.teambayes.players

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import io.github.valnrys.teambayes.R
import io.github.valnrys.teambayes.ui.theme.TeamBayesTypography
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Lets tests find the chart. */
internal const val RATING_CHART_TAG = "rating-chart"

/** How far above the top and below the bottom dot the chart reaches, so the line isn't glued to the edges. */
private const val PADDING_FRACTION = 0.08f

/**
 * The rating-history line chart, drawn with Compose [Canvas]: no chart library, so no
 * new dependency and no big chunk to ship.
 *
 * Dots are spaced evenly, one per game (the web's chart does the same: its x axis is a
 * list of dates, not a time scale). The lowest and highest Skill are written beside the
 * plot, and the left and right ends are labelled "Start" and the last game's date.
 *
 * **TalkBack.** A picture has no text, so the whole chart is one element with a spoken
 * summary ("Skill went from 333 at the start to 358 after 9 games. Lowest …"); the
 * drawing and its labels are hidden from accessibility so they aren't read twice.
 *
 * @param points at least two: the start, then each game, oldest first.
 */
@Composable
internal fun RatingChart(points: List<ChartPoint>, zone: ZoneId, modifier: Modifier = Modifier) {
    val low = points.minOf { it.skill }
    val high = points.maxOf { it.skill }
    val games = points.size - 1
    val summary = pluralStringResource(R.plurals.players_chart_summary, games, points.first().skill, points.last().skill, games, low, high)
    val startLabel = stringResource(R.string.players_chart_start)
    val lastDay = remember(points, zone) {
        points.last().playedAt?.let {
            DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(Instant.ofEpochMilli(it).atZone(zone).toLocalDate())
        }.orEmpty()
    }
    val line = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val labelStyle = TeamBayesTypography.numbers.copy(fontSize = MaterialTheme.typography.labelSmall.fontSize)
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag(RATING_CHART_TAG)
            .clearAndSetSemantics { contentDescription = summary },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(modifier = Modifier.height(180.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(
                modifier = Modifier
                    .fillMaxHeight()
                    .widthIn(min = 36.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(high.toString(), style = labelStyle, color = labelColor)
                Text(low.toString(), style = labelStyle, color = labelColor)
            }
            Canvas(modifier = Modifier.weight(1f).fillMaxHeight()) {
                val span = (high - low).coerceAtLeast(1).toFloat()
                val pad = span * PADDING_FRACTION
                val top = high + pad
                val bottom = low - pad
                fun x(i: Int) = size.width * i / (points.size - 1)
                fun y(skill: Int) = size.height * (top - skill) / (top - bottom)

                // Light lines at the highest and lowest Skill, matching the numbers beside them.
                for (skill in listOf(high, low)) {
                    drawLine(grid, Offset(0f, y(skill)), Offset(size.width, y(skill)), strokeWidth = 1.dp.toPx())
                }
                val path = Path()
                points.forEachIndexed { i, p -> if (i == 0) path.moveTo(x(i), y(p.skill)) else path.lineTo(x(i), y(p.skill)) }
                drawPath(path, line, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                // A dot on the latest rating: where they are now.
                drawCircle(line, radius = 4.dp.toPx(), center = Offset(x(points.size - 1), y(points.last().skill)))
            }
        }
        Row(modifier = Modifier.fillMaxWidth().padding(start = 44.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(startLabel, style = MaterialTheme.typography.labelSmall, color = labelColor)
            Text(lastDay, style = MaterialTheme.typography.labelSmall, color = labelColor)
        }
    }
}

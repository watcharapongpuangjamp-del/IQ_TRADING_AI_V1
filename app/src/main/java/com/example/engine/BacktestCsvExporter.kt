package com.example.engine

import com.example.model.BacktestReport
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Serializes walk-forward [BacktestReport] summary metrics, folds, regime breakdown,
 * and simulated trade logs into a standard UTF-8 CSV document for external analysis.
 */
object BacktestCsvExporter {

    fun buildSuggestedFileName(
        report: BacktestReport,
        nowMillis: Long = System.currentTimeMillis()
    ): String {
        val safeInstrument = report.instrument
            .trim()
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .trim('_')
            .ifBlank { "asset" }
        val safeTf = report.timeframe
            .trim()
            .replace(Regex("[^A-Za-z0-9_-]+"), "_")
            .ifBlank { "1m" }
        val fmt = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return "iq_backtest_${safeInstrument}_${safeTf}_${fmt.format(Date(nowMillis))}.csv"
    }

    fun toCsv(
        report: BacktestReport,
        exportedAtMillis: Long = System.currentTimeMillis()
    ): String {
        val sb = StringBuilder()
        val endingBalance = (report.initialCapital + report.netPnl).coerceAtLeast(0.0)

        sb.append("[BACKTEST_SUMMARY]\n")
        sb.append("metric,value\n")
        val summaryRows = listOf(
            "exported_at_iso" to formatUtcIso(exportedAtMillis),
            "instrument" to report.instrument,
            "timeframe" to report.timeframe,
            "strategy_id" to report.strategyId,
            "strategy_name" to report.strategyName,
            "source_label" to report.sourceLabel,
            "bars_evaluated" to report.barsEvaluated.toString(),
            "total_trades" to report.totalTrades.toString(),
            "wins" to report.wins.toString(),
            "losses" to report.losses.toString(),
            "win_rate_pct" to String.format(Locale.US, "%.2f", report.winRatePct),
            "initial_capital" to String.format(Locale.US, "%.2f", report.initialCapital),
            "net_pnl" to String.format(Locale.US, "%.2f", report.netPnl),
            "ending_balance" to String.format(Locale.US, "%.2f", endingBalance),
            "return_on_capital_pct" to String.format(Locale.US, "%.2f", report.returnOnCapitalPct),
            "gross_profit" to String.format(Locale.US, "%.2f", report.grossProfit),
            "gross_loss" to String.format(Locale.US, "%.2f", report.grossLoss),
            "profit_factor" to String.format(Locale.US, "%.3f", report.profitFactor),
            "max_drawdown" to String.format(Locale.US, "%.2f", report.maxDrawdown),
            "max_drawdown_pct" to String.format(Locale.US, "%.2f", report.maxDrawdownPct),
            "expectancy" to String.format(Locale.US, "%.2f", report.expectancy),
            "avg_win" to String.format(Locale.US, "%.2f", report.avgWin),
            "avg_loss" to String.format(Locale.US, "%.2f", report.avgLoss),
            "recovery_factor" to String.format(Locale.US, "%.2f", report.recoveryFactor),
            "max_consecutive_wins" to report.maxConsecutiveWins.toString(),
            "max_consecutive_losses" to report.maxConsecutiveLosses.toString(),
            "out_of_sample_passed" to report.outOfSamplePassed.toString(),
            "validation_summary" to report.validationSummary,
            "tested_parameters" to report.testedParametersSummary
        )
        for ((k, v) in summaryRows) {
            sb.append(csvCell(k)).append(',').append(csvCell(v)).append('\n')
        }

        if (report.walkForwardFolds.isNotEmpty()) {
            sb.append('\n')
            sb.append("[WALK_FORWARD_FOLDS]\n")
            sb.append("fold_index,train_bars,test_bars,trades,wins,win_rate_pct,net_pnl,profit_factor,max_drawdown\n")
            for (fold in report.walkForwardFolds) {
                sb.append(
                    listOf(
                        fold.foldIndex.toString(),
                        fold.trainBars.toString(),
                        fold.testBars.toString(),
                        fold.trades.toString(),
                        fold.wins.toString(),
                        String.format(Locale.US, "%.2f", fold.winRatePct),
                        String.format(Locale.US, "%.2f", fold.netPnl),
                        String.format(Locale.US, "%.3f", fold.profitFactor),
                        String.format(Locale.US, "%.2f", fold.maxDrawdown)
                    ).joinToString(",")
                ).append('\n')
            }
        }

        if (report.regimeBreakdown.isNotEmpty()) {
            sb.append('\n')
            sb.append("[REGIME_BREAKDOWN]\n")
            sb.append("market_regime,total_trades,wins,losses,win_rate_pct,net_pnl,profit_factor\n")
            for (row in report.regimeBreakdown) {
                sb.append(
                    listOf(
                        csvCell(row.label),
                        row.totalTrades.toString(),
                        row.wins.toString(),
                        row.losses.toString(),
                        String.format(Locale.US, "%.2f", row.winRatePct),
                        String.format(Locale.US, "%.2f", row.netPnl),
                        String.format(Locale.US, "%.3f", row.profitFactor)
                    ).joinToString(",")
                ).append('\n')
            }
        }

        sb.append('\n')
        sb.append("[TRADE_LOGS]\n")
        sb.append(
            listOf(
                "trade_no",
                "timestamp_ms",
                "timestamp_iso",
                "instrument",
                "timeframe",
                "direction",
                "strategy_name",
                "market_regime",
                "entry_price",
                "exit_price",
                "pnl",
                "cumulative_pnl",
                "status"
            ).joinToString(",")
        ).append('\n')

        var cumulativePnl = 0.0
        report.simulatedTrades.forEachIndexed { idx, trade ->
            cumulativePnl += trade.pnl
            val row = listOf(
                (idx + 1).toString(),
                trade.timestampMillis.toString(),
                csvCell(formatUtcIso(trade.timestampMillis)),
                csvCell(report.instrument),
                csvCell(report.timeframe),
                csvCell(trade.direction),
                csvCell(trade.strategyName),
                csvCell(trade.marketRegime),
                String.format(Locale.US, "%.6f", trade.entryPrice),
                String.format(Locale.US, "%.6f", trade.exitPrice),
                String.format(Locale.US, "%.2f", trade.pnl),
                String.format(Locale.US, "%.2f", cumulativePnl),
                csvCell(trade.status)
            ).joinToString(",")
            sb.append(row).append('\n')
        }

        return sb.toString()
    }

    private fun formatUtcIso(millis: Long): String {
        val safeMillis = if (millis > 0L) millis else 0L
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date(safeMillis))
    }

    private fun csvCell(raw: String): String {
        val safe = if (raw.isNotEmpty() && (raw[0] == '=' || raw[0] == '@' || raw[0] == '\t')) {
            "'$raw"
        } else {
            raw
        }
        val needsQuote = safe.contains(',') || safe.contains('"') || safe.contains('\n') || safe.contains('\r')
        return if (!needsQuote) safe else "\"${safe.replace("\"", "\"\"")}\""
    }
}

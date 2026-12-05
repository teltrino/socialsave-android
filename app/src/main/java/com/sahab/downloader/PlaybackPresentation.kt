package com.sahab.downloader

import java.util.Locale

internal val playbackRates = listOf(50, 75, 100, 125, 150, 175, 200)

internal fun playbackRateLabel(percent: Int) =
    String.format(Locale.US, "%.2f", percent / 100f).trimEnd('0').trimEnd('.') + "×"

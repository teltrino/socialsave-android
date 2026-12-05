package com.sahab.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubRipTest {
    @Test fun readsUtf8BomAndSortedMultilineCaptions() {
        val input = "\uFEFF9\r\n00:01:02,400 --> 00:01:04,000\r\nOne\r\n<i>Two</i>\r\n\r\n1\r\n00:00:00,050 --> 00:00:01,500\r\nمرحبا"
        assertEquals(listOf(VideoCaption(50, 1500, "مرحبا"), VideoCaption(62400, 64000, "One\nTwo")),
            SubRip.read(input.byteInputStream()))
    }

    @Test fun ignoresInvalidAndReversedTimings() {
        assertTrue(SubRip.parse("1\n00:65:00,000 --> 00:66:00,000\nInvalid\n\n2\n00:00:05,000 --> 00:00:01,000\nReversed").isEmpty())
    }
}

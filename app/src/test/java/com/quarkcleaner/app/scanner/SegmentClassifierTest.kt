package com.quarkcleaner.app.scanner

import com.quarkcleaner.app.model.MatchCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SegmentClassifierTest {

    @Test
    fun detectsM3u8FolderWithTsSegments() {
        val files = listOf(
            FileEntryInfo("index.m3u8", 2_048L, false),
            FileEntryInfo("0001.ts", 1_500_000L, false),
            FileEntryInfo("0002.ts", 1_600_000L, false),
            FileEntryInfo("0003.ts", 1_400_000L, false)
        )
        val result = SegmentClassifier.classifyDirectory("movie_m3u8", files)
        assertNotNull(result)
        assertEquals(MatchCategory.M3U8_PACKAGE, result?.category)
        assertEquals(4, result?.fileCount)
    }

    @Test
    fun detectsQuarkExtensionlessNumericChunks() {
        val files = (1..25).map { i ->
            FileEntryInfo(name = i.toString(), sizeBytes = 512_000L, isDirectory = false)
        }
        val result = SegmentClassifier.classifyDirectory(".8f7a6b5c", files, isQuarkContext = true)
        assertNotNull(result)
        assertEquals(MatchCategory.QUARK_CHUNK_CACHE, result?.category)
        assertEquals(25, result?.fileCount)
    }

    @Test
    fun protectsNormalPhotoFolderFromFalsePositive() {
        val files = (1..20).map { i ->
            FileEntryInfo(name = "IMG_$i.jpg", sizeBytes = 2_000_000L, isDirectory = false)
        }
        val result = SegmentClassifier.classifyDirectory("Camera", files, isQuarkContext = true)
        assertNull(result)
    }

    @Test
    fun matchesSiblingM3u8FileWithLeadingDotFolder() {
        val matches = SegmentClassifier.findMatchingSiblingM3u8Names(
            folderName = ".demo_video",
            parentFileNames = listOf("demo_video.m3u8", "other.mp4")
        )
        assertEquals(listOf("demo_video.m3u8"), matches)
    }
}

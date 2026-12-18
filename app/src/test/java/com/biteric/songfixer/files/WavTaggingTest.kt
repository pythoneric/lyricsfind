package com.biteric.songfixer.files

import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * SongWriter.TAGGABLE must only list formats whose tags really get written: a WAV fix once
 * "succeeded" in jaudiotagger, wrote nothing, and was refused by the read-back check every time.
 */
class WavTaggingTest {
    @Test fun wavIsTaggableOnlyIfItsTagsReallyGetWritten() {
        val f = File.createTempFile("tagging", ".wav")
        try {
            f.writeBytes(pcmWav(seconds = 1))
            val audio = AudioFileIO.read(f)
            audio.tagOrCreateAndSetDefault.setField(FieldKey.TITLE, "Hello")
            audio.commit()
            val written = AudioFileIO.read(f).tag?.getFirst(FieldKey.TITLE) == "Hello"
            assertEquals("wav in TAGGABLE vs tags really written", written, "wav" in SongWriter.TAGGABLE)
        } finally {
            f.delete()
        }
    }

    @Test fun aiffIsNotTaggable() {
        // This jaudiotagger has no AIFF writer.
        assertEquals(false, "aif" in SongWriter.TAGGABLE || "aiff" in SongWriter.TAGGABLE)
    }

    private fun pcmWav(seconds: Int): ByteArray {
        val data = 44100 * 4 * seconds
        return ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + data); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(2); putInt(44100); putInt(176400); putShort(4); putShort(16)
            put("data".toByteArray()); putInt(data)
        }.array()
    }
}

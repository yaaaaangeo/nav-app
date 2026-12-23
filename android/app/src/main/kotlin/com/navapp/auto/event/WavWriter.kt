package com.navapp.auto.event

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 녹음을 WAV(16kHz 모노 PCM16)로 남긴다 — 압축하지 않아 어떤 PC·프로그램에서도 바로 열리고,
 * 나중에 PC 에서 다시 글자로 바꿀 때도 그대로 쓸 수 있다. 10초에 약 320KB.
 */
object WavWriter {

    /** PCM16 샘플을 리틀엔디언 바이트로 */
    fun pcmBytes(samples: ShortArray, count: Int = samples.size): ByteArray {
        val b = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) b.putShort(samples[i])
        return b.array()
    }

    fun wav(pcm: ByteArray, sampleRate: Int = VoiceEndDetector.SAMPLE_RATE, channels: Int = 1): ByteArray {
        val byteRate = sampleRate * channels * 2
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray(Charsets.US_ASCII)); h.putInt(36 + pcm.size)
        h.put("WAVE".toByteArray(Charsets.US_ASCII))
        h.put("fmt ".toByteArray(Charsets.US_ASCII)); h.putInt(16)
        h.putShort(1)                       // PCM
        h.putShort(channels.toShort())
        h.putInt(sampleRate)
        h.putInt(byteRate)
        h.putShort((channels * 2).toShort()) // block align
        h.putShort(16)                      // bits per sample
        h.put("data".toByteArray(Charsets.US_ASCII)); h.putInt(pcm.size)
        return ByteArrayOutputStream(44 + pcm.size).apply { write(h.array()); write(pcm) }.toByteArray()
    }

    /** 임시 파일에 쓰고 바꿔 끼운다 (쓰다 꺼져도 반쪽 파일이 남지 않게) */
    fun write(file: File, pcm: ByteArray) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeBytes(wav(pcm))
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }
}

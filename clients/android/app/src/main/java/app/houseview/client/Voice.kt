package app.houseview.client

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.media.MediaRecorder
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream

class Voice {
    @Volatile private var finish = false
    private var player: MediaPlayer? = null
    @Volatile private var cancelled = false

    fun finishTurn() { finish = true }
    fun end() {
        cancelled = true
        player?.release()
        player = null
    }

    // The UI obtains RECORD_AUDIO before entering the foreground recording loop.
    @SuppressLint("MissingPermission")
    suspend fun capture():ByteArray = withContext(Dispatchers.IO) {
        finish = false
        val mono = AudioFormat.CHANNEL_IN_MONO
        val pcm = AudioFormat.ENCODING_PCM_16BIT
        val rate = 16000
        val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,rate,mono,pcm,
            maxOf(12800,AudioRecord.getMinBufferSize(rate,mono,pcm)))
        val output = ByteArrayOutputStream()
        try {
            check(!cancelled && mic.state == AudioRecord.STATE_INITIALIZED)
            mic.startRecording()
            val block = ShortArray(1600)
            var gap = 0
            var heard = 0
            while(!cancelled && !finish && output.size()<752000) {
                ensureActive()
                val n = mic.read(block,0,block.size)
                check(n>0)
                var sum = 0.0
                for(i in 0 until n) {
                    val v = block[i].toInt()
                    sum += v.toDouble()*v
                    output.write(v and 255)
                    output.write((v shr 8) and 255)
                }
                if(sum/n > 360.0*360) { heard+=n;gap=0 } else gap+=n
                if(heard>=3200 && gap>=17600 || heard<3200 && output.size()>224000) break
            }
            check(!cancelled && heard >= 3200)
            output.toByteArray()
        } finally {
            if(mic.recordingState==AudioRecord.RECORDSTATE_RECORDING) runCatching {mic.stop()}
            mic.release()
        }
    }

    suspend fun play(audio:ByteArray) {
        check(!cancelled)
        val sound = MediaPlayer()
        player = sound
        try {
            sound.setDataSource(object:MediaDataSource() {
                override fun close() {}
                override fun getSize() = audio.size.toLong()
                override fun readAt(position:Long,buffer:ByteArray,offset:Int,size:Int):Int {
                    if(position<0 || position>=audio.size)return -1
                    val count = minOf(size,audio.size-position.toInt())
                    audio.copyInto(buffer,offset,position.toInt(),position.toInt()+count)
                    return count
                }
            })
            val prepared = CompletableDeferred<Unit>()
            val complete = CompletableDeferred<Unit>()
            sound.setOnPreparedListener { prepared.complete(Unit) }
            sound.setOnCompletionListener {complete.complete(Unit)}
            sound.setOnErrorListener { _,_,_ -> prepared.cancel(); complete.cancel(); true }
            sound.prepareAsync()
            withTimeout(5000) {prepared.await()}
            check(!cancelled)
            sound.start()
            withTimeout(60000) { complete.await() }
        } finally {if(player === sound) {sound.release();player=null}}
    }
}

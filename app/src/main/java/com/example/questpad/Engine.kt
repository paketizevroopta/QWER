package com.example.questpad

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.media.*
import android.os.IBinder
import android.os.ParcelFileDescriptor
import rikka.shizuku.Shizuku
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList

object Engine {
    const val RATE = 48000
    private const val N = 480 // 10 мс

    class Sound(val file: File, val name: String, val pcm: ShortArray)
    class Voice(val pcm: ShortArray, val loop: Boolean) { var pos = 0; @Volatile var done = false }

    val sounds = CopyOnWriteArrayList<Sound>()
    private val voices = CopyOnWriteArrayList<Voice>()
    @Volatile var micGain = 1f
    @Volatile var soundGain = 1f
    @Volatile var micMuted = false
    @Volatile var monitor = false
    @Volatile var loopMode = false
    @Volatile var voiceRec = false
    @Volatile var lastStatus = "Остановлено"
    var onStatus: ((String) -> Unit)? = null
    var onSounds: (() -> Unit)? = null

    private lateinit var app: Context
    private var svc: IInjectService? = null
    private var args: Shizuku.UserServiceArgs? = null
    @Volatile private var running = false
    private var out: OutputStream? = null

    fun say(t: String) { lastStatus = t; onStatus?.invoke(t) }

    fun init(c: Context) {
        if (!::app.isInitialized) {
            app = c
            voiceRec = c.getSharedPreferences("pad", Context.MODE_PRIVATE).getBoolean("vr", false)
            reload()
        }
    }

    fun setVoiceRec(v: Boolean) {
        voiceRec = v
        app.getSharedPreferences("pad", Context.MODE_PRIVATE).edit().putBoolean("vr", v).apply()
    }

    val isActive: Boolean get() = running || svc != null

    fun dir(): File = (app.getExternalFilesDir("sounds") ?: File(app.filesDir, "sounds")).apply { mkdirs() }

    fun reload() = Thread {
        sounds.clear()
        dir().listFiles()?.sortedBy { it.name }?.forEach { f ->
            try { sounds.add(Sound(f, f.nameWithoutExtension, Decoder.decode(f))) }
            catch (e: Throwable) { say("Не удалось декодировать ${f.name}: $e") }
        }
        onSounds?.invoke()
    }.start()

    fun delete(s: Sound) { s.file.delete(); sounds.remove(s); onSounds?.invoke() }
    fun play(s: Sound) { voices.add(Voice(s.pcm, loopMode)) }
    fun stopAllSounds() { voices.clear() }

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(n: ComponentName?, b: IBinder?) {
            svc = IInjectService.Stub.asInterface(b)
            Thread { begin() }.start()
        }
        override fun onServiceDisconnected(n: ComponentName?) { svc = null; running = false; say("Сервис Shizuku отключился") }
    }

    @Synchronized fun start() {
        if (running || svc != null) return
        say("Подключаюсь к Shizuku…")
        val a = Shizuku.UserServiceArgs(ComponentName(app.packageName, InjectService::class.java.name))
            .processNameSuffix("inject").daemon(false).version(1)
        args = a
        Shizuku.bindUserService(a, conn)
    }

    @Synchronized fun stop() {
        running = false
        try { svc?.stop() } catch (_: Throwable) {}
        try { args?.let { Shizuku.unbindUserService(it, conn, true) } } catch (_: Throwable) {}
        svc = null; args = null
        say("Остановлено")
    }

    private fun begin() {
        var rec: AudioRecord? = null
        var mon: AudioTrack? = null
        try {
            val pipe = ParcelFileDescriptor.createPipe()
            val err = svc!!.start(pipe[0], RATE, voiceRec, android.os.Process.myUid())
            pipe[0].close()
            if (err.isNotEmpty()) { pipe[1].close(); say("Ошибка инъекции: $err"); return }
            out = ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])
            running = true
            say("Работает: звуки идут в микрофон")

            rec = try {
                AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, N * 2 * 8).also {
                    check(it.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord не инициализирован" }
                    it.startRecording()
                }
            } catch (e: Throwable) { say("Работает без живого микрофона: $e"); null }

            mon = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(N * 2 * 16).build().also { it.play() }

            val mic = ShortArray(N); val snd = IntArray(N)
            val monBuf = ShortArray(N); val bytes = ByteArray(N * 2)
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            while (running) {
                if (rec != null) {
                    var got = 0
                    while (got < N && running) { val r = rec.read(mic, got, N - got); if (r <= 0) break; got += r }
                    if (got < N) java.util.Arrays.fill(mic, got, N, 0)
                } else { java.util.Arrays.fill(mic, 0.toShort()); Thread.sleep(10) }

                java.util.Arrays.fill(snd, 0)
                for (v in voices) {
                    for (i in 0 until N) {
                        if (v.pos >= v.pcm.size) { if (v.loop && v.pcm.isNotEmpty()) v.pos = 0 else { v.done = true; break } }
                        snd[i] += v.pcm[v.pos++]
                    }
                }
                voices.removeIf { it.done }

                val mg = if (micMuted) 0f else micGain
                val sg = soundGain
                bb.clear()
                for (i in 0 until N) {
                    val s = snd[i] * sg
                    bb.putShort((mic[i] * mg + s).toInt().coerceIn(-32768, 32767).toShort())
                    monBuf[i] = s.toInt().coerceIn(-32768, 32767).toShort()
                }
                out!!.write(bytes)
                if (monitor) mon.write(monBuf, 0, N, AudioTrack.WRITE_NON_BLOCKING)
            }
        } catch (t: Throwable) {
            say("Ошибка: $t")
        } finally {
            running = false
            try { rec?.stop(); rec?.release() } catch (_: Throwable) {}
            try { mon?.stop(); mon?.release() } catch (_: Throwable) {}
            try { out?.close() } catch (_: Throwable) {}
        }
    }
}

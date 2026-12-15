package com.example.questpad

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.HandlerThread
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Log
import org.lsposed.hiddenapibypass.HiddenApiBypass
import kotlin.system.exitProcess

/**
 * Работает в shell-процессе (uid 2000) через Shizuku.
 * Создаёт динамическую AudioPolicy (MODIFY_AUDIO_ROUTING есть у shell) с recorder-mix:
 * все приложения, пишущие с микрофона (кроме нас, preset VOICE_RECOGNITION), получают
 * звук из AudioTrack, который мы наполняем из pipe.
 */
class InjectService : IInjectService.Stub() {
    private val tag = "QuestPad"
    @Volatile private var run = false
    private var thread: Thread? = null
    private var track: AudioTrack? = null
    private var policy: Any? = null
    private var am: AudioManager? = null
    private var ht: HandlerThread? = null

    override fun destroy() { stop(); exitProcess(0) }

    override fun start(pipe: ParcelFileDescriptor, sampleRate: Int, withVoiceRecognition: Boolean, excludeUid: Int): String = try {
        doStart(pipe, sampleRate, withVoiceRecognition, excludeUid); ""
    } catch (t: Throwable) {
        Log.e(tag, "start failed", t)
        stop()
        (t.cause ?: t).toString()
    }

    override fun stop() {
        run = false
        thread?.interrupt(); thread = null
        try { track?.stop(); track?.release() } catch (_: Throwable) {}
        track = null
        try {
            val p = policy; val m = am
            if (p != null && m != null) {
                val pc = Class.forName("android.media.audiopolicy.AudioPolicy")
                m.javaClass.getMethod("unregisterAudioPolicyAsync", pc).invoke(m, p)
            }
        } catch (_: Throwable) {}
        policy = null
        ht?.quitSafely(); ht = null
    }

    private fun systemContext(): Context {
        try { Looper.prepareMainLooper() } catch (_: Throwable) {}
        val at = Class.forName("android.app.ActivityThread")
        val th = at.getMethod("systemMain").invoke(null)
        return at.getMethod("getSystemContext").invoke(th) as Context
    }

    private fun doStart(pipe: ParcelFileDescriptor, rate: Int, withVr: Boolean, excludeUid: Int) {
        stop()
        HiddenApiBypass.addHiddenApiExemptions("")
        val ctx = systemContext()

        // --- правило: матчим capture preset'ы микрофона (6 = VOICE_RECOGNITION только если включено в настройках)
        val ruleCls = Class.forName("android.media.audiopolicy.AudioMixingRule")
        val ruleBCls = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
        val ruleB = ruleBCls.getConstructor().newInstance()
        val addMixRule = ruleBCls.getMethod("addMixRule", Int::class.javaPrimitiveType, Any::class.java)
        val ruleCapPreset = ruleCls.getField("RULE_MATCH_ATTRIBUTE_CAPTURE_PRESET").getInt(null)
        val attrB = AudioAttributes.Builder::class.java.getMethod("setCapturePreset", Int::class.javaPrimitiveType)
        // DEFAULT, MIC, CAMCORDER, VOICE_COMM, UNPROCESSED, VOICE_PERF (+ VOICE_RECOGNITION=6 по настройке)
        val presets = if (withVr) intArrayOf(0, 1, 5, 6, 7, 9, 10) else intArrayOf(0, 1, 5, 7, 9, 10)
        for (preset in presets) {
            val attrs = attrB.invoke(AudioAttributes.Builder(), preset) as AudioAttributes.Builder
            addMixRule.invoke(ruleB, ruleCapPreset, attrs.build())
        }
        if (withVr) {
            // иначе наш собственный AudioRecord (VOICE_RECOGNITION) зациклится на инъекции
            val excl = ruleCls.getField("RULE_EXCLUDE_UID").getInt(null)
            addMixRule.invoke(ruleB, excl, excludeUid)
        }
        val rule = ruleBCls.getMethod("build").invoke(ruleB)

        // --- mix
        val fmt = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(rate)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val mixCls = Class.forName("android.media.audiopolicy.AudioMix")
        val mixBCls = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
        val mixB = mixBCls.getConstructor(ruleCls).newInstance(rule)
        mixBCls.getMethod("setFormat", AudioFormat::class.java).invoke(mixB, fmt)
        mixBCls.getMethod("setRouteFlags", Int::class.javaPrimitiveType).invoke(mixB, 2) // ROUTE_FLAG_LOOP_BACK
        val mix = mixBCls.getMethod("build").invoke(mixB)

        // --- policy
        val polCls = Class.forName("android.media.audiopolicy.AudioPolicy")
        val polBCls = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")
        val polB = polBCls.getConstructor(Context::class.java).newInstance(ctx)
        val h = HandlerThread("questpad-policy").also { it.start() }; ht = h
        polBCls.getMethod("setLooper", Looper::class.java).invoke(polB, h.looper)
        polBCls.getMethod("addMix", mixCls).invoke(polB, mix)
        val pol = polBCls.getMethod("build").invoke(polB)
        val manager = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val res = AudioManager::class.java.getMethod("registerAudioPolicy", polCls).invoke(manager, pol) as Int
        check(res == 0) { "registerAudioPolicy вернул $res" }
        policy = pol; am = manager

        val t = polCls.getMethod("createAudioTrackSource", mixCls).invoke(pol, mix) as AudioTrack
        t.play(); track = t

        run = true
        thread = Thread {
            val inp = ParcelFileDescriptor.AutoCloseInputStream(pipe)
            val buf = ByteArray(960)
            try {
                while (run) {
                    var n = 0
                    while (n < buf.size) {
                        val r = inp.read(buf, n, buf.size - n)
                        if (r < 0) { run = false; break }
                        n += r
                    }
                    if (n > 0) t.write(buf, 0, n)
                }
            } catch (_: Throwable) {} finally { try { inp.close() } catch (_: Throwable) {} }
        }.also { it.isDaemon = true; it.start() }
    }
}

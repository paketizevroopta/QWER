package com.example.questpad

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.*
import rikka.shizuku.Shizuku
import java.io.File

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var grid: GridLayout

    private val permListener = Shizuku.OnRequestPermissionResultListener { _, r ->
        if (r == PackageManager.PERMISSION_GRANTED) startPad() else Engine.say("Shizuku: доступ не выдан")
    }

    private fun btn(t: String, f: () -> Unit) = Button(this).apply { text = t; setOnClickListener { f() } }

    private fun slider(label: String, onChange: (Float) -> Unit): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(TextView(context).apply { text = label; minWidth = 260 })
        addView(SeekBar(context).apply {
            max = 200; progress = 100
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { onChange(p / 100f) }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Engine.init(applicationContext)
        Shizuku.addRequestPermissionResultListener(permListener)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 40, 40, 40) }
        status = TextView(this).apply { text = Engine.lastStatus; textSize = 16f }
        val row = LinearLayout(this).apply {
            addView(btn("Старт") { startPad() })
            addView(btn("Стоп") { stopService(Intent(this@MainActivity, PadService::class.java)); Engine.stop() })
            addView(btn("Стоп звуки") { Engine.stopAllSounds() })
            addView(btn("+ Звук") { pick() })
        }
        val sw = LinearLayout(this).apply {
            addView(CheckBox(context).apply { text = "Мут мик"; setOnCheckedChangeListener { _, c -> Engine.micMuted = c } })
            addView(CheckBox(context).apply { text = "Слышать себя"; setOnCheckedChangeListener { _, c -> Engine.monitor = c } })
            addView(CheckBox(context).apply { text = "Луп"; setOnCheckedChangeListener { _, c -> Engine.loopMode = c } })
        }
        val settings = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(CheckBox(context).apply {
                text = "Звуки пэда также в VOICE_RECOGNITION"
                isChecked = Engine.voiceRec
                setOnCheckedChangeListener { _, c ->
                    Engine.setVoiceRec(c)
                    if (Engine.isActive) { // политика строится при старте — перезапускаем
                        Engine.stop()
                        Handler(Looper.getMainLooper()).postDelayed({ Engine.start() }, 800)
                    }
                }
            })
            addView(TextView(context).apply {
                text = "Выкл: микрофон и звуки идут в игру через MIC/VOICE_COMMUNICATION и др., VOICE_RECOGNITION не затрагивается. Вкл: добавляется и он."
                textSize = 12f
            })
        }
        grid = GridLayout(this).apply { columnCount = 4 }
        root.addView(status); root.addView(row); root.addView(sw); root.addView(settings)
        root.addView(slider("Мик") { Engine.micGain = it })
        root.addView(slider("Звуки") { Engine.soundGain = it })
        root.addView(ScrollView(this).apply { addView(grid) }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(root)

        Engine.onStatus = { t -> runOnUiThread { status.text = t } }
        Engine.onSounds = { runOnUiThread { refresh() } }
        refresh()
    }

    private fun refresh() {
        grid.removeAllViews()
        for (s in Engine.sounds) grid.addView(Button(this).apply {
            text = s.name
            setOnClickListener { Engine.play(s) }
            setOnLongClickListener {
                AlertDialog.Builder(this@MainActivity).setTitle("Удалить «${s.name}»?")
                    .setPositiveButton("Да") { _, _ -> Engine.delete(s) }.setNegativeButton("Нет", null).show()
                true
            }
        })
    }

    private fun startPad() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1); return
        }
        if (!Shizuku.pingBinder()) { Engine.say("Shizuku не запущен. Запусти его (Wireless ADB) и повтори."); return }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) { Shizuku.requestPermission(2); return }
        startForegroundService(Intent(this, PadService::class.java))
    }

    override fun onRequestPermissionsResult(c: Int, p: Array<out String>, r: IntArray) {
        if (r.firstOrNull() == PackageManager.PERMISSION_GRANTED) startPad()
    }

    private fun pick() = startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        type = "audio/*"; addCategory(Intent.CATEGORY_OPENABLE); putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
    }, 3)

    override fun onActivityResult(req: Int, res: Int, d: Intent?) {
        if (req != 3 || res != RESULT_OK || d == null) return
        val uris = buildList {
            d.data?.let { add(it) }
            d.clipData?.let { for (i in 0 until it.itemCount) add(it.getItemAt(i).uri) }
        }
        for (u in uris) try {
            val name = contentResolver.query(u, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
            } ?: "sound_${System.currentTimeMillis()}"
            contentResolver.openInputStream(u)!!.use { i -> File(Engine.dir(), name).outputStream().use { o -> i.copyTo(o) } }
        } catch (e: Throwable) { Engine.say("Импорт не удался: $e") }
        Engine.reload()
    }

    override fun onDestroy() { Shizuku.removeRequestPermissionResultListener(permListener); super.onDestroy() }
}

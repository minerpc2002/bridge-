import pathlib
def sub(f, a, b):
    p = pathlib.Path(f); s = p.read_text(); assert s.count(a) == 1, (f, a); p.write_text(s.replace(a, b))
k = "app/src/main/java/dev/originbridge/BridgePlaybackService.kt"
sub(k, "import android.app.Service\n", "import android.app.Service\nimport android.media.browse.MediaBrowser\nimport android.service.media.MediaBrowserService\n")
sub(k, "class BridgePlaybackService : Service() {", "class BridgePlaybackService : MediaBrowserService() {")
sub(k, '        startInForeground(idleNotification("Ожидание источника"))', '        sessionToken = session!!.sessionToken\n        startInForeground(idleNotification("Ожидание источника"))')
sub(k, "    override fun onBind(intent: Intent?): IBinder? = null\n", """    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot? =
        if (clientPackageName == packageName || clientPackageName.startsWith("com.vivo.")) BrowserRoot("root", null) else null

    override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaBrowser.MediaItem>>) {
        result.sendResult(mutableListOf())
    }
""")
sub(k, "import android.os.IBinder\n", "import android.os.Bundle\n")
sub(k, "        if (Build.VERSION.SDK_INT >= 29) {\n", "        try {\n        if (Build.VERSION.SDK_INT >= 29) {\n")
sub(k, "            startForeground(NOTIF_ID, notification)\n        }\n", '            startForeground(NOTIF_ID, notification)\n        }\n        } catch (e: IllegalStateException) {\n            Log.w(TAG, "startForeground failed", e)\n        }\n')
sub("app/src/main/AndroidManifest.xml", '''            android:exported="false"
            android:foregroundServiceType="mediaPlayback" />''', '''            android:exported="true"
            android:foregroundServiceType="mediaPlayback">
            <intent-filter>
                <action android:name="android.media.browse.MediaBrowserService" />
                <action android:name="com.vivo.musicwidgetmix.support.service" />
            </intent-filter>
        </service>''')
sub("app/build.gradle.kts", '        create("debugId") {', '''        create("spotify") {
            dimension = "islandId"
            applicationId = "com.spotify.music"
            resValue("string", "flavor_label", "com.spotify.music")
            resValue("string", "app_name", "Origin Bridge S")
        }
        create("debugId") {''')

# v2: задержка перед снятием островка и журнал событий
j = "app/src/main/java/dev/originbridge/"
pathlib.Path(j + "EventLog.kt").write_text('''package dev.originbridge

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object EventLog {
    private fun sp(c: Context) = c.getSharedPreferences("log", Context.MODE_PRIVATE)
    fun read(c: Context): String = sp(c).getString("lines", "") ?: ""
    fun add(c: Context, text: String) {
        val line = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()) + " " + text
        val all = (listOf(line) + read(c).lines()).filter { it.isNotEmpty() }.take(25)
        sp(c).edit().putString("lines", all.joinToString("\\n")).commit()
    }
}
''')
sub(j + "OriginBridgeApp.kt", "        super.onCreate()\n", """        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            EventLog.add(this, "СБОЙ: " + error.toString().take(300))
            previous?.uncaughtException(thread, error)
        }
""")
sub(k, "    private var sourceCb: MediaController.Callback? = null\n", """    private var sourceCb: MediaController.Callback? = null
    private val handler = Handler(Looper.getMainLooper())
    private var lastState: Int? = null
    private val release = Runnable {
        EventLog.add(this, "островок снят: 5 секунд нет музыки")
        detachSource()
        session?.isActive = false
        startInForeground(idleNotification("Нет активной музыки"))
    }
""")
sub(k, "import android.os.Bundle\n", "import android.os.Bundle\nimport android.os.Handler\nimport android.os.Looper\n")
sub(k, "        prefs = Prefs(this)\n", '        prefs = Prefs(this)\n        EventLog.add(this, "служба запущена")\n')
sub(k, "    override fun onDestroy() {\n", '    override fun onDestroy() {\n        EventLog.add(this, "служба остановлена")\n        handler.removeCallbacks(release)\n')
sub(k, "            pkg != self &&\n", '            pkg != self && !pkg.startsWith("com.vivo.") &&\n')
sub(k, """        if (best == null) {
            detachSource()
            session?.isActive = false
            startInForeground(idleNotification("Нет активной музыки"))
            return
        }
""", """        handler.removeCallbacks(release)
        if (best == null) {
            EventLog.add(this, "источник пропал, сессии: " + controllers.joinToString { it.packageName })
            handler.postDelayed(release, 5000)
            return
        }
""")
sub(k, '        Log.i(TAG, "Bridging ${best.packageName}")\n', '        EventLog.add(this, "подключён " + best.packageName)\n')
sub(k, "        val ps = src.playbackState\n", """        val ps = src.playbackState
        if (ps?.state != lastState) {
            lastState = ps?.state
            EventLog.add(this, "состояние плеера: " + lastState)
        }
""")
sub(k, '        if (clientPackageName == packageName || clientPackageName.startsWith("com.vivo.")) BrowserRoot("root", null) else null\n', """        if (clientPackageName == packageName || clientPackageName.startsWith("com.vivo.")) {
            EventLog.add(this, "подключился " + clientPackageName)
            BrowserRoot("root", null)
        } else null
""")
sub(j + "Prefs.kt", 'sp.getBoolean("accept_any", true)', 'sp.getBoolean("accept_any", false)')
m = pathlib.Path(j + "MainActivity.kt"); s = m.read_text()
a = s.index("        binding.statusHint.text = buildString {"); b = s.index("        binding.btnListener.text = if (listenerOn)")
m.write_text(s[:a] + '        binding.statusHint.text = "Версия 2. Журнал:\\n" + EventLog.read(this)\n' + s[b:])

# v3: переписанная служба моста
import shutil, os
shutil.copy(os.path.join(os.path.dirname(os.path.abspath(__file__)), "overlay", "BridgePlaybackService.kt"), k)
sub(j + "MainActivity.kt", "Версия 2.", "Версия 3.")
sub(j + "MainActivity.kt", "Версия 3.", "Версия 4 (Spotify).")
sub(j + "MainActivity.kt", "Версия 4 (Spotify).", "Версия 5.")
sub("app/src/main/AndroidManifest.xml", '    <uses-permission android:name="android.permission.WAKE_LOCK" />', '    <uses-permission android:name="android.permission.WAKE_LOCK" />\n    <uses-permission android:name="android.permission.INTERNET" />')
sub(j + "MainActivity.kt", "Версия 5.", "Версия 6.")

# v7: новый дизайн
shutil.copytree(os.path.join(os.path.dirname(os.path.abspath(__file__)), "overlay", "res"), "app/src/main/res", dirs_exist_ok=True)
sub(j + "MainActivity.kt", "Версия 6.", "Версия 7.")

# v8: переход в плеер и исправления стабильности
here = os.path.dirname(os.path.abspath(__file__))
for name in ("OpenPlayerActivity.kt", "BootReceiver.kt"):
    shutil.copy(os.path.join(here, "overlay", name), j + name)
sub("app/src/main/AndroidManifest.xml", '        <activity\n            android:name=".MainActivity"', '''        <activity
            android:name=".OpenPlayerActivity"
            android:exported="true"
            android:excludeFromRecents="true"
            android:theme="@android:style/Theme.NoDisplay">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.INFO" />
            </intent-filter>
        </activity>

        <activity
            android:name=".MainActivity"''')
sub(j + "Prefs.kt", "    var extraPackages: Set<String>", '''    var lastSource: String?
        get() = sp.getString("last_source", null)
        set(value) { sp.edit().putString("last_source", value).apply() }

    var extraPackages: Set<String>''')
sub(j + "SessionListenerService.kt", "        super.onListenerDisconnected()\n", "        super.onListenerDisconnected()\n        requestRebind(ComponentName(this, SessionListenerService::class.java))\n")
sub(j + "MainActivity.kt", "        super.onCreate(savedInstanceState)\n", '''        super.onCreate(savedInstanceState)
        // Запасной путь: если островок открыл главный экран, уходим в плеер
        val caller = referrer?.host
        if (savedInstanceState == null && caller != null &&
            (caller.startsWith("com.vivo.") || caller == "com.android.systemui")) {
            Prefs(this).lastSource?.let { packageManager.getLaunchIntentForPackage(it) }?.let {
                EventLog.add(this, "переход в плеер из " + caller)
                startActivity(it)
                finish()
            }
        }
''')
sub(j + "MainActivity.kt", "Версия 7.", "Версия 8.")

# v9: Osiris и скрытие островка, пока плеер открыт
shutil.copy(os.path.join(here, "overlay", "Osiris.kt"), j + "Osiris.kt")
sub("app/src/main/AndroidManifest.xml", '    <uses-permission android:name="android.permission.INTERNET" />', '    <uses-permission android:name="android.permission.INTERNET" />\n    <uses-permission android:name="android.permission.PACKAGE_USAGE_STATS" />')
sub(j + "OriginBridgeApp.kt", '            EventLog.add(this, "СБОЙ: "', '            Osiris.count(this, "crashes")\n            EventLog.add(this, "СБОЙ: "')
sub(j + "SessionListenerService.kt", "        super.onListenerConnected()\n", "        super.onListenerConnected()\n        Osiris.listenerConnected = true\n")
sub(j + "SessionListenerService.kt", "        super.onListenerDisconnected()\n", "        super.onListenerDisconnected()\n        Osiris.listenerConnected = false\n")
sub(j + "MainActivity.kt", "        binding.btnSources.setOnClickListener", '''        binding.btnUsage.setOnClickListener {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        binding.btnCheck.setOnClickListener {
            Osiris.heal(this)
            BridgePlaybackService.refresh(this)
            refreshStatus()
        }
        binding.btnSources.setOnClickListener''')
sub(j + "MainActivity.kt", '        binding.statusHint.text = "Версия 8.', '        binding.osirisReport.text = Osiris.report(this)\n        binding.statusHint.text = "Версия 9.')
sub(j + "MainActivity.kt", "Версия 9.", "Версия 10.")

# Постоянный ключ подписи, чтобы обновления ставились поверх
with open("app/build.gradle.kts", "a") as f:
    f.write('\nandroid { signingConfigs { getByName("debug") { storeFile = file(System.getenv("HOME") + "/ks/debug.keystore") } } }\n')

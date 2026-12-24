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

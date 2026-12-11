package com.newoether.agora.developer

import android.content.res.AssetManager
import java.io.File

internal object ProjectAndroidStarter {
    fun validateId(id: String) {
        require(id.length <= 160 && id.matches(Regex("[a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*)+"))) { "Invalid Android application ID" }
    }

    fun populate(root: File, id: String, assets: AssetManager) {
        validateId(id)
        fun text(path: String, content: String) {
            File(root, path).apply { parentFile.mkdirs(); writeText(content.trimIndent() + "\n") }
        }
        for (path in listOf("gradlew", "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties")) {
            val file = File(root, path)
            file.parentFile.mkdirs()
            assets.open("developer-wrapper/$path").use { input -> file.outputStream().use { input.copyTo(it) } }
        }
        text(".gitignore", ".gradle/\n**/build/\nlocal.properties\n*.jks\n*.keystore")
        text("settings.gradle", """
            pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
            dependencyResolutionManagement { repositories { google(); mavenCentral() } }
            rootProject.name = 'AndroidApp'
            include ':app'
        """)
        text("app/build.gradle", """
            plugins { id 'com.android.application' version '9.2.1' }
            android {
                namespace 'org.agora.starter'
                compileSdk 36
                defaultConfig {
                    applicationId '$id'
                    minSdk 26
                    targetSdk 36
                    versionCode 1
                    versionName '1.0'
                }
            }
        """)
        text("app/src/main/AndroidManifest.xml", """
            <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                <application android:label="@string/app_name" android:theme="@android:style/Theme.Material.NoActionBar">
                    <activity android:name="org.agora.starter.MainActivity" android:exported="true">
                        <intent-filter>
                            <action android:name="android.intent.action.MAIN"/>
                            <category android:name="android.intent.category.LAUNCHER"/>
                        </intent-filter>
                    </activity>
                </application>
            </manifest>
        """)
        text("app/src/main/res/values/strings.xml", """<resources><string name="app_name">$id</string></resources>""")
        text("app/src/main/java/org/agora/starter/MainActivity.java", """
            package org.agora.starter;

            import android.app.Activity;
            import android.os.Bundle;
            import android.view.Gravity;
            import android.widget.TextView;

            public final class MainActivity extends Activity {
                @Override public void onCreate(Bundle state) {
                    super.onCreate(state);
                    TextView title = new TextView(this);
                    title.setGravity(Gravity.CENTER);
                    title.setText(R.string.app_name);
                    setContentView(title);
                }
            }
        """)
    }
}

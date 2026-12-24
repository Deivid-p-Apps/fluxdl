// Kotlin compilado pelo AGP 9 (built-in Kotlin): sem o plugin kotlin-android.
// Declarar o plugin do Compose na raiz alinha a versão do KGP (2.5.0).
buildscript {
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.5.0")
    }
}

plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
    // Screenshot tests JVM (Robolectric Native Graphics), sem emulador.
    id("io.github.takahirom.roborazzi") version "1.82.0" apply false
}

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("io.github.takahirom.roborazzi")
}

// Assinatura de release SÓ por variáveis de ambiente (no CI, vindas dos
// secrets do GitHub Actions — ver .github/workflows/build-apk.yml e
// docs/fdroid/README.md). Nenhuma chave/senha mora no repositório.
// - Nenhuma variável presente: release sai UNSIGNED (app-release-unsigned.apk)
//   e o CI declara isso no log e no artefato. É também o formato que o
//   F-Droid espera construir (ele assina, ou confere a assinatura do dono
//   num build reprodutível).
// - Algumas presentes e outras não: erro de configuração nomeando o que
//   falta (nunca o valor), para não gerar unsigned achando que assinou.
val releaseSigningEnv = listOf(
    "FLUXDL_KEYSTORE_FILE",
    "FLUXDL_KEYSTORE_PASSWORD",
    "FLUXDL_KEY_ALIAS",
    "FLUXDL_KEY_PASSWORD"
)
val releaseSigningValues = releaseSigningEnv.associateWith {
    // providers.environmentVariable (não System.getenv): o daemon do
    // Gradle pode ter subido numa invocação anterior sem estas
    // variáveis, e getenv leria o ambiente velho do daemon.
    providers.environmentVariable(it).orNull?.takeIf(String::isNotBlank)
}
val missingSigningEnv = releaseSigningValues.filterValues { it == null }.keys
val hasReleaseSigning = missingSigningEnv.isEmpty()
if (!hasReleaseSigning && missingSigningEnv.size < releaseSigningEnv.size) {
    throw GradleException(
        "Assinatura de release incompleta: faltam as variáveis " +
            missingSigningEnv.joinToString(", ") +
            " (defina todas ou nenhuma; valores nunca são impressos)."
    )
}

android {
    namespace = "com.deividpapps.fluxdl"
    // O Compose BOM 2026.11.01 (ui/material3) exige compileSdk 37.1.
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        applicationId = "com.deividpapps.fluxdl"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        ndk {
            abiFilters.addAll(listOf("arm64-v8a", "armeabi-v7a", "x86_64"))
        }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseSigningValues.getValue("FLUXDL_KEYSTORE_FILE")!!)
                storePassword = releaseSigningValues.getValue("FLUXDL_KEYSTORE_PASSWORD")
                keyAlias = releaseSigningValues.getValue("FLUXDL_KEY_ALIAS")
                keyPassword = releaseSigningValues.getValue("FLUXDL_KEY_PASSWORD")
                // Esquemas de assinatura: padrões do AGP (v2+ para
                // minSdk 24); nada de v1 forçado sem necessidade.
            }
        }
    }

    buildTypes {
        release {
            // R8/minify DESLIGADO de propósito nesta preparação de release:
            // o app depende de reflexão pelo nome `getMsg` nas exceções do
            // UniFFI (data/ErrorText.kt, data/TorrentModels.kt), do runtime
            // JNA (estrutura/campos por reflexão). As keep rules em proguard-rules.pro já cobrem esses
            // pontos, mas nenhuma build minificada foi testada num aparelho
            // real — ligar sem esse teste arrisca quebrar erro humano e
            // ponte nativa em silêncio. Justificativa e critério para ligar:
            // docs/fdroid/README.md. Release sem minify continua sendo
            // release (não-depurável, sem debuggable); só é maior.
            isMinifyEnabled = false
            isShrinkResources = false
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests {
            // Robolectric/Roborazzi precisam dos recursos Android reais
            // (strings/tema) para renderizar igual ao aparelho.
            isIncludeAndroidResources = true
            all {
                // Flags exigidas pelo Robolectric em JDK 17+.
                it.jvmArgs(
                    "--add-opens=java.base/java.lang=ALL-UNNAMED",
                    "--add-opens=java.base/java.util=ALL-UNNAMED",
                    "--add-opens=java.base/java.io=ALL-UNNAMED",
                    "--add-opens=java.base/java.net=ALL-UNNAMED",
                    "--add-opens=java.base/java.security=ALL-UNNAMED",
                    "--add-opens=java.desktop/java.awt.font=ALL-UNNAMED",
                    "--add-opens=java.desktop/sun.awt=ALL-UNNAMED",
                    "--add-opens=java.desktop/sun.java2d=ALL-UNNAMED",
                    "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED",
                    "--add-opens=java.base/sun.security.action=ALL-UNNAMED",
                    "--add-opens=java.base/sun.util.calendar=ALL-UNNAMED"
                )
                // Screenshot tests rodam nas tarefas dedicadas do
                // Roborazzi (record/verify), não no testDebugUnitTest
                // comum: sem golden gravado eles não podem reprovar a
                // suíte pura, e com golden quem reprova é o verify.
                if (it.name == "testDebugUnitTest") it.exclude("**/*ScreenshotTest.class")
            }
        }
    }

    packaging {
        resources.excludes.addAll(
            listOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/versions/**",
                "/META-INF/*.SF",
                "/META-INF/*.DSA",
                "/META-INF/*.RSA"
            )
        )
    }

    // Os bindings Kotlin do UniFFI são gerados pelo CI em src/main/java
    // (a partir da .so Rust) antes do Gradle — ver build-apk.yml.
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.11.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.core:core-splashscreen:1.2.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")

    // Runtime do código gerado pelo UniFFI (JNI nas três ABIs).
    implementation("net.java.dev.jna:jna:5.19.1@aar")

    testImplementation("junit:junit:4.13.2")

    // Screenshot tests (só teste; nada disso entra no APK).
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.82.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.82.0")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

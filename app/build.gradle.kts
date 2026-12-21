import java.text.SimpleDateFormat
import java.util.Date

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.kiosco.p1s"
    compileSdk = 34

    // Serial unico de compilacion: fecha-hora de cada build. Asi cada APK
    // generado queda identificado de forma unica (se muestra en Ajustes).
    val buildSerial = SimpleDateFormat("yyyyMMdd-HHmmss").format(Date())

    defaultConfig {
        applicationId = "com.kiosco.p1s"
        minSdk = 26            // Android 8.0 — cubre moviles antiguos y el Oppo A78
        targetSdk = 34
        // La CI pasa la versión calculada (-PversionCodeOverride / -PversionNameOverride).
        // En local se usan los valores por defecto de abajo.
        versionCode = (project.findProperty("versionCodeOverride") as String?)?.toInt() ?: 3
        versionName = (project.findProperty("versionNameOverride") as String?) ?: "0.2.1"
        buildConfigField("String", "BUILD_SERIAL", "\"$buildSerial\"")
        // Repositorio desde el que la app busca actualizaciones (Releases de GitHub).
        buildConfigField("String", "UPDATE_OWNER", "\"${project.findProperty("UPDATE_OWNER") ?: "pardo84"}\"")
        buildConfigField("String", "UPDATE_REPO", "\"${project.findProperty("UPDATE_REPO") ?: "p1s-kiosk"}\"")
    }

    // Firma de release con clave ESTABLE (necesaria para que la auto-actualización
    // instale encima). Se toma de variables de entorno (CI) o de gradle.properties.
    // Si no hay clave, la release se firma con la debug (solo para pruebas locales).
    signingConfigs {
        create("release") {
            // Toma un valor de entorno o de gradle.properties, tratando "" como ausente.
            fun cfg(name: String): String? =
                System.getenv(name)?.takeIf { it.isNotBlank() }
                    ?: (project.findProperty(name) as String?)?.takeIf { it.isNotBlank() }
            val storePath = cfg("KEYSTORE_FILE")
            if (storePath != null && file(storePath).exists()) {
                // Como en "Bajo y piano": basta UNA contraseña. El alias por defecto es
                // "kiosco" y, si no se da KEY_PASSWORD, se usa la del almacén.
                val ksPass = cfg("KEYSTORE_PASSWORD")
                storeFile = file(storePath)
                storePassword = ksPass
                keyAlias = cfg("KEY_ALIAS") ?: "kiosco"
                keyPassword = cfg("KEY_PASSWORD") ?: ksPass
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            val rel = signingConfigs.getByName("release")
            signingConfig = if (rel.storeFile != null) rel else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
    packaging {
        resources.excludes += "META-INF/INDEX.LIST"
        resources.excludes += "META-INF/io.netty.versions.properties"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // MQTT (control de la impresora en modo LAN/Developer)
    implementation("org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5")

    // FTPS (subir ficheros .3mf/.gcode.3mf a la impresora)
    implementation("commons-net:commons-net:3.11.1")

    // JSON
    implementation("org.json:json:20240303")

    // CameraX (para usar la camara frontal del movil: deteccion de presencia / camara externa)
    implementation("androidx.camera:camera-core:1.3.4")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")

    // ML Kit on-device (sin internet): OCR de la pantalla de la P1S + lectura de QR.
    // Se usa para auto-configurar IP / nº de serie / código de acceso con la camara.
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
}

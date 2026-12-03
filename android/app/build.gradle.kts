import java.security.KeyStore
import java.security.MessageDigest
import java.util.HexFormat

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val signingDirectory = providers.gradleProperty("hanghaiSigningDir")
    .orElse(providers.environmentVariable("HANGHAI_SIGNING_DIR"))
    .orNull?.let { file(it) } ?: gradle.gradleUserHomeDir.resolve("hanghai-bike/signing")
val signingStore = signingDirectory.resolve("hanghai-bike.p12")
val passwordFile = signingDirectory.resolve("password.txt")
val signingPassword = passwordFile.takeIf { it.isFile }?.readText()?.trimEnd('\r', '\n')
val signingAlias = "hanghai-bike"
val trustedCertificate = "f9aaf8588b97a4932e5278cc37f29f1d7d000bd9a71adcbdd5f6f355854bea1e"

val verifyHanghaiSigner = tasks.register("verifyHanghaiSigner") {
    doLast {
        check(signingStore.isFile && !signingPassword.isNullOrEmpty()) {
            "请将杭海骑行的已有签名备份 hanghai-bike.p12 和 password.txt 放入 $signingDirectory"
        }
        val store = KeyStore.getInstance("PKCS12")
        signingStore.inputStream().use { store.load(it, signingPassword.toCharArray()) }
        check(store.isKeyEntry(signingAlias)) { "签名备份缺少杭海骑行私钥" }
        val digest = MessageDigest.getInstance("SHA-256").digest(store.getCertificate(signingAlias).encoded)
        check(HexFormat.of().formatHex(digest) == trustedCertificate) {
            "签名证书与已安装的 v0.2.0 / v0.3.0 不匹配，已停止打包"
        }
    }
}


android {
    namespace = "cn.hanghai.bike"
    compileSdk = 36

    val distributionSigner = signingConfigs.create("hanghai") {
        storeFile = signingStore
        storeType = "PKCS12"
        storePassword = signingPassword
        keyAlias = signingAlias
        keyPassword = signingPassword
    }
    buildTypes {
        getByName("debug") { signingConfig = distributionSigner }
        getByName("release") {
            signingConfig = distributionSigner
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    androidResources { ignoreAssetsPattern = "!.svn:!.git:!.ds_store:!*.scc:.*:<dir>_*:!CVS:!thumbs.db:!picasa.ini:!*~:stations.json" }

    defaultConfig {
        applicationId = "cn.hanghai.bike"
        minSdk = 26
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        versionCode = 25
        versionName = "0.5.19"
    }

    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.10.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    // Already supplied at runtime by Compose UI tests. Expose the emulator idling policy to the test rule.
    androidTestCompileOnly("androidx.test.espresso:espresso-core:3.5.0")
    implementation(platform("androidx.compose:compose-bom:2025.10.00"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    implementation("androidx.compose.ui:ui")
}


// Also gate packaging when AGP considers a missing-password configuration unsigned.
tasks.matching {
    it.name.startsWith("validateSigning") ||
        it.name in setOf("packageDebug", "packageRelease", "signDebugBundle", "signReleaseBundle")
}.configureEach { dependsOn(verifyHanghaiSigner) }

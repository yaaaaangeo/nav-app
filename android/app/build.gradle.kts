import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    // AGP 9 는 Kotlin 을 내장한다 — org.jetbrains.kotlin.android 를 붙이면 오류가 난다.
}

android {
    namespace = "com.navapp.auto"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.navapp.auto"
        minSdk = 26
        targetSdk = 36          // Google Play: 2026-08-31 부터 신규·업데이트 앱은 API 36 이상
        versionCode = 6
        versionName = "4.2.0"   // 4.2.0 — 📍 운전자 이벤트(시각·위치 + 음성 → 글자, 엑셀 '이벤트' 시트) · 화면 두 번 탭
                                // 4.1.0 — 주행기록 엑셀 새 이름(NavApp.namedTripLog · save 의 tripLog 표시)

        // 브이월드(국토교통부 공간정보 오픈플랫폼) 배경지도 인증키 — 저장소에 올리지 않는다.
        // android/local.properties 에 vworld.key=<키> 를 적는다. 없으면 차량 화면은 도로선 그림으로 돌아간다.
        val local = Properties().apply {
            rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
        }
        buildConfigField("String", "VWORLD_KEY", "\"${local.getProperty("vworld.key", "")}\"")
        // 주행기록 엑셀을 올릴 구글 계정 (휴대폰에 이 계정이 추가돼 있어야 한다). android/local.properties 의 drive.account
        buildConfigField("String", "DRIVE_ACCOUNT", "\"${local.getProperty("drive.account", "")}\"")
    }

    buildFeatures {
        buildConfig = true
        viewBinding = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    debugImplementation("com.kakaomobility.knsdk:knsdk_ui:1.12.7")
    debugImplementation("androidx.constraintlayout:constraintlayout:2.2.1")
    debugImplementation("androidx.appcompat:appcompat:1.7.1")
    implementation(libs.car.app)
    implementation(libs.car.app.projected)   // Android Auto 전용 기능
    implementation(libs.maplibre)            // 차량 화면 배경지도 (브이월드 타일)
    implementation(libs.play.auth)           // 구글 드라이브 업로드 권한

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}

/*
 * routes.json · hd_roads.json · gnss_zones.json · index.html 전달
 * ── 저장소 루트의 파일들을 빌드할 때 APK assets 로 복사한다. 앱은 실행 중에 저장소를 읽지 않는다.
 *    (index.html 은 디버그 빌드가 배포 전 웹앱을 보여 줄 때 쓴다)
 *    파일이 바뀌면 다시 빌드·설치해야 반영된다 (또는 휴대폰 앱의 "routes.json 가져오기").
 */
abstract class CopyRouteData : DefaultTask() {
    @get:InputFiles
    abstract val sourceFiles: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        out.mkdirs()
        sourceFiles.files.forEach { f ->
            require(f.isFile) { "${f.path} 가 없습니다 — 저장소 루트에서 빌드하세요" }
            f.copyTo(File(out, f.name), overwrite = true)
        }
    }
}

val copyRouteData = tasks.register<CopyRouteData>("copyRouteData") {
    sourceFiles.from(
        rootProject.file("../routes.json"), rootProject.file("../hd_roads.json"),
        // 디버그 빌드가 배포 전 웹앱을 시험할 때 쓰는 저장소의 웹앱 파일 (WebActivity 의 '앱에 넣은 웹앱' 모드)
        rootProject.file("../index.html"), rootProject.file("../gnss_zones.json"),
        // 📍 이벤트 단어 목록 — 음성 인식 힌트 (EventWords)
        rootProject.file("../event_words.json"),
    )
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(copyRouteData, CopyRouteData::outputDir)
    }
}

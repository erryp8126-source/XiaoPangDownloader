plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}
android {
    namespace = "com.yunx.app"
    compileSdk = 36
    defaultConfig {
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
    }
    sourceSets.named("test") {
        java.srcDir(rootProject.file("link-parser/src/snapshots/yunx"))
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    implementation(project(":link-parser"))
    testImplementation("junit:junit:4.13.2")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation(yunxLibs.okhttp)
    implementation(yunxLibs.material)   // 原 yunxLibs.material.color.utilities -> 改为官方 Material 主库（含 color.utilities 包）

    // Gopeed 内置下载引擎：gomobile 生成的 Java 桥接类（com/gopeed/libgopeed + go，合计 12 KB），
    // 只为编译期拿到 Libgopeed / InvokeResultListener 等类型定义；真正的引擎
    // libgojni.so（56 MB）不进仓库、不进 APK，由设置页导入 AAR 后运行时解出并 System.load。
    // 来源：libgopeed-arm64-v8a.aar 内的 classes.jar（原样拷贝，未做任何修改）。
    implementation(files("libs/gopeed-classes.jar"))

    implementation(yunxLibs.room.runtime)
    implementation(yunxLibs.room.ktx)          // 提供协程扩展，如 Flow、suspend
    ksp(yunxLibs.room.compiler)

    // GitHub README 的 GFM 渲染（表格/嵌套列表/代码高亮/折叠/图片）
    implementation(yunxLibs.markdownRenderer)

    // 在线预览/播放：ExoPlayer（可带请求头、支持 HLS）+ 官方 PlayerView
    implementation(yunxLibs.androidx.media3.exoplayer)
    implementation(yunxLibs.androidx.media3.ui)
    implementation(yunxLibs.androidx.media3.hls)
    // 图片加载（封面/图集；网络走 OkHttp，可逐请求带 Referer/Cookie）
    implementation(yunxLibs.androidx.coil.compose)
    implementation(yunxLibs.androidx.coil.network.okhttp)
    implementation(yunxLibs.androidx.core.ktx)
    implementation(yunxLibs.androidx.webkit)   // 登录 WebView 关闭 X-Requested-With（见 DiagnosticWebViewClient.suppressRequestedWithHeader）
    implementation(yunxLibs.androidx.lifecycle.runtime.ktx)
    implementation(yunxLibs.androidx.activity.compose)
    implementation(platform(yunxLibs.androidx.compose.bom))
    implementation(yunxLibs.androidx.ui)
    implementation(yunxLibs.androidx.ui.graphics)
    implementation(yunxLibs.androidx.ui.tooling.preview)
    implementation(yunxLibs.androidx.material3)
    // 设置页目录选择器仪器测试：runner / JUnit 集成；Compose 测试库版本对齐现有 BOM

}

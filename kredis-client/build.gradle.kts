@file:OptIn(org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi::class)

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.vanniktech.maven.publish)
    alias(libs.plugins.kotlin.multiplatform)
}

/*
 * kredis-client — соединение и команды поверх kredis-core.
 *
 * Транспорт — ktor-network: сырой TCP во всех таргетах, TLS в подавляющем
 * большинстве. ВАЖНО и намеренно: движок здесь ОДИН и он входит в
 * зависимости модуля. Это не HTTP-библиотека, где движок выбирает
 * потребитель, — тут альтернатив нет, а ktor-network не тянет платформенных
 * конфликтов (нет okhttp/cio/artefacts движков Ktor).
 *
 * TLS-ограничение: ktor-network-tls на не-JVM даёт только `serverName`.
 * Кастомный X.509 trust (self-signed кластеры, mTLS) реализуем позже
 * отдельным модулем на своём движке — см. README, раздел TLS.
 */
kotlin {
    applyDefaultHierarchyTemplate {
        common {
            group("jvmShared") {
                withJvm()
                withAndroidTarget()
            }
        }
    }

    jvm {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }

    androidTarget {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
        publishLibraryVariants("release", "debug")
    }

    linuxX64()
    linuxArm64()
    mingwX64()
    macosX64()
    macosArm64()
    iosX64()
    iosArm64()
    iosSimulatorArm64()
    tvosX64()
    tvosArm64()
    tvosSimulatorArm64()
    watchosX64()
    watchosArm32()
    watchosArm64()
    watchosSimulatorArm64()
    watchosDeviceArm64()
    androidNativeArm32()
    androidNativeArm64()
    androidNativeX86()
    androidNativeX64()

    sourceSets {
        commonMain.dependencies {
            api(project(":kredis-core"))
            api(libs.ktor.network)
            api(libs.ktor.network.tls)
            api(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }
        jvmTest.dependencies {
            implementation(libs.junit.jupiter)
            implementation(libs.testcontainers.junit)
        }
    }
}

android {
    namespace = "pw.binom.db.kredis.client"
    compileSdk = 35
    defaultConfig { minSdk = 24 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

/*
 * Настройка тестовой задачи — ЗДЕСЬ, а не в корневом build.gradle.kts.
 *
 * `tasks.withType<Test>()` в корне не видит задачи подпроектов: блок молча
 * ничего не настраивал (проверено логгером — ни одной строки), из-за чего
 * `-Dkredis.integration=true` не доезжало до форка и интеграционные тесты
 * оставались SKIPPED при «зелёном» прогоне.
 *
 * useJUnitPlatform() НЕ включать: `kotlin.test.Test` типизируется в JUnit4
 * (kotlin-test-junit), движка Vintage в classpath нет — kotlin-тесты станут
 * невидимыми.
 */
tasks.withType<Test>().configureEach {
    testLogging {
        events("started", "passed", "failed", "skipped")
        showStandardStreams = true
    }
    listOf("kredis.integration", "kredis.host", "kredis.port", "kredis.valkey.port").forEach { name ->
        providers.systemProperty(name).orNull?.let { value -> systemProperty(name, value) }
    }
}

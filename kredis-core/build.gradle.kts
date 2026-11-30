@file:OptIn(org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi::class)

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.vanniktech.maven.publish)
    alias(libs.plugins.kotlin.multiplatform)
}

/*
 * kredis-core — только кодек и контракты.
 *
 * Здесь НЕТ сети, нет ktor-network, нет kotlinx-io: парсер RESP — это работа
 * с ByteArray и смещением. Такой модуль тестируется без сервера, а
 * потребитель, которому нужен лишь разбор потока (прокси, рекордер, тестовая
 * заглушка сервера), не тянет транспорт.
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

    /* AAR: без androidTarget jvm-вариант имеет атрибут standard-jvm, и AGP
     * его не берёт — Android-потребитель получит «Could not find». */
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
            /* atomicfu — единственный способ держать lock-free состояние
             * переносимо: kotlin.concurrent.Synchronized есть только на JVM. */
            api(libs.kotlinx.atomicfu)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

android {
    namespace = "pw.binom.db.kredis"
    compileSdk = 35
    defaultConfig { minSdk = 24 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

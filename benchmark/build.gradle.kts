@file:OptIn(org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi::class)

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.allopen)
    alias(libs.plugins.kotlinx.benchmark)
}

/*
 * Модуль бенчмарков. НЕ ПУБЛИКУЕТСЯ — намеренно.
 *
 * Почему не публикуется: он тянет JMH, Jedis и тестовые контейнеры, то есть
 * зависимости, которых у потребителя быть не должно. Плагин публикации здесь
 * не применяется вовсе, поэтому ни `publish`, ни POM для него не появятся —
 * это не «забыли выключить», это конструкция.
 */
kotlin {
    jvm {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }

    /*
     * Только linuxX64: kotlinx-benchmark исполняет нативные бенчмарки
     * ИСКЛЮЧИТЕЛЬНО на host-таргете. Остальные нативные цели здесь не нужны —
     * они бы только удлиняли сборку, ничего не измеряя.
     */
    linuxX64()

    sourceSets {
        commonMain.dependencies {
            implementation(project(":kredis-core"))
            implementation(project(":kredis-client"))
            implementation(libs.kotlinx.benchmark.runtime)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        jvmMain.dependencies {
            /* Эталон сравнения: Jedis — самый распространённый JVM-клиент Redis. */
            implementation(libs.jedis)
        }
    }
}

/*
 * allopen обязателен: JMH генерирует подклассы и требует открытые классы и
 * методы состояния. Без него `@State`-класс закрыт и JVM-бенчмарк не
 * собирается (ошибка «class is final»).
 */
allOpen {
    annotation("org.openjdk.jmh.annotations.State")
}

benchmark {
    targets {
        register("jvm")
        register("linuxX64")
    }
    configurations {
        named("main") {
            /*
             * Размер прогона. Значения намеренно скромные: бенчмарк должен
             * укладываться в минуты, иначе его не станут запускать. Для
             * серьёзных замеров — `-Pbenchmark.iterations` и т.п. через
             * аргументы JMH, не правкой файла.
             */
            warmups = 5
            iterations = 10
            iterationTime = 1
            iterationTimeUnit = "s"
            mode = "avgt"
            outputTimeUnit = "us"
        }
    }
}

apply(from = "benchmark-server.gradle.kts")

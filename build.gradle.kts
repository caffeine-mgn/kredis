plugins {
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kn.clang) apply false
    alias(libs.plugins.vanniktech.maven.publish) apply false
    alias(libs.plugins.dokka) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlinx.benchmark) apply false
    alias(libs.plugins.kotlin.allopen) apply false
}

group = "pw.binom.db"

/*
 * Версия: -Pversion=<тег> из CI, иначе SNAPSHOT.
 *
 * Gradle подставляет literal "unspecified", а не null, поэтому проверяем
 * явно: иначе fallback никогда не сработает и SNAPSHOT уедет в релиз.
 */
val propVersion = findProperty("version") as String?
val envVersion = System.getenv("GITHUB_REF_NAME")?.removePrefix("v")
version = when {
    !propVersion.isNullOrBlank() && propVersion != "unspecified" -> propVersion
    !envVersion.isNullOrBlank() && envVersion != "unspecified" -> envVersion
    else -> "0.1.0-SNAPSHOT"
}

subprojects {
    group = rootProject.group
    version = rootProject.version
}

/*
 * Публикация в Maven Central — одна конфигурация на все модули.
 *
 * Конфигурация живёт в корне, а не в apply-скрипте, потому что apply-скрипт
 * компилируется отдельно и не видит типы плагинов из buildscript модулей
 * (`Unresolved reference 'vanniktech'`). Проверено на duckdb-kmp.
 *
 * ## Почему withPlugin + afterEvaluate
 *
 * `withPlugin` срабатывает в момент применения плагина — раньше, чем проект
 * получает окончательное имя. При жадном чтении `name` все модули уезжают
 * под artifactId="publish" и перетирают друг друга. Поэтому координаты
 * читаются в afterEvaluate.
 */
val moduleDescriptions = mapOf(
    "kredis-core" to "Redis/Valkey RESP2 RESP3 codec for Kotlin Multiplatform: parser and serializer, no transport",
    "kredis-client" to "Redis/Valkey client for Kotlin Multiplatform: ktor-network transport, commands, pool",
)

subprojects {
    pluginManager.withPlugin("com.vanniktech.maven.publish") {
        apply(plugin = "org.jetbrains.dokka")

        afterEvaluate {
            val finalName = name
            val finalVersion = version.toString()
            val finalDescription = moduleDescriptions[finalName] ?: "Redis client for Kotlin Multiplatform"

            configure<com.vanniktech.maven.publish.MavenPublishBaseExtension> {
                /* centralRelease: портал сам публикует staging. Без флага
                 * артефакты висят в staging и ждут ручного close+release. */
                publishToMavenCentral(automaticRelease = true)

                /* skipSigning=true нужен локально: без GPG-ключа
                 * publishToMavenLocal падает на подписи. В CI подпись
                 * обязательна и не отключается. */
                if (providers.gradleProperty("skipSigning").orNull != "true") {
                    signAllPublications()
                }

                coordinates(
                    groupId = "pw.binom.db",
                    artifactId = finalName,
                    version = finalVersion,
                )

                pom {
                    name.set(finalName)
                    description.set(finalDescription)
                    url.set("https://github.com/caffeine-mgn/kredis")
                    licenses {
                        license {
                            name.set("The Apache License, Version 2.0")
                            url.set("http://www.apache.org/licenses/LICENSE-2.0.txt")
                        }
                    }
                    developers {
                        developer {
                            id.set("subochev")
                            name.set("Anton Subochev")
                            email.set("caffeine.mgn@gmail.com")
                        }
                    }
                    scm {
                        connection.set("scm:git:git://github.com/caffeine-mgn/kredis.git")
                        developerConnection.set("scm:git:ssh://git@github.com/caffeine-mgn/kredis.git")
                        url.set("https://github.com/caffeine-mgn/kredis")
                    }
                }
            }
        }

        /* Подпись через системный gpg — режим CI, как у ksqlite/duckdb:
         * ключ импортирован в keyring, Gradle зовёт бинарь `gpg`, имя ключа
         * и пароль приходят свойствами. */
        if (providers.gradleProperty("signingUseGpg").orNull == "true") {
            pluginManager.withPlugin("signing") {
                extensions.configure<org.gradle.plugins.signing.SigningExtension>("signing") {
                    useGpgCmd()
                }
            }
        }
    }
}

/*
 * Apple-публикации только на macOS-хосте.
 *
 * K/N объявляет Apple-таргеты везде, но собирает их только на маке. На Linux
 * `publishToMavenLocal` пытается сгенерировать metadata для macosArm64 и
 * падает FileNotFoundException на отсутствующем klib: задача публикации есть,
 * артефакта нет. Поэтому задачи Apple-публикаций гасятся по хосту.
 *
 * ⚠️ Это НЕ дыра, а норма: релиз идёт с macOS-раннера, где условие ложно и
 * публикуется всё. Проверено на Linux-хосте: `publishToMavenLocal` даёт
 * BUILD SUCCESSFUL и кладёт jvm/android/linux/mingw — Apple-артефактов нет,
 * и это ожидаемо. Чтобы не выглядело тихой потерей, задача не просто
 * выключается, а пишет строку в лог.
 */
val hostIsMac = org.jetbrains.kotlin.konan.target.HostManager.host.family ==
    org.jetbrains.kotlin.konan.target.Family.OSX

val applePublicationNames = listOf(
    "MacosX64", "MacosArm64",
    "IosX64", "IosArm64", "IosSimulatorArm64",
    "TvosX64", "TvosArm64", "TvosSimulatorArm64",
    "WatchosX64", "WatchosArm32", "WatchosArm64",
    "WatchosSimulatorArm64", "WatchosDeviceArm64",
)

subprojects {
    if (!hostIsMac) {
        tasks.matching { task ->
            val n = task.name
            n.startsWith("publish") &&
                applePublicationNames.any { n.contains(it) } &&
                (n.endsWith("PublicationToMavenLocal") || n.endsWith("PublicationToMavenRepository"))
        }.configureEach {
            enabled = false
            logger.lifecycle(
                "[kredis] $path: Apple-таргет пропущен на не-Mac хосте — " +
                    "релиз с macOS-раннера публикует его сам.",
            )
        }
    }
}

/*
 * ВНИМАНИЕ: `tasks.withType<Test>()` в КОРНЕ не видит задачи подпроектов.
 * Проверено: логгер в блоке не печатался вообще — блок молча ничего не
 * настраивал, и системные свойства в форк тестов не попадали. Настройка
 * тестовой задачи — в `kredis-client/build.gradle.kts`.
 */

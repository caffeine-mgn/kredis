# Публикация kredis в Maven Central

Схема — как у `ksqlite`/`duckdb-kmp` этого же пользователя: **одна macOS-джоба**
на всё, потому что Apple-таргеты (macosX64/macosArm64, ios/tvos/watchos) K/N
собирает только на macOS. Оттуда же кросс-собираются linux/mingw/android.

В kredis **нет C/C++ кода**, поэтому в отличие от ksqlite не нужны ни
kn-clang, ни JNI-заголовки для кросс-сборки, ни проверки содержимого jar.

## Что должно быть в репозитории ДО релиза

1. `README.md` и `README.ru.md` с разделом подключения (есть).
2. `LICENSE` (есть).
3. Секреты репозитория:
   `GPG_PRIVATE_KEY`, `GPG_PASSWORD`, `GPG_KEY_ID`, `CENTRAL_USENAME`,
   `CENTRAL_PASSWORD`.

Проверка секретов:

```bash
curl -s -H "Authorization: Bearer <token>" \
  https://api.github.com/repos/caffeine-mgn/kredis/actions/secrets | grep '"name"'
```

## Workflow

```yaml
name: Release to Maven Central

on:
  push:
    tags:
      - '[0-9]+.[0-9]+.[0-9]+*'
  workflow_dispatch:

jobs:
  publish:
    runs-on: macos-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with:
          java-version: 21
          distribution: temurin
      - uses: gradle/actions/setup-gradle@v4

      # Подпись: gpg + ключ из секрета.
      - name: Import GPG key
        env:
          GPG_KEY: ${{ secrets.GPG_PRIVATE_KEY }}
          GPG_PASSPHRASE: ${{ secrets.GPG_PASSWORD }}
        run: |
          set -euo pipefail
          command -v gpg >/dev/null 2>&1 || brew install gnupg
          mkdir -p ~/.gnupg && chmod 700 ~/.gnupg
          echo "allow-loopback-pinentry" >> ~/.gnupg/gpg-agent.conf
          echo "pinentry-mode loopback" >> ~/.gnupg/gpg.conf
          gpgconf --reload gpg-agent
          printf '%b' "$GPG_KEY" | gpg --batch --yes --pinentry-mode loopback \
            --passphrase "$GPG_PASSPHRASE" --import
          gpg --list-secret-keys --with-colons | grep -q '^sec' && echo "key imported"

      # Тесты, которые физически исполняются на маке.
      - name: Tests (host-runnable)
        run: ./gradlew jvmTest macosArm64Test --stacktrace

      # Компиляция остальных нативных таргетов: их нельзя исполнить на маке,
      # но они обязаны собираться, иначе релиз уедет без них.
      - name: Compile cross targets
        run: |
          ./gradlew \
            :compileKotlinLinuxX64 :compileKotlinLinuxArm64 \
            :compileKotlinMingwX64 \
            :compileKotlinAndroidNativeArm64 :compileKotlinAndroidNativeX64 \
            --stacktrace

      - name: Publish all targets
        env:
          GPG_KEY_ID: ${{ secrets.GPG_KEY_ID }}
          GPG_PASSWORD: ${{ secrets.GPG_PASSWORD }}
        run: |
          ./gradlew publishToMavenCentral \
            -Pversion=${{ github.ref_name }} \
            -PsigningUseGpg=true \
            -Psigning.gnupg.keyName="$GPG_KEY_ID" \
            -Psigning.gnupg.passphrase="$GPG_PASSWORD" \
            -PmavenCentralUsername=${{ secrets.CENTRAL_USENAME }} \
            -PmavenCentralPassword=${{ secrets.CENTRAL_PASSWORD }}
```

## Питфоллы, уже проверенные на соседних репозиториях

| Грабли | Что делать |
|---|---|
| `macosX64Test` не запускать | Rosetta под вопросом; только `compileTestKotlinMacosX64` |
| `linuxX64Test`/`mingwX64Test` на маке | бинарник линкуется, не исполняется — только `compileKotlin*` |
| `-Pversion` перебивается `gradle.properties` | читать `-Pversion` ПЕРВЫМ (сделано в корневом скрипте) |
| `version = "unspecified"` = не пусто | проверять явно, иначе SNAPSHOT уедет в релиз (сделано) |
| `useJUnitPlatform()` при `kotlin.test` | kotlin-тесты станут невидимыми (движка Vintage нет); не включать |
| `tasks.withType<Test>()` в корне | не видит задачи подпроектов — настройка в модуле |
| Apple-артефактов нет в локальной публикации | это норма: на Linux Apple-задачи гасятся, релиз с мак-раннера публикует их сам |

## Ручная проверка Apple-таргетов

Apple собирается **только на маке**. Пока не пришёл релиз, проверка — руками
на `mac.xx`:

```bash
ssh mac.xx   # мак-mini пользователя, KMP-хост
cd ~/WORK/kredis && ./gradlew \
  :kredis-core:macosArm64Test :kredis-client:macosArm64Test \
  :compileKotlinMacosX64 :compileKotlinIosArm64 :compileKotlinIosSimulatorArm64
```

На Linux-хосте Apple-таргеты проходят только `compileKotlin*` (кросс-линковка
klib), исполнять их там нельзя.


## Интеграционные тесты: Testcontainers из JVM-цели

Тесты лежат в `jvmTest`, но проверяют **`commonMain`** — общий код, который
компилируется и в нативные таргеты. JVM здесь исполнитель: другого способа
запустить `commonMain` на Linux нет (кроме `linuxX64Test`, где нет
Testcontainers).

Сервер поднимается **самим тестом**, внешний `podman-compose` не нужен:

- `RedisContainers.redis` — `redis:7-alpine`, проверяется версия 7.4.12
- `RedisContainers.valkey` — `valkey/valkey:8-alpine`, версия 8.1.12
- порт динамический (`getMappedPort`), конфликта с локальным Redis нет
- один контейнер на весь прогон (`object` + `by lazy`)
- остановка — Ryuk (shutdown hook), НЕ `@AfterAll`

Требуется docker-совместимый сокет. На podman:

```bash
systemctl enable --now podman.socket
export DOCKER_HOST=unix:///run/podman/podman.sock
curl -s --unix-socket /run/podman/podman.sock http://d/version   # проверка
```

## Локальная проверка перед тегом

```bash
# Всё, что исполняется на Linux-хосте:
./gradlew :kredis-core:jvmTest :kredis-core:linuxX64Test \
          :kredis-client:jvmTest --rerun-tasks

# Интеграция: контейнеры поднимутся сами.
./gradlew :kredis-client:jvmTest -Dkredis.integration=true --rerun-tasks

# Публикация в mavenLocal без подписи (проверка координат и POM):
./gradlew publishToMavenLocal -PskipSigning=true
ls ~/.m2/repository/pw/binom/db/kredis-core/
```

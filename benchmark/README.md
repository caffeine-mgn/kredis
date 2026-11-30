# kredis: бенчмарки

Модуль `:benchmark` — **не публикуется**. Плагин публикации к нему не
применяется, поэтому ни `publish`-задач, ни POM у него нет. Проверка:

```bash
./gradlew :benchmark:tasks --all | grep -c '^publish'   # 0
```

## Что сравнивается

| Что | Платформа | Зачем |
|---|---|---|
| kredis, кодек RESP | jvm | разбор/сериализация без сети — «чистая» работа библиотеки |
| kredis, кодек RESP | linuxX64 | цена той же работы на нативной памяти |
| kredis, сеть (SET/GET/PING) | jvm | то, что чувствует потребитель на JVM |
| kredis, сеть (SET/GET/PING) | linuxX64 | то же на нативе |
| **Jedis**, сеть (SET/GET/PING) | jvm | эталон: самый распространённый JVM-клиент |

Почему Jedis, а не Lettuce: сравнение должно быть при одинаковой модели
работы. Jedis — блокирующий «одно соединение, последовательные команды»,
ровно как `RedisConnection`. Lettuce по умолчанию мультиплексирующий
асинхронный — там сравнивались бы архитектуры, а не качество кода.

## Как запускать

Сервер поднимается **из Gradle** (podman/docker, контейнер `kredis-bench`,
порт 6390) и убирается после прогона — даже если замер упал.

```bash
./gradlew :benchmark:jvmBenchmark        # JVM: kredis + Jedis
./gradlew :benchmark:linuxX64Benchmark   # натив: kredis
./gradlew :benchmark:benchmarkUp         # только поднять сервер (отладка)
./gradlew :benchmark:benchmarkDown       # только убрать
python3 benchmark/summary.py             # свести последние отчёты в таблицу
```

Нативные бенчмарки исполняются **только на host-таргете**: на Linux это
`linuxX64`. Остальные нативные цели в модуле не объявлены — они бы только
удлиняли сборку.

## Адрес сервера: почему через файл

`benchmarkUp` пишет `build/benchmark-server.txt` (`host:port`), а обе
реализации `BenchmarkEnv` (JVM и натив) читают его.

Это не костыль, а результат замеров:

- **JMH-форк не наследует `-D`** родительской JVM: `System.setProperty` в
  `doFirst` не работает, Jedis падал на 6379 при сервере на 6390.
- **`NativeBenchmarkExec` не принимает окружение из Gradle**: ни
  `doFirst { environment(...) }`, ни `withType<Exec>`, ни приведение к
  `ProcessForkOptions` — задача запускает kexe своим способом, и натив шёл
  на дефолтный порт.

Файл читают оба, независимо от внутренностей плагина. Ручной запуск
бинарника тоже работает: `BENCHMARK_PORT_FILE` или `BENCHMARK_HOST`/`PORT`.

## Результаты (30.11.2026, Redis 7.4.12, 8 CPU)

```
benchmark                              platform     avgt us/op    ±
JedisNetworkBenchmark.get              jvm              19.825  0.331
JedisNetworkBenchmark.ping             jvm              19.642  0.312
JedisNetworkBenchmark.set              jvm              20.117  0.457
KredisNetworkBenchmark.get             jvm              36.964  1.674
KredisNetworkBenchmark.get             linuxX64         40.179  0.600
KredisNetworkBenchmark.ping            jvm              36.880  1.477
KredisNetworkBenchmark.ping            linuxX64         39.300  0.935
KredisNetworkBenchmark.set             jvm              37.490  1.417
KredisNetworkBenchmark.set             linuxX64         40.227  0.564
RespCodecBenchmark.decodeArrayOfBulk   jvm               4.676  0.089
RespCodecBenchmark.decodeArrayOfBulk   linuxX64         13.935  0.818
RespCodecBenchmark.decodeInChunks      jvm               4.650  0.097
RespCodecBenchmark.decodeInChunks      linuxX64         12.857  0.180
RespCodecBenchmark.encodeArrayValue    jvm               3.390  0.059
RespCodecBenchmark.encodeArrayValue    linuxX64          6.745  0.038
RespCodecBenchmark.encodeSetCommand    jvm               0.076  0.002
RespCodecBenchmark.encodeSetCommand    linuxX64          0.305  0.004
```

### Что эти числа говорят (и чего не говорят)

- **Кодек на нативе в 2-3 раза медленнее JVM.** Ожидаемо: JIT и встроенные
  intrinsics против AOT-кода. Это цена натива, а не дефект парсера.
- **`decodeInChunks` ≈ `decodeArrayOfBulk`** на обеих платформах — значит
  инкрементальный разбор и компакция буфера сделаны линейно. Если бы
  компакция была квадратичной, разрыв был бы кратным.
- **Сеть: kredis ≈ 37 мкс против Jedis ≈ 20 мкс на JVM.** Замер честный
  (одно соединение, одни команды), и он показывает реальный разрыв: у
  kredis на каждый запрос — корутинный `execute`, `Mutex`, запись через
  `ByteWriteChannel` и чтение через канал. Jedis пишет прямо в
  `SocketOutputStream`.
- **Разрыв в сети почти не зависит от платформы** (37 на JVM, 40 на нативе),
  потому что там доминирует round-trip, а не код. Это и есть аргумент, зачем
  мерить кодек отдельно: в сетевом замере собственная работа библиотеки
  почти не видна.
- **Чего числа не показывают:** пропускную способность при конкурентной
  нагрузке (нужен пул соединений и отдельный профиль), поведение на больших
  значениях, стоимость TLS. Это следующие замеры, не эти.

## Питфоллы, проверенные на практике

| Грабли | Что делать |
|---|---|
| `@State`-класс закрыт | применить `allopen` к `org.openjdk.jmh.annotations.State`, иначе JMH не соберётся |
| `System.getProperty` в `commonMain` | нет такого символа; `expect/actual` + чтение файла/`getenv` на нативе |
| `-D` из Gradle не доходит до JMH-форка | адрес передавать файлом |
| окружение не доходит до `NativeBenchmarkExec` | то же: файлом |
| `0.6.0-rc2` на нативе | segfault на пустом прогоне; на 0.5.0 стабильно |
| контейнер остался после падения | `finalizedBy(benchmarkDown)` |

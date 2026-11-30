pluginManagement {
    repositories {
        mavenLocal()
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        /*
         * mavenLocal НЕ участвует в резолве (правило duckdb-kmp): иначе
         * проверка «собирается ли против опубликованной версии» ничего не
         * доказывает — Gradle молча возьмёт артефакт из ~/.m2.
         */
        google()
        mavenCentral()
    }
}

rootProject.name = "kredis"

/*
 * Модули — по потребителю, а не по слоям:
 *
 *  kredis-core           — контракты и кодек RESP2/RESP3. Ни сети, ни
 *                          корутин в публичном API: чистый парсер и
 *                          сериализатор, который тестируется без сервера.
 *  kredis-client         — клиент: соединение, команды, пул. Единственный
 *                          модуль, который тянет ktor-network (транспорт).
 *  kredis-kdatabase      — адаптер к pw.binom.db (Connection/PreparedStatement).
 *                          Появится, когда ядро устоится; пока не включён.
 *
 * Транспорт в kredis-client — ktor-network (сокеты + TLS во всех таргетах),
 * поэтому C/C++ шва здесь нет: он не нужен. kn-clang остаётся в каталоге
 * версий на случай, если позже понадобится свой TLS-движок (см. README).
 */
include(":kredis-core")
include(":kredis-client")

/*
 * benchmark — модуль ИЗМЕРЕНИЙ, не библиотека: не публикуется (плагин
 * публикации не применяется), в каталог библиотек не вписывается.
 * Сравнивает kredis (jvm и linuxX64) с Jedis на одинаковой нагрузке.
 */
include(":benchmark")

Readme сгенериное chatGpt

# CrptApi (Java 11)

Потокобезопасный клиент True API/Честного знака для создания документа **«Ввод в оборот. Производство РФ»** с блокирующим ограничением частоты запросов (rate limiting).

## Возможности

* Java 11+ `HttpClient`
* Скользящее окно rate-limit: `N` запросов на интервал `TimeUnit`
* Обработка `429 Too Many Requests` с `Retry-After`
* Конфигурируемые `baseUri` и путь единого метода создания документов
* Подпись: прикреплённая в JSON (`ATTACHED_JSON`) или отключена (`NONE`)
* Без внешних зависимостей (есть мини-JSON), логирование через `java.util.logging`
* Все сущности — внутренние классы одного файла `CrptApi.java`

## Требования

* JDK 11+
* Доступ к контуру ЧЗ и (опционально) Bearer-токен

## Установка

Скопируйте **CrptApi.java** в свой проект (любую папку исходников) и скомпилируйте вместе с вашим кодом.

```bash
javac CrptApi.java
```

## Быстрый старт

```java
import java.net.URI;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

public class Demo {
    public static void main(String[] args) throws Exception {
        CrptApi api = new CrptApi(
                URI.create("https://ismp.crpt.ru"),                      // baseUri
                "/api/v3/lk/documents/create",                           // путь единого метода
                "<BEARER_TOKEN>",                                        // можно null, если не нужен
                CrptApi.SignatureMode.ATTACHED_JSON,                     // режим подписи
                TimeUnit.MINUTES, 120,                                   // лимит: 120 запросов в минуту
                Duration.ofSeconds(30)                                   // таймаут HTTP
        );

        CrptApi.DocumentRF doc = CrptApi.newRF("7700000000","7700000000","7700000000","RU-12345");
        CrptApi.Product p = new CrptApi.Product();
        p.certificate_document = "CERT";
        p.certificate_document_date = java.time.LocalDate.now();
        p.certificate_document_number = "CERT-001";
        p.owner_inn = "7700000000";
        p.producer_inn = "7700000000";
        p.production_date = java.time.LocalDate.now();
        p.tn_ved_code = "6403511100";
        p.uit_code = "00000012345678ABCDE";
        p.consumer_pack_code = "04601234567890";
        doc.products.add(p);

        HttpResponse<String> resp = api.createDocumentRF(doc, "<BASE64_SIGNATURE>");
        System.out.println(resp.statusCode());
        System.out.println(resp.body());
    }
}
```

Если ваш контур использует другой путь — передайте свой `createPath` в конструктор. При отключении «прикреплённой подписи» используйте `SignatureMode.NONE` и передайте `null` вместо подписи; или расширьте метод под альтернативный способ подписания запроса.

## Rate limiting

* Конструктор принимает `TimeUnit` и `requestLimit`.
  Пример: `TimeUnit.SECONDS, 5` → не более 5 запросов за последние 1 секунду.
* При превышении лимита поток **блокируется** до освобождения слота.
* При `429` клиент учитывает `Retry-After` и повторяет запрос один раз.

Проверить текущую конфигурацию можно через `api.rateLimitInfo()`.

## Конфигурация

* **baseUri**: корневой адрес контура (prod, demo и т.д.)
* **createPath**: путь единого метода (например, `/api/v3/lk/documents/create`)
* **bearerToken**: `Authorization: Bearer …` (может быть `null`)
* **signatureMode**: `ATTACHED_JSON` | `NONE`
* **windowUnit / requestLimit**: параметры лимитера
* **requestTimeout**: таймаут соединения и запроса

## Логирование

Используется `java.util.logging`. По умолчанию пишет уровень `INFO`/`WARNING` о статусах и повторах. Настройте хендлеры и уровень в вашем приложении.

## Расширение

* Добавляйте поля в `DocumentRF`/`Product` под вашу товарную группу.
* Для других типов документов создайте собственные модель/метод по аналогии с `createDocumentRF`.
* Если потребуется иной способ подписи (Крипто-провайдер/заголовки) — добавьте новый `SignatureMode` и логику сборки запроса.

## Обработка ошибок

* Сетевые/таймауты: `IOException` / `InterruptedException`
* HTTP-коды возвращаются вместе с телом: проверяйте `response.statusCode()` и `response.body()`

## Лицензия

Вставьте ваш текст лицензии или оставьте файл в составе вашего проекта.

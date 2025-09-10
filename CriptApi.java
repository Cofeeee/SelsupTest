import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Что-то там написание chatGpt, я не буду читать документацию ради тестового
 * 
 * Потокобезопасный Java 11 клиент True API/ГИС МТ для создания документа «Ввод в оборот. Производство РФ» (LP_INTRODUCE_GOODS)
 * с блокирующим лимитированием запросов (скользящее окно).
 * <p>
 * Особенности:
 * <ul>
 *   <li>Rate limiter: ограничение N запросов на заданный интервал {@link TimeUnit}; при переполнении acquire блокируется до слота.</li>
 *   <li>HTTP: стандартный {@link HttpClient}, обработка 429 с Retry-After, конфигурируемые baseUri и путь единого метода.</li>
 *   <li>Подпись: поддержка прикреплённой подписи (payload field) и задел на будущее отключение прикреплённой подписи.</li>
 *   <li>Расширяемость: единая сериализация JSON, внутренние модели документа, без внешних зависимостей.</li>
 * </ul>
 */
public final class CrptApi {

    public enum SignatureMode { ATTACHED_JSON, NONE }

    private static final Logger LOG = Logger.getLogger(CrptApi.class.getName());

    private static final String DEFAULT_BASE = "https://ismp.crpt.ru";
    private static final String DEFAULT_CREATE_PATH = "/api/v3/lk/documents/create";

    private final URI baseUri;
    private final String createPath;
    private final String bearerToken;
    private final SignatureMode signatureMode;
    private final HttpClient http;
    private final RateLimiter limiter;
    private final Duration requestTimeout;

    /**
     * Базовый конструктор с умолчаниями: PROD-контур, прикреплённая подпись, таймаут 30с.
     */
    public CrptApi(TimeUnit windowUnit, int requestLimit) {
        this(URI.create(DEFAULT_BASE), DEFAULT_CREATE_PATH, null, SignatureMode.ATTACHED_JSON,
             windowUnit, requestLimit, Duration.ofSeconds(30));
    }

    /**
     * Расширенный конструктор.
     * @param baseUri корневой URI API (например, https://ismp.crpt.ru)
     * @param createPath путь единого метода создания документов (например, /api/v3/lk/documents/create)
     * @param bearerToken Bearer-токен или null
     * @param signatureMode режим подписи (прикреплённая в JSON или NONE)
     * @param windowUnit единица интервала окна rate-limit
     * @param requestLimit максимум запросов на окно
     * @param requestTimeout таймаут HTTP-запросов
     */
    public CrptApi(URI baseUri,
                   String createPath,
                   String bearerToken,
                   SignatureMode signatureMode,
                   TimeUnit windowUnit,
                   int requestLimit,
                   Duration requestTimeout) {
        Objects.requireNonNull(baseUri, "baseUri");
        Objects.requireNonNull(createPath, "createPath");
        Objects.requireNonNull(signatureMode, "signatureMode");
        Objects.requireNonNull(windowUnit, "windowUnit");
        Objects.requireNonNull(requestTimeout, "requestTimeout");
        if (requestLimit <= 0) throw new IllegalArgumentException("requestLimit must be > 0");
        this.baseUri = baseUri;
        this.createPath = createPath;
        this.bearerToken = bearerToken;
        this.signatureMode = signatureMode;
        this.http = HttpClient.newBuilder().connectTimeout(requestTimeout).build();
        this.limiter = new RateLimiter(windowUnit, requestLimit);
        this.requestTimeout = requestTimeout;
    }

    /**
     * Создаёт документ «Ввод в оборот. Производство РФ» (LP_INTRODUCE_GOODS) через единый метод.
     * Поддерживает прикреплённую подпись при signatureMode=ATTACHED_JSON.
     * Блокируется согласно ограничителю запросов.
     * @param document тело документа РФ
     * @param signature подпись (например, base64); используется только если signatureMode=ATTACHED_JSON
     * @return ответ сервера
     */
    public HttpResponse<String> createDocumentRF(DocumentRF document, String signature)
            throws IOException, InterruptedException {
        Objects.requireNonNull(document, "document");
        if (signatureMode == SignatureMode.ATTACHED_JSON) {
            Objects.requireNonNull(signature, "signature");
        }
        limiter.acquire();
        String payload = buildCreatePayload(document, signature);
        HttpRequest req = buildPost(createPath, payload);
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() == 429) {
            OptionalLong retryAfter = parseRetryAfterSeconds(resp.headers());
            long backoffMillis = retryAfter.isPresent()
                    ? Math.max(1, TimeUnit.SECONDS.toMillis(retryAfter.getAsLong()))
                    : Math.min(requestTimeout.toMillis(), 1000L);
            LOG.log(Level.WARNING, "429 Too Many Requests; sleeping for ~{0} ms", backoffMillis);
            Thread.sleep(backoffMillis);
            limiter.acquire();
            req = buildPost(createPath, payload);
            resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        }
        LOG.log(Level.INFO, "Create RF doc status={0}", resp.statusCode());
        return resp;
    }

    /**
     * Возвращает текущую конфигурацию ограничителя запросов в человеко-читаемом виде.
     */
    public String rateLimitInfo() {
        return limiter.toString();
    }

    /**
     * Модель «Ввод в оборот. Производство РФ» (LP_INTRODUCE_GOODS), упрощённый общий атрибутный состав.
     * При необходимости добавляй поля в соответствии с требованиями своей товарной группы.
     */
    public static final class DocumentRF {
        public Description description;
        public String doc_id;
        public String doc_status;
        public String doc_type;            // ожидается "LP_INTRODUCE_GOODS"
        public boolean importRequest;
        public String owner_inn;
        public String participant_inn;
        public String producer_inn;
        public LocalDate production_date;
        public String production_type;     // "SELF_PRODUCED" etc
        public LocalDate reg_date;
        public String reg_number;
        public final List<Product> products = new ArrayList<>();

        public String toJson() {
            return Json.obj(
                    "description", description == null ? Json.nullValue() : description.toJsonValue(),
                    "doc_id", doc_id,
                    "doc_status", doc_status,
                    "doc_type", doc_type,
                    "importRequest", importRequest,
                    "owner_inn", owner_inn,
                    "participant_inn", participant_inn,
                    "producer_inn", producer_inn,
                    "production_date", Json.dateVal(production_date),
                    "production_type", production_type,
                    "reg_date", Json.dateVal(reg_date),
                    "reg_number", reg_number,
                    "products", Json.array(products.stream().map(Product::toJsonValue).toArray(Json.Value[]::new))
            );
        }
    }

    /**
     * Метаданные документа.
     */
    public static final class Description {
        public String participantInn;
        Json.Value toJsonValue() {
            return Json.objV().put("participantInn", participantInn).buildV();
        }
    }

    /**
     * Товарная позиция для ввода в оборот.
     */
    public static final class Product {
        public String certificate_document;
        public LocalDate certificate_document_date;
        public String certificate_document_number;
        public String owner_inn;
        public String producer_inn;
        public LocalDate production_date;
        public String tn_ved_code;
        public String uit_code;
        public String uitu_code;
        public String consumer_pack_code;

        Json.Value toJsonValue() {
            return Json.objV()
                    .put("certificate_document", certificate_document)
                    .put("certificate_document_date", Json.dateVal(certificate_document_date))
                    .put("certificate_document_number", certificate_document_number)
                    .put("owner_inn", owner_inn)
                    .put("producer_inn", producer_inn)
                    .put("production_date", Json.dateVal(production_date))
                    .put("tn_ved_code", tn_ved_code)
                    .put("uit_code", uit_code)
                    .put("uitu_code", uitu_code)
                    .put("consumer_pack_code", consumer_pack_code)
                    .buildV();
        }
    }

    /**
     * Минимальный JSON helper без зависимостей.
     */
    public static final class Json {
        interface Value { String toJson(); }

        static final class Null implements Value { public String toJson() { return "null"; } }
        static Value nullValue() { return new Null(); }

        static final class Str implements Value {
            final String v; Str(String v){ this.v = v; }
            public String toJson(){ return v == null ? "null" : "\"" + escape(v) + "\""; }
        }
        static final class Bool implements Value {
            final Boolean v; Bool(Boolean v){ this.v = v; }
            public String toJson(){ return v == null ? "null" : (v ? "true" : "false"); }
        }
        static final class Num implements Value {
            final Number v; Num(Number v){ this.v = v; }
            public String toJson(){ return v == null ? "null" : String.valueOf(v); }
        }
        static final class Arr implements Value {
            final Value[] items; Arr(Value[] i){ this.items = i; }
            public String toJson(){
                StringBuilder sb = new StringBuilder("[");
                if(items != null){
                    for(int i=0;i<items.length;i++){
                        if(i>0) sb.append(',');
                        sb.append(items[i]==null?"null":items[i].toJson());
                    }
                }
                sb.append(']');
                return sb.toString();
            }
        }
        static final class Obj implements Value {
            final List<String> k = new ArrayList<>();
            final List<Value> v = new ArrayList<>();
            Obj put(String key, Value val){ k.add(key); v.add(val); return this; }
            public String toJson(){
                StringBuilder sb = new StringBuilder("{");
                for(int i=0;i<k.size();i++){
                    if(i>0) sb.append(',');
                    sb.append(new Str(k.get(i)).toJson()).append(':');
                    Value val = v.get(i);
                    sb.append(val==null ? "null" : val.toJson());
                }
                sb.append('}');
                return sb.toString();
            }
        }

        static Obj objV(){ return new Obj(); }
        static String obj(Object... kv){
            if(kv.length % 2 != 0) throw new IllegalArgumentException("odd kv length");
            Obj o = new Obj();
            for(int i=0;i<kv.length;i+=2){
                String key = String.valueOf(kv[i]);
                o.put(key, wrap(kv[i+1]));
            }
            return o.toJson();
        }
        static Value array(Value... items){ return new Arr(items); }
        static Value wrap(Object v){
            if(v == null) return nullValue();
            if(v instanceof Value) return (Value)v;
            if(v instanceof String) return new Str((String)v);
            if(v instanceof Boolean) return new Bool((Boolean)v);
            if(v instanceof Number) return new Num((Number)v);
            if(v instanceof LocalDate) return dateVal((LocalDate)v);
            if(v instanceof OffsetDateTime) return dateTime((OffsetDateTime)v);
            return new Str(String.valueOf(v));
        }
        static Value dateVal(LocalDate d){
            return d == null ? nullValue() : new Str(d.format(DateTimeFormatter.ISO_LOCAL_DATE));
        }
        static Value dateTime(OffsetDateTime dt){
            return dt == null ? nullValue() : new Str(dt.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        }
        static String escape(String s){
            StringBuilder sb = new StringBuilder(s.length()+16);
            for(int i=0;i<s.length();i++){
                char c = s.charAt(i);
                switch(c){
                    case '"' -> sb.append("\\\"");
                    case '\\' -> sb.append("\\\\");
                    case '\b' -> sb.append("\\b");
                    case '\f' -> sb.append("\\f");
                    case '\n' -> sb.append("\\n");
                    case '\r' -> sb.append("\\r");
                    case '\t' -> sb.append("\\t");
                    default -> {
                        if(c < 0x20) sb.append(String.format("\\u%04x", (int)c));
                        else sb.append(c);
                    }
                }
            }
            return sb.toString();
        }
    }

    private String buildCreatePayload(DocumentRF doc, String signature) {
        if (signatureMode == SignatureMode.ATTACHED_JSON) {
            return Json.obj("document", Json.wrap(doc.toJson()), "signature", signature);
        } else {
            return Json.obj("document", Json.wrap(doc.toJson()));
        }
    }

    private HttpRequest buildPost(String path, String jsonBody) {
        HttpRequest.Builder b = HttpRequest.newBuilder()
                .uri(baseUri.resolve(path))
                .timeout(requestTimeout)
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));
        if (bearerToken != null && !bearerToken.isBlank()) {
            b.header("Authorization", "Bearer " + bearerToken);
        }
        return b.build();
    }

    private static OptionalLong parseRetryAfterSeconds(HttpHeaders h) {
        try {
            return h.firstValue("Retry-After").map(String::trim).map(Long::parseLong).map(OptionalLong::of).orElseGet(OptionalLong::empty);
        } catch (Exception e) {
            return OptionalLong.empty();
        }
    }

    /**
     * Потокобезопасный rate limiter со скользящим окном на основе меток времени в наносекундах.
     */
    private static final class RateLimiter {
        private final long windowNanos;
        private final int limit;
        private final Deque<Long> times = new ArrayDeque<>();

        RateLimiter(TimeUnit unit, int limit) {
            this.windowNanos = unit.toNanos(1);
            this.limit = limit;
        }

        void acquire() throws InterruptedException {
            synchronized (this) {
                for (;;) {
                    long now = System.nanoTime();
                    while (!times.isEmpty() && now - times.peekFirst() >= windowNanos) {
                        times.removeFirst();
                    }
                    if (times.size() < limit) {
                        times.addLast(now);
                        this.notifyAll();
                        return;
                    }
                    long oldest = times.peekFirst();
                    long waitNanos = windowNanos - (now - oldest);
                    long ms = TimeUnit.NANOSECONDS.toMillis(waitNanos);
                    int ns = (int)(waitNanos - TimeUnit.MILLISECONDS.toNanos(ms));
                    this.wait(Math.max(1L, ms), Math.max(0, ns));
                }
            }
        }

        public String toString() {
            return "RateLimiter{limit=" + limit + "/window=" + windowNanos + "ns, inWindow=" + times.size() + "}";
        }
    }

    /**
     * Утилита для быстрого построения типового документа LP_INTRODUCE_GOODS.
     */
    public static DocumentRF newRF(String ownerInn, String producerInn, String participantInn, String regNumber) {
        DocumentRF d = new DocumentRF();
        d.doc_type = "LP_INTRODUCE_GOODS";
        d.doc_status = "DRAFT";
        d.owner_inn = ownerInn;
        d.producer_inn = producerInn;
        d.participant_inn = participantInn;
        d.production_type = "SELF_PRODUCED";
        d.production_date = LocalDate.now();
        d.reg_date = LocalDate.now();
        d.reg_number = regNumber;
        return d;
    }
}

# Agent SDK

`pipelogiq-sdk-agent` реализует те же шесть обработчиков, что .NET SDK: `AgentOrchestratorHandler`, `AgentThinkHandler`, `AgentToolHandler`, `AgentConfirmationHandler`, `AgentCriticHandler`, `AgentResponderHandler`. Они регистрируются в `HandlerRegistry` любого транспорта. Новый Java API использует `Planner`, `Critic`, фабрики обработчиков и обычные Java-интерфейсы; Spring не требуется.

```java
var configuration = new AgentOptions().react().confirmationRequired();
configuration.provider = Provider.OPENAI;
configuration.model = System.getenv("AGENT_MODEL");
configuration.apiKey = System.getenv("AGENT_API_KEY");
configuration.maxThinkSteps = 20;
configuration.maxInputTokensPerRun = 100_000;
configuration.criticMode = AgentOptions.CriticMode.MUTATING;
configuration.criticFailOpen = false;
configuration.criticRoute = new Route(Provider.ANTHROPIC, "claude-sonnet-4-6");
configuration.providers.put(Provider.ANTHROPIC,
    new Connection(System.getenv("ANTHROPIC_API_KEY"), null));

var tools = new ToolRegistry().register(
    new ToolDefinition("stock", "Read available stock")
        .mutating(false)
        .param("sku", new ToolParam("body", "string", true)),
    (parameters, context) -> {
        context.throwIfCancelled();
        return NativeTool.Output.success(Map.of("available", 12));
    });

var runtime = new AgentRuntime(configuration, tools)
    .sessions(new InMemorySessionStore())
    .memory(new InMemoryMemoryStore())
    .policy((tool, parameters, context) ->
        !tool.mutating() || Boolean.TRUE.equals(context.get("canWrite")))
    .observer(new MetricsLifecycleObserver());

try (var worker = new HttpPipelineRunner(connectionOptions)) {
    runtime.registerHandlers(worker.registry());
    var lifetime = worker.start();
    worker.awaitReady(Duration.ofSeconds(30));
    try (var pipeline = AgentPipeline.create(
        new OrchestratorInput("Check stock for SKU-123", "customer-123"),
        connectionOptions)) {
        pipeline.send();
    }
    lifetime.join();
}
```

Настройки и реестр инструментов конфигурируются до запуска воркера. `StageContext` принадлежит одной попытке выполнения; `isCancelled()` / `throwIfCancelled()` нужны внутри длительных native-инструментов. HTTP-запросы провайдеров и HTTP-инструментов привязаны к отмене стадии.

## Режимы и подтверждения

В plan-and-execute режиме план сохраняет исходный порядок вызовов. Каждая последовательная группа изменений получает отдельную стадию подтверждения. ReAct выполняет по одному решению модели, сохраняет историю и результаты в контексте и добавляет следующие стадии транзакционно вместе с результатом текущей стадии.

Для подтверждений нужен `NotificationRouter`: успешная доставка сообщения переводит стадию в `WaitingForApproval`. Ошибка доставки сохраняет `agent:pendingNotification` и возвращает ошибку стадии. Возобновление выполняется через `PipelogiqApiClient.resumeStage(stageId, approved, reason)`; при отказе причина обязательна. Одобренная группа выполняется с первоначальными параметрами; после последнего одобренного вызова следует responder, как в .NET SDK.

Финальный ответ всегда сохраняется в `agent:finalResponse`. Если outbound-канал отсутствует или недоступен, ответ можно получить через API. Ошибка инструмента сохраняется как результат для следующего шага модели; повторные ошибки одного инструмента, исчерпание бюджета и закрытый отказ критика завершают запуск с классифицированной ошибкой.

## HTTP-инструменты и OpenAPI

`ToolDefinition` поддерживает rich-схемы `ToolParam`, path/query/body, вложенные объекты и массивы, обязательность, enum, форматы, примеры, HTTP-метод и явный признак мутации. Проверка и приведение параметров происходят до `ToolPolicy`. Native-инструмент имеет приоритет над HTTP-транспортом.

```java
var target = new TargetApi("inventory", "https://inventory.example/api")
    .auth(AuthHeader.contextBearer("accessToken"));
configuration.targetApis.put("inventory", target);
var tool = new ToolDefinition("getStock", "Get stock for one item")
    .http("GET", "/stock/{sku}")
    .target("inventory")
    .param("sku", new ToolParam("path", "string", true));
tool.headerTemplates.put("X-Tenant", "{{context:tenantId}}");
tools.register(tool);
```

`{{ref:resultKey.path[0].value}}` разрешает ссылки на предыдущие результаты, включая вложенные параметры; `{{context:key}}`, `{{payload:key}}` и `{{ref:...}}` доступны в шаблонах заголовков. Отсутствующая ссылка вызывает ошибку, а не подстановку пустого секрета. Явный named target не наследует credentials legacy target; redirects по умолчанию отключены.

`OpenApiToolLoader` загружает JSON и YAML, OpenAPI 3.x и Swagger 2. Поддержаны local `$ref`, `allOf`, path-level параметры с operation override, JSON body/response examples, include/exclude операций и тегов, prefix exclusions, `maxExampleDepth` и отдельные заголовки загрузки спецификации. Внешние `$ref`, `oneOf`/`anyOf`, multipart/form и не-object request body требуют явно заданного custom-инструмента; импорт их не маскирует.

## Провайдеры, маршрутизация, critic и usage

Встроенный `LlmPlanner` поддерживает Anthropic Messages, OpenAI Chat Completions и Ollama Chat, включая нативные tool calls. `.routes` задаёт `Route` для `PLAN`, `THINK`, `SYNTHESIZE`, `CRITIC`. `RunOverrides` содержит только mode/routing hints; ключи и endpoints остаются в worker-owned `AgentOptions.providers` или `criticConnection`.

Anthropic получает изображения и документы; OpenAI — изображения; Ollama — изображения. Аудио нужно предварительно транскрибировать. Stateless think-запросы каждый раз включают текущие вложения. Неподдерживаемое вложение отклоняется до HTTP-запроса.

Критик может проверять финальный ответ, мутации или каждый шаг. При reject он добавляет обратную связь и возвращает выполнение thinker. `criticFailOpen` по умолчанию `true` для совместимости .NET; `false` останавливает выполнение без исполнения непринятого предложения. Число отказов ограничивает `maxCriticRejections`.

Usage учитывает input/output/cache-write/cache-read отдельно, агрегирует по моделям, сохраняет `agent:session:usageSummary` и структурированный output `{raw,llmOperation,llmUsage,sessionUsage}`. Цены — оценки из таблицы совместимости .NET, а не автоматически обновляемый прайс провайдера; `prices` позволяет задать worker-owned ставки. Для Anthropic uncached input и cached input являются отдельными слагаемыми. Бюджеты мягкие, на один pipeline: проверка происходит перед запросом и при завершении, один запрос может превысить предел. Budget warning отправляется один раз.

## Память и сессии

`AgentSessionStore` сохраняет историю между pipeline одного sessionId. `InMemorySessionStore` использует TTL от последнего save (по умолчанию 2 часа); load TTL не обновляет. `AgentMemoryStore` предоставляет recall/store/clearSession; recall использует такую же оценку совпадений слов, как .NET. Запись в memory выполняется приложением или native-инструментом, а runtime добавляет recalled entries в prompt. Это не векторное хранилище.

Пакеты `pipelogiq-sdk-redis` и `pipelogiq-sdk-postgres` предоставляют долговременные реализации. Имена agent context keys, handler names, числовые enum values и форматы persisted sessions/memory совместимы с .NET. Java читает PascalCase и camelCase DTO; решения агента сохраняют action 0/1/2.

## Telegram

`TelegramBotClient` реализует `NotificationChannel`; `TelegramAgentChannel.start()` явно запускает polling. Конструктор ничего не отправляет.

```java
var telegram = new TelegramOptions(System.getenv("TELEGRAM_BOT_TOKEN"));
telegram.allowedChatIds.add(123456789L);
var bot = new TelegramBotClient(telegram);
runtime.notifications(new NotificationRouter().register("telegram", bot));
try (var listener = new TelegramAgentChannel(telegram, apiClient)) {
    listener.start();
    // Keep the worker/application alive; close stops polling.
}
```

Поддержаны текст, фото, документы, voice/audio через `voiceTranscriber`, ограничение размера файла, chunking длинного ответа, `/help`, `/approve pipelineId:stageId`, `/reject pipelineId:stageId reason`. Входящее сообщение создаёт pipeline с idempotency key по chat/message. Approval проверяет одновременно pipeline, stage, состояние ожидания, handler, reply channel, chat и sender. Соседний пользователь или чат не может одобрить чужую стадию.

## Lifecycle и проверка

`LifecycleObserver` получает tool execution, approval requested, session completed, budget exceeded и critic reviewed. Ошибки observer не меняют решение, отмена распространяется. `LifecycleObserver.composite` объединяет observers. `MetricsLifecycleObserver` сохраняет snapshot и передаёт counter/histogram в заданный `Sink`; instrument names совпадают с .NET. Sink позволяет подключить Micrometer или OpenTelemetry без обязательной зависимости SDK от collector.

Локальная проверка:

```sh
./mvnw -pl sdk-agent,sdk-testing -am test
```

Provider и Telegram проверки используют настоящие loopback HTTP requests с детерминированными ответами. Они проверяют протокол, ошибки и routing, но не подтверждают доступность конкретного внешнего аккаунта, качество ответов LLM или доставку живому Telegram-пользователю. `pipelogiq-sdk-testing` предоставляет scripted planner, runtime harness, policy/lifecycle assertions и explicit approval decisions.

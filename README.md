REST API для общения с локальной моделью Ollama

Приложение на Spring Boot предоставляет REST API для диалогов с локальной моделью Ollama. Ответ генерируется и передаётся клиенту потоком, по мере генерации.

Каждый диалог получает conversationId. Передавайте его в следующих запросах, чтобы сохранить контекст предыдущих сообщений.

Требования
Java 25
Docker Compose (поднимает Ollama и PostgreSQL)
Запуск Ollama

Из корня проекта запустите контейнеры:

powershell
docker compose up -d

Ollama будет доступна приложению и на хосте по адресу http://localhost:11431. При первом запуске Compose скачает модель qwen3.5:4b в отдельный Docker volume. Файлы модели и кэш не хранятся в репозитории.

По умолчанию используется CPU. Чтобы включить GPU, настройте поддержку GPU в Docker Compose для своей системы.

В Compose два контейнера из одного образа, а модель одна:

harness-ollama постоянно работает как сервер;
harness-ollama-pull один раз скачивает модель в общий том и завершается.

Загрузка модели занимает несколько минут. Прогресс и ошибки видны в логе:

powershell
docker logs -f harness-ollama-pull

Убедиться, что модель загружена, можно так:

powershell
docker exec harness-ollama ollama list

Пока модель не загружена, запросы к API завершаются ошибкой MODEL_ERROR (HTTP 502).

Контейнерам заданы DNS-серверы 8.8.8.8 и 1.1.1.1 (см. docker-compose.yml): встроенный DNS Docker в некоторых окружениях не может определить адрес registry.ollama.ai, и модель не скачивается (server misbehaving). Если эти серверы недоступны в вашей сети, замените их в блоках dns на свои.

База данных (PostgreSQL)

История диалогов хранится в PostgreSQL. Тот же docker compose up -d запускает и базу:

контейнер postgres (образ postgres:16-alpine), на хосте порт 5332, база harness-db, данные в томе db;
логин и пароль берутся из POSTGRES_USER и POSTGRES_PASSWORD (по умолчанию postgres / postgres). Значения можно положить в файл .env в корне проекта: его читает и Docker Compose, и приложение. Сам .env в репозиторий не попадает (.gitignore).

Таблицу spring_ai_chat_memory создаёт Spring AI при старте приложения (spring.ai.chat.memory.repository.jdbc.initialize-schema: always), своих entity и миграций в проекте нет. Посмотреть её структуру и содержимое:

powershell
docker exec postgres psql -U postgres -d harness-db -c "\d spring_ai_chat_memory"
docker exec postgres psql -U postgres -d harness-db -c "select conversation_id, type, left(content, 40) from spring_ai_chat_memory order by conversation_id, sequence_id limit 20"

База должна быть доступна при запуске приложения, иначе оно не стартует. Состояние приложения и базы показывает GET /actuator/health.

Запуск приложения

В отдельном окне PowerShell выполните:

powershell
.\mvnw.cmd spring-boot:run

Проект использует стабильный Spring AI 2.0.2 из Maven Central.

Настройка

Значения по умолчанию заданы в application.yml. Любое свойство можно переопределить переменной окружения: Spring Boot превращает имя свойства в имя переменной заменой точек и дефисов на _ и переводом в верхний регистр (например, app.chat.default-model → APP_CHAT_DEFAULT_MODEL). Переменные POSTGRES_* и MCP_* подставляются в application.yml напрямую.

Переменная	Свойство	Значение по умолчанию	Назначение
SPRING_AI_OLLAMA_BASE_URL	spring.ai.ollama.base-url	http://localhost:11431	Адрес Ollama
APP_CHAT_DEFAULT_MODEL	app.chat.default-model	qwen3.5:4b	Имя модели
APP_CHAT_DEFAULT_NUM_PREDICT	app.chat.default-num-predict	1024	Максимальное число токенов в ответе. При меньшем значении ответ может оборваться, при большем увеличивается время генерации
APP_CHAT_DEFAULT_TEMPERATURE	app.chat.default-temperature	0.2	Температура генерации
APP_CHAT_DEFAULT_SYSTEM_PROMPT	app.chat.default-system-prompt	You are a helpful assistant.	Системный промпт для каждого запроса к модели
APP_CHAT_MAX_HISTORY_TURNS	app.chat.max-history-turns	20	Число последних пар вопрос–ответ в контексте диалога
APP_CHAT_MAX_CONVERSATIONS	app.chat.max-conversations	1000	Максимальное число диалогов в кэше приложения; при превышении самые старые вытесняются, а их история удаляется из БД
APP_CHAT_CONVERSATION_TTL	app.chat.conversation-ttl	PT60M	Через сколько времени без обращений диалог удаляется из кэша и из БД (формат ISO-8601; см. «Хранение истории и очистка»)
APP_CHAT_TIMEZONE	app.chat.timezone	Europe/Moscow	Часовой пояс для текущих даты и времени, которые передаются модели
APP_CHAT_CLEANUP_ENABLED	app.chat.cleanup.enabled	true	Включает периодическую очистку устаревших диалогов в БД
APP_CHAT_CLEANUP_INTERVAL	app.chat.cleanup.interval	PT10M	Пауза между запусками очистки (формат ISO-8601)
APP_CHAT_CLEANUP_INITIAL_DELAY	app.chat.cleanup.initial-delay	PT1M	Задержка перед первым запуском очистки
POSTGRES_USER	spring.datasource.username	postgres	Пользователь PostgreSQL (для контейнера и для приложения)
POSTGRES_PASSWORD	spring.datasource.password	postgres	Пароль PostgreSQL
SPRING_DATASOURCE_URL	spring.datasource.url	jdbc:postgresql://localhost:5332/harness-db	Адрес базы данных
MCP_CLIENT_ENABLED	spring.ai.mcp.client.enabled	true	false запускает приложение без MCP-клиента
MCP_SERVER_URL	—	http://localhost:8090	Адрес MCP-сервера (см. раздел «MCP-сервер»)

Модель и другие настройки задаются в application.yml. Приложение передаёт их в каждый запрос явно.

Пример настройки в PowerShell:

powershell
$env:SPRING_AI_OLLAMA_BASE_URL = "http://localhost:11431"
$env:APP_CHAT_DEFAULT_MODEL = "qwen3.5:4b"
$env:APP_CHAT_DEFAULT_NUM_PREDICT = "1024"
$env:APP_CHAT_MAX_HISTORY_TURNS = "20"
$env:APP_CHAT_TIMEZONE = "Europe/Moscow"

.\mvnw.cmd spring-boot:run
API диалога
Веб-интерфейс

Приложение предоставляет встроенный веб-интерфейс для общения с локальной моделью Ollama.

Откройте в браузере:

http://localhost:8080/

Интерфейс позволяет:

Общаться с моделью в реальном времени. Ответ отображается по мере генерации через SSE.
Создавать новые диалоги. Кнопка «Новый диалог» сбрасывает текущий контекст и начинает отдельную беседу.
Останавливать генерацию. Кнопка «Стоп» прерывает текущий запрос. Частичный ответ удаляется из интерфейса и не сохраняется в истории модели.
Копировать ответы. У каждого ответа ассистента есть кнопка «Копировать».
Отправлять сообщения с клавиатуры. Enter — отправить сообщение, Shift+Enter — перейти на новую строку.
Отслеживать длину сообщения. Максимальный размер — 8000 символов.

Состояние интерфейса, включая conversationId и отображаемые сообщения, сохраняется в localStorage браузера. После перезагрузки страницы диалог восстанавливается.

История модели при этом хранится отдельно — в PostgreSQL. Поэтому после перезапуска Spring Boot контекст диалога сохраняется, пока диалог не удалён очисткой (по умолчанию он удаляется после 60 минут без сообщений). Если диалог уже удалён, сообщения в браузере останутся видны, но модель их «не помнит». Для начала новой беседы используйте кнопку «Новый диалог».

POST /api/chat/stream

Единственный эндпоинт общения с моделью. Ответ приходит как Server-Sent Events (SSE) по мере генерации.

Заголовки запроса:

http
Content-Type: application/json
Accept: text/event-stream

Тело запроса:

Поле	Обязательное	Описание
message	Да	Сообщение пользователя; не пустое, не длиннее 8000 символов
conversationId	Нет	Идентификатор предыдущего диалога, не длиннее 64 символов. Если не указан, создаётся новый
События SSE
Событие	Данные	Когда
meta	{"conversationId": "..."}	Первым, сразу после начала потока
token	{"text": "..."}	Очередная часть ответа; текст нужно склеивать по порядку
done	{}	Ответ успешно завершён
error	{"code": "MODEL_ERROR", "message": "..."}	Ошибка после начала потока. HTTP-статус к этому моменту уже отправлен (200), поэтому ошибка передаётся SSE-событием

Полный ответ формируется на стороне клиента объединением всех значений text из событий token.

Пример запроса в PowerShell

Чтобы избежать проблем с экранированием кавычек и кодировкой кириллицы, сохраним тело запроса в отдельный JSON-файл:

powershell
[IO.File]::WriteAllText(
"$PWD\body.json",
'{"message":"Привет, расскажи сказку"}',
(New-Object Text.UTF8Encoding($false))
)

Запустим запрос и объединим полученные фрагменты ответа:

powershell
[Console]::OutputEncoding = [Text.Encoding]::UTF8

$event = ''

curl.exe -sN -X POST http://localhost:8080/api/chat/stream `
    -H "Content-Type: application/json" `
-H "Accept: text/event-stream" `
--data-binary "@body.json" |
ForEach-Object {
if ($_ -match '^event:\s*(.+)$') {
$event = $Matches[1]
}
elseif ($_ -match '^data:\s*(\{.*\})$') {
$d = $Matches[1] | ConvertFrom-Json

            if ($event -eq 'token') {
                Write-Host -NoNewline $d.text
            }
            elseif ($event -eq 'error') {
                Write-Host "`n[ОШИБКА] $($d.code): $($d.message)" -ForegroundColor Red
            }
        }
    }

Postman показывает каждое событие отдельной строкой (новые сверху) и не объединяет токены. Для удобного просмотра используйте страницу http://localhost:8080/.

Продолжение диалога

В первом ответе приходит событие meta с conversationId. Сохраните этот идентификатор и передайте его в следующем запросе:

json
{
"conversationId": "идентификатор-диалога",
"message": "Как меня зовут?"
}

Если conversationId не передан, приложение создаёт новый диалог.

Особенности потоковой генерации
Ответ передаётся частями, поэтому клиент может отображать его ещё до окончания генерации.
Полный ответ попадает в историю диалога только после успешного завершения потока.
При ошибке модели или отмене подписки до завершения генерации частичный ответ не сохраняется.
Если модель вернула пустой ответ, генерация завершается ошибкой, а пара вопрос–ответ не добавляется в историю.
После начала SSE-потока HTTP-статус уже нельзя изменить. Поэтому возникшие во время генерации ошибки передаются событием error.
Ошибки

Ошибки, возникшие до начала SSE-потока, возвращаются в общем формате:

json
{
"status": 503,
"code": "MODEL_UNAVAILABLE",
"message": "The model service is currently unavailable",
"details": []
}

Основные коды:

HTTP	Код	Описание
400	BAD_REQUEST	Некорректное тело запроса или ошибка валидации
503	MODEL_UNAVAILABLE	Ollama недоступна
502	MODEL_ERROR	Ошибка модели, в том числе если модель ещё не загружена
500	INTERNAL_ERROR	Внутренняя ошибка приложения

Пустое или слишком длинное сообщение, а также слишком длинный conversationId приводят к HTTP 400.

Подробности внутренних исключений остаются в логе приложения.

Если ошибка возникает уже после начала потока, клиент получает событие error, а не обычный JSON-ответ с HTTP 502 или 500.

Как обрабатывается запрос

Модель сама ничего не помнит: контекст диалога создаёт приложение и при каждом запросе заново отправляет модели системное сообщение, историю диалога и новое сообщение пользователя.

Генерация идёт фрагментами до естественного завершения или до достижения лимита APP_CHAT_DEFAULT_NUM_PREDICT.

История. Хранится в PostgreSQL отдельно для каждого conversationId (Spring AI ChatMemory). В контекст включаются последние 20 пар вопрос–ответ (или значение APP_CHAT_MAX_HISTORY_TURNS). Число диалогов в кэше ограничено (APP_CHAT_MAX_CONVERSATIONS), а диалог без обращений удаляется через время APP_CHAT_CONVERSATION_TTL (по умолчанию 60 минут). История переживает перезапуск приложения. Подробности и очистка — в разделе «Хранение истории и очистка».
Системное сообщение. Содержит системный промпт и текущие дату и время. Оно добавляется в каждый запрос, не сохраняется в истории и не расходует лимит пар.
Параллельные запросы. Запросы в один диалог (включая потоковые) выполняются по очереди, чтобы история не перемешалась. Очередь работает внутри одного экземпляра приложения: при нескольких экземплярах на одной базе она запросы не синхронизирует. Запросы в разные диалоги не блокируют друг друга, но Ollama на одной машине может обрабатывать их медленнее.
Токены и контекст. Каждый запрос заново обрабатывает всю историю: чем она длиннее, тем дольше модель начинает генерировать ответ. Лимит APP_CHAT_DEFAULT_NUM_PREDICT ограничивает только ответ, а не историю. Контекстное окно модели ограничено; если история в него не помещается, Ollama может отбросить самые старые сообщения. Размер окна можно задать свойством spring.ai.ollama.chat.options.num-ctx.
Лог токенов. После каждого успешного ответа приложение пишет в лог строку Chat usage: conversation=..., promptTokens=..., completionTokens=..., historyMessages=..., numPredict=... без текстов сообщений. promptTokens показывает количество токенов на входе, completionTokens — количество токенов в ответе. Если ответ достигает numPredict, добавляется предупреждение, что он, вероятно, оборван.
Хранение истории и очистка

Как хранится. В ChatService история диалога лежит в MessageWindowChatMemory поверх JdbcChatMemoryRepository. Окно ограничивает только то, что уходит в промпт (APP_CHAT_MAX_HISTORY_TURNS × 2 сообщения), в таблице сообщения остаются, пока диалог не будет удалён. Системный промпт и время в историю не пишутся. В юнит-тестах ChatService используется InMemoryChatMemoryRepository, поэтому им база не нужна.

Кэш и очистка. Caffeine в ChatService держит замок и TTL каждого диалога; когда диалог из кэша вытесняется (TTL или лимит), его история удаляется из БД. Но после перезапуска кэш пуст, и диалоги, к которым никто не вернулся, иначе остались бы в таблице навсегда. Для этого есть задание ChatMemoryCleanupJob:

по расписанию (по умолчанию каждые 10 минут, первый запуск через минуту после старта) выполняет один SQL-запрос, который удаляет все сообщения диалогов, у которых время последнего сообщения старше app.chat.conversation-ttl. TTL тот же, что и у кэша, активный диалог не затрагивается;
результат пишется в лог (Chat memory cleanup: removed N message(s) ...); ошибка базы только логируется, расписание не останавливается;
включается и настраивается свойствами app.chat.cleanup.enabled, app.chat.cleanup.interval и app.chat.cleanup.initial-delay (в application.yml или переменными окружения из таблицы выше).
yaml
app:
chat:
conversation-ttl: PT60M
cleanup:
enabled: true
interval: PT10M
initial-delay: PT1M

Ограничения:

SQL рассчитан на PostgreSQL: таблица spring_ai_chat_memory, колонки conversation_id и "timestamp". При смене базы или версии Spring AI сверьте схему и поправьте константу DELETE_STALE_SQL в ChatMemoryCleanupJob;
при нескольких экземплярах приложения каждый запускает очистку сам. Для этого запроса это безопасно (повторное удаление ничего не ломает);
initialize-schema: always удобен для разработки. Для продакшена обычно ставят never и ведут схему миграциями (Flyway, Liquibase).

Юнит-тест ChatMemoryCleanupJobTest проверяет порог «сейчас минус TTL», устойчивость к ошибкам базы и валидацию TTL на моке JdbcTemplate. Работу SQL на настоящем PostgreSQL он не проверяет.

MCP-сервер (учебный)

В каталоге mcp-server/ лежит отдельный Spring Boot сервис, который публикует инструменты по протоколу MCP (Streamable HTTP). Harness подключается к нему как MCP-клиент и передаёт инструменты модели.

Инструменты сервера (mcp-server/src/main/java/org/example/mcpserver/tools/LearningTools.java):

Инструмент	Что делает
get_current_time	текущее время в заданной часовой зоне
calculate	add / subtract / multiply / divide для двух чисел
count_words	число слов и символов в тексте
reverse_text	переворачивает слово

Запуск (сервер раньше harness):

powershell
cd mcp-server
..\mvnw.cmd spring-boot:run      # слушает http://localhost:8090/mcp
powershell
.\mvnw.cmd spring-boot:run       # harness, в отдельном окне

Переменные: MCP_SERVER_PORT (порт сервера, по умолчанию 8090), MCP_SERVER_URL (адрес сервера для клиента), MCP_CLIENT_ENABLED=false (запустить harness без MCP).

Проверить сервер отдельно можно через MCP Inspector: npx @modelcontextprotocol/inspector → Streamable HTTP → http://localhost:8090/mcp.

Добавить свой инструмент: новый метод с @Tool в LearningTools (или новый класс + ToolCallbackProvider в McpServerConfig). Описание в description читает модель, от него зависит, вызовет ли она инструмент. Модель должна уметь tool calling.
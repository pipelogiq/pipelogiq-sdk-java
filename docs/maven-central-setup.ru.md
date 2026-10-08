# Maven Central: регистрация и выпуск Pipelogiq Java SDK по GitHub-тегу

Проверено по документации Sonatype, GitHub и текущему workflow 22 сентября 2026 года.

| Параметр | Значение |
| --- | --- |
| Домен | `pipelogiq.com` |
| Namespace в Central и Maven `groupId` | `com.pipelogiq` |
| GitHub | `pipelogiq/pipelogiq-sdk-java` |
| Версия первого стабильного выпуска | `0.5.0` |
| Аннотированный Git-тег | `v0.5.0` |
| Environment в GitHub | `maven-central` |
| Workflow | `.github/workflows/publish.yml` — **Stage Java SDK in Maven Central** |
| Java-пакеты и импорты | `io.pipelogiq.sdk.*` — менять не требуется |

Текущий процесс: **commit в main → аннотированный тег → push тега → запуск workflow из main с этим тегом → одобрение reviewer → проверка Central → Publish в Portal**.

Push тега автоматически запускает **Java SDK CI**. Загрузка пакетов запускается отдельно через **Run workflow**. Workflow загружает подписанные пакеты для проверки; публичный выпуск завершает кнопка **Publish** в Central Portal. Ниже описан именно этот существующий процесс, без изменений workflow. GitHub Release с описанием выпуска необязателен.

## 1. Зарегистрировать аккаунт Central Portal

1. Откройте [Central Portal](https://central.sonatype.com/).
2. Нажмите **Sign In**. Зарегистрируйтесь через GitHub, Google или email и пароль. Для этого проекта удобно использовать GitHub-аккаунт сопровождающего SDK.
3. Завершите регистрацию и подтверждение доступного вам email, если портал его запрашивает.
4. Используйте один и тот же аккаунт для регистрации namespace и создания токена публикации.

Порядок регистрации описан в [документации Central Portal](https://central.sonatype.org/register/central-portal/). Старый OSSRH закрыт: инструкции с регистрацией через Jira и публикацией в `oss.sonatype.org` для нового проекта не подходят. См. [OSSRH Sunset](https://central.sonatype.org/pages/ossrh-eol/).

## 2. Подтвердить namespace com.pipelogiq через DNS

В меню аккаунта откройте **View Namespaces → Add Namespace**. Введите **`com.pipelogiq`**, нажмите **Submit** и скопируйте выданный **Verification Key**.

В DNS-панели, обслуживающей `pipelogiq.com`, добавьте отдельную запись:

| Поле | Значение |
| --- | --- |
| Type | `TXT` |
| Name / Host | `@` или пустое поле — корень зоны, согласно интерфейсу провайдера |
| Value / Content | Точный Verification Key из Central Portal |
| TTL | Значение по умолчанию |

Итоговое DNS-имя должно быть **`pipelogiq.com`**. Существующие TXT-записи, например SPF, сохраняются: добавляется ещё одна запись. Проверить распространение можно так:

```sh
dig +short TXT pipelogiq.com
dig @1.1.1.1 +short TXT pipelogiq.com
```

Когда в ответах появился ключ, вернитесь в Portal: **Verify Namespace → Confirm**. Дождитесь **Verified**. Доступ к GitHub-организации сам по себе не подтверждает этот домен. Автоматически выданный `io.github.<username>` для наших координат не используется. См. [регистрацию namespace](https://central.sonatype.org/register/namespace/).

## 3. Создать токен публикации

Откройте [User Tokens](https://central.sonatype.com/usertoken) под аккаунтом с правом публикации в `com.pipelogiq`. Нажмите **Generate User Token**, задайте название, например `pipelogiq-sdk-java-github`, и срок действия. Сохраните обе выданные части в менеджере секретов:

| Часть токена | Будущий секрет GitHub |
| --- | --- |
| Username | `MAVEN_CENTRAL_USERNAME` |
| Password | `MAVEN_CENTRAL_PASSWORD` |

Это значения сгенерированного токена, а не email и пароль входа в Portal. После закрытия окна получить исходные значения повторно нельзя. См. [Portal Token](https://central.sonatype.org/publish/generate-portal-token/).

## 4. Подготовить ключ подписи OpenPGP

Central требует PGP-подписи артефактов и доступный публичный ключ. См. [требования к подписи](https://central.sonatype.org/publish/requirements/gpg/).

На macOS, если GnuPG ещё не установлен:

```sh
brew install gnupg
gpg --version
gpg --full-generate-key
```

Для нового ключа выберите **RSA and RSA**, размер **4096**, срок, например **2 года**, настоящее имя издателя и доступный ему email. Задайте непустую passphrase. В этой инструкции используем основной ключ с возможностью подписи `[SC]`.

Получите полный fingerprint:

```sh
gpg --list-secret-keys --keyid-format LONG --with-fingerprint
```

Скопируйте 40 шестнадцатеричных символов fingerprint основного RSA-ключа без пробелов. Это не короткий key ID и не fingerprint encryption subkey. Задайте переменную в своём терминале, заменив placeholder:

```sh
PIPELOGIQ_GPG_FINGERPRINT='REPLACE_WITH_FULL_RSA_FINGERPRINT'
gpg --keyserver hkps://keyserver.ubuntu.com --send-keys "$PIPELOGIQ_GPG_FINGERPRINT"
```

Последняя команда публикует **публичную** часть ключа. Проверьте наличие fingerprint поиском на [Ubuntu keyserver](https://keyserver.ubuntu.com/). Сделайте защищённую резервную копию ключа и сертификата отзыва.

Приватную часть передадим в GitHub на шаге 6. В проекте уже настроен Maven GPG Plugin с `signer=bc`: ему нужен экспорт ключа в ASCII armor и passphrase через переменные окружения. Дополнительное Base64-кодирование не требуется; fingerprint передаётся без `0x` и без суффикса `!`. См. [параметры Maven GPG Plugin](https://maven.apache.org/plugins/maven-gpg-plugin/sign-mojo.html).

## 5. Администратору GitHub: создать environment maven-central

Откройте [репозиторий Java SDK](https://github.com/pipelogiq/pipelogiq-sdk-java): **Settings → Environments → New environment**. Название: **`maven-central`**. Нужен доступ администратора к настройкам репозитория.

Настройте защиту:

1. Включите **Required reviewers** и добавьте доверенного пользователя или команду с доступом к репозиторию. Хотя бы один reviewer должен быть другим человеком, чем инициатор выпуска.
2. Включите **Prevent self-review**, нажмите **Save protection rules**.
3. Рекомендуется отключить **Allow administrators to bypass configured protection rules** и сохранить.
4. В **Deployment branches and tags** выберите **Selected branches and tags**.
5. Нажмите **Add deployment branch or tag rule**, выберите **Ref type: Branch**, **Name pattern: main**, затем **Add rule**. Удалите лишние разрешающие правила, если они уже были.

Из списка Required reviewers достаточно одобрения одного человека. Сам инициатор при включённом Prevent self-review одобрить свой запуск не сможет. См. [настройку environments](https://docs.github.com/en/actions/how-tos/deploy/configure-and-manage-deployments/manage-environments).

Правило `main` подходит потому, что workflow запускается из ветки `main`, а нужный commit выбирает по входному параметру `tag`. Environment проверяет ref запуска, а не ref, указанный в checkout. Правило Tag `v*` для этого workflow не требуется. На Free/Pro/Team required reviewers доступны для публичных репозиториев; для приватного репозитория проверьте доступность защиты на вашем плане. См. [правила deployments](https://docs.github.com/en/actions/reference/workflows-and-actions/deployments-and-environments).

В **Settings → Actions → General** убедитесь, что Actions и используемые GitHub actions разрешены политикой организации. Workflow уже запрашивает `contents: read` и `actions: read` для `GITHUB_TOKEN`; отдельный PAT для публикации ему не нужен. Проверка environment выполняется до доступа к секретам и останавливает выпуск, если reviewer или Prevent self-review не настроены.

## 6. Добавить пять environment secrets

В **Settings → Environments → maven-central → Environment secrets → Add secret** создайте:

| Name | Secret |
| --- | --- |
| `MAVEN_CENTRAL_USERNAME` | Username из токена шага 3 |
| `MAVEN_CENTRAL_PASSWORD` | Password того же токена |
| `MAVEN_GPG_KEY` | Полный экспорт приватного ключа в ASCII armor, включая строки BEGIN/END |
| `MAVEN_GPG_PASSPHRASE` | Непустой пароль ключа |
| `MAVEN_GPG_KEY_FINGERPRINT` | Полный fingerprint из шага 4 |

Создавайте именно **secrets**, не Variables. Токены, passphrase и приватный ключ не должны попадать в исходники, сообщения или аргументы команд.

Для переноса приватного ключа через интерфейс на macOS можно скопировать экспорт сразу в буфер:

```sh
gpg --armor --export-secret-keys "$PIPELOGIQ_GPG_FINGERPRINT" | pbcopy
```

Вставьте содержимое в `MAVEN_GPG_KEY`, сохраните секрет и очистите буфер:

```sh
pbcopy < /dev/null
```

Альтернатива для уже авторизованного GitHub CLI: передать ключ прямо в environment secret, без файла и буфера обмена:

```sh
set -o pipefail
gpg --armor --export-secret-keys "$PIPELOGIQ_GPG_FINGERPRINT" |
  gh secret set MAVEN_GPG_KEY \
    --repo pipelogiq/pipelogiq-sdk-java --env maven-central
```

Эта команда записывает секрет в GitHub. Остальные четыре значения можно добавить через интерфейс. Параметры CLI описаны в [gh secret set](https://cli.github.com/manual/gh_secret_set).

## 7. Подготовить release commit

Миграция Maven-координат на `com.pipelogiq`, release-скрипты и документация уже находятся в `main`. Java package names при этом намеренно остаются `io.pipelogiq.sdk.*`. **Тег первого выпуска должен указывать на проверенный commit, в котором root POM использует `com.pipelogiq` и версию `0.5.0`.** Исторический commit `df43d7a` предшествует миграции и не подходит для тега.

Все дальнейшие команды выполняются из корня `pipelogiq-sdk-java`. Начните с чистого checkout, после завершения и сохранения текущей работы:

```sh
git switch main
git pull --ff-only origin main
git fetch origin --tags
git status --short
```

`git status --short` должен быть пустым. Проверьте, что root POM содержит `com.pipelogiq` и `0.5.0`, а commit присутствует в `origin/main`. Локальная проверка требует JDK 17 или 21; GitHub устанавливает JDK сам. На вашем Mac с Homebrew JDK 17 при необходимости:

```sh
export JAVA_HOME="/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home"
./mvnw -version
```

Запускайте проверки последовательно, останавливаясь при первой ошибке:

```sh
python3 scripts/check-repository.py
python3 scripts/release_versions.py
python3 -m unittest discover -s scripts -p 'test_*.py' -v
./mvnw -B clean verify
python3 scripts/verify-packages.py
python3 scripts/prepare_release.py --unsigned
```

Эти команды ничего не загружают в Central. Пакетные проверки очищают предыдущие Maven targets; сохраните нужные отчёты перед следующей сборкой. CI сохраняет их автоматически. Пропущенные live-тесты инфраструктуры не считаются успешными; отдельный прогон описан в [руководстве по тестированию](testing.md). Результаты последней переработки API отделены от старого отчёта и сохранены в [проверке упрощённого SDK](ergonomics-verification.md). Фактический прогон этого release gate зафиксирован в [отчёте готовности от 8 октября 2026 года](release-readiness-2026-10-08.md).

Перед выпуском пройдите [запускаемые примеры](../examples/README.md): обычный worker, создание pipeline, validation failure, повтор с тем же idempotency key, расписание и deterministic agent harness. После изменений SDK или примеров обновите Java-раздел и ZIP-архивы в соседнем `pipelogiq-landing`: `python3 scripts/build-java-downloads.py`, затем `python3 scripts/build-java-downloads.py --check` и проверки сайта. Основная зависимость в README, на сайте и в скачиваемом POM должна быть одинаковой: `com.pipelogiq:pipelogiq-sdk:0.5.0`.

Также дождитесь успешного **Java SDK CI** для выбранного commit на GitHub.

## 8. Создать и отправить аннотированный тег

Убедитесь, что `v0.5.0` ещё не существует:

```sh
git tag --list v0.5.0
git ls-remote --tags origin 'refs/tags/v0.5.0*'
```

Если вывод не пустой, сначала проверьте существующий тег; не перезаписывайте и не перемещайте его. Если тега нет и HEAD — нужный проверенный commit:

```sh
git tag -a v0.5.0 -m "Pipelogiq Java SDK 0.5.0"
python3 scripts/check_publication.py v0.5.0
```

Продолжайте только после успешной проверки:

```sh
git push origin refs/tags/v0.5.0
```

`-a` обязателен для создания annotated tag; обычный `git tag v0.5.0` не пройдёт проверку. Используйте CLI для создания тега, даже если затем оформляете GitHub Release в веб-интерфейсе. Подпись Git-тега и PGP-подписи Maven-артефактов — отдельные вещи.

Push запустит **Java SDK CI**. Дождитесь успешного результата.

## 9. Запустить staging в GitHub Actions

1. Откройте **Actions → Stage Java SDK in Maven Central → Run workflow**.
2. В поле **Use workflow from** выберите **main**.
3. В поле **tag** введите **v0.5.0**.
4. Нажмите **Run workflow**.

Эквивалентная команда для авторизованного GitHub CLI:

```sh
gh workflow run publish.yml \
  --repo pipelogiq/pipelogiq-sdk-java \
  --ref main \
  -f tag=v0.5.0
```

`--ref main` выбирает workflow, `tag=v0.5.0` выбирает исходники выпуска. Не заменяйте `--ref main` на тег: текущий workflow допускает запуск только из main. См. [gh workflow run](https://cli.github.com/manual/gh_workflow_run).

Workflow проверит тег и environment, зафиксирует SHA, выполнит CI на этом SHA с JDK 17 и 21 и остановится перед job **stage** для одобрения. Другой reviewer открывает запуск → **Review deployments** → выбирает **maven-central** → **Approve and deploy**.

После одобрения выполняются подпись и загрузка: parent POM и десять библиотек: основной `pipelogiq-sdk`, а также `core`, `http`, `amqp`, `agent`, `redis`, `postgres`, `testing`, `spring-boot-starter`, `observability` с префиксом `pipelogiq-sdk-`. Examples и integration-tests не публикуются. Подписанный ZIP сохраняется в артефакте запуска **central-v0.5.0-signed-bundle**.

В POM установлены `autoPublish=false` и `waitUntil=validated`. Поэтому успешный workflow означает готовый проверенный deployment в Portal; публичная публикация ещё впереди. Семантика параметров описана в [Central Maven Plugin](https://central.sonatype.org/publish/publish-portal-maven/).

## 10. Завершить публикацию в Central Portal

Откройте **Publishing / Deployments** в [Central Portal](https://central.sonatype.com/), найдите deployment по ID из лога GitHub Actions и проверьте:

- статус **VALIDATED**, отсутствие ошибок в **Validation Results**;
- groupId **com.pipelogiq**, версия **0.5.0**;
- parent `pipelogiq-sdk-parent` и все десять библиотек;
- POM, JAR, sources, Javadoc и подписи для соответствующих артефактов.

Нажмите **Publish** и дождитесь **PUBLISHED**. Это делает версию общедоступной. Опубликованные координаты нельзя перезаписать исправленным содержимым; для следующего исправления потребуется новая версия. См. [публикацию и статусы Portal](https://central.sonatype.org/publish/publish-portal-guide/).

Проверьте получение основного пакета непосредственно из Central:

```sh
curl --fail --head \
  https://repo.maven.apache.org/maven2/com/pipelogiq/pipelogiq-sdk/0.5.0/pipelogiq-sdk-0.5.0.pom
```

Для проверки разрешения всех десяти библиотек без влияния текущего SDK reactor и ранее установленных локальных пакетов используйте отдельный минимальный проект и новый пустой Maven-кеш. Команда запускается из корня SDK, чтобы использовать его Maven wrapper:

```sh
(
PIPELOGIQ_CENTRAL_CHECK=$(mktemp -d) || exit 1
cat > "$PIPELOGIQ_CENTRAL_CHECK/pom.xml" <<'XML'
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>com.pipelogiq.verification</groupId>
  <artifactId>central-download-check</artifactId>
  <version>1.0</version>
  <packaging>pom</packaging>
</project>
XML
for artifact in pipelogiq-sdk pipelogiq-sdk-core pipelogiq-sdk-http pipelogiq-sdk-amqp \
  pipelogiq-sdk-agent pipelogiq-sdk-redis pipelogiq-sdk-postgres pipelogiq-sdk-testing \
  pipelogiq-sdk-spring-boot-starter pipelogiq-sdk-observability; do
  ./mvnw -B -U -f "$PIPELOGIQ_CENTRAL_CHECK/pom.xml" \
    -Dmaven.repo.local="$PIPELOGIQ_CENTRAL_CHECK/repository" \
    dependency:get -Dartifact="com.pipelogiq:$artifact:0.5.0" || exit 1
done
)
```

Все десять команд должны завершиться успешно; при сбое блок остановится с ненулевым кодом. Если Portal уже показывает PUBLISHED, но файл пока не скачивается, дождитесь распространения и повторите проверку. До PUBLISHED отсутствие публичных файлов ожидаемо.

Пользователи подключают SDK так:

```xml
<dependency>
    <groupId>com.pipelogiq</groupId>
    <artifactId>pipelogiq-sdk</artifactId>
    <version>0.5.0</version>
</dependency>
```

```kotlin
repositories { mavenCentral() }
dependencies { implementation("com.pipelogiq:pipelogiq-sdk:0.5.0") }
```

## Если шаг не проходит

| Симптом | Проверка |
| --- | --- |
| Namespace остаётся Unverified | TXT находится на `pipelogiq.com`, содержит точный Verification Key и виден через DNS |
| Central возвращает 401/403 | Использована пара значений Portal user token, токен не истёк, аккаунт имеет доступ к `com.pipelogiq` |
| Ошибка подписи или key not found | Экспорт содержит приватный ключ, fingerprint совпадает, passphrase правильная, публичная часть доступна на keyserver |
| Cannot verify the protected maven-central environment | Администратор проверяет существование environment, доступ Actions к нему и политики организации |
| Требуется reviewer / self-review | Настроены Required reviewers и Prevent self-review; одобряет другой человек |
| Deployment blocked by branch policy | Запуск выполнен из `main`, разрешена именно Branch `main` |
| Release checkout must be clean | Остались изменённые или неотслеживаемые исходные файлы |
| Release tag must be annotated / must identify the checked-out commit | Тег создан через `git tag -a` и указывает на проверяемый commit |
| После push тега пакеты не загружены | В текущей конфигурации нужен шаг 9 — ручной Run workflow |
| Actions зелёный, публичной зависимости ещё нет | Проверьте deployment в Portal и завершите шаг 10 |

После неясного сбоя загрузки сначала проверьте deployment в Portal: повторный запуск может создать ещё одну загрузку. Не запускайте параллельно несколько выпусков одной версии.

## Автоматический старт непосредственно от push тега

Этот режим пока не реализован. Для него нужно отдельно изменить trigger `publish.yml`, условие запуска только из `refs/heads/main`, передачу тега и правила environment для tag refs, сохранив проверку принадлежности commit ветке main. Одного добавления `on: push: tags` недостаточно.

Полностью автоматическая публичная публикация — ещё одна настройка: текущий `autoPublish=false` сохраняет ручной Publish в Portal. Эта инструкция описывает действующий порядок выпуска по тегу и не включает изменение автоматики.

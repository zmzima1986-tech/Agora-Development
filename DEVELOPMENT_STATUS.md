# Передача разработки Agora Developer

Базовая версия архива d051d76e. Последний коммит исполнительного ядра 88ebf2a7. Ветка developer/workspace.

| Этап | Результат |
|---|---|
| dc59e2e7 | Аудит и план в development/developer-ru.md |
| 8690e905 | DeveloperWorkspace.kt и тесты. Проверка путей, версии файла и атомарной записи |
| 485944d7 | Экран проектов, редактор, инструменты чата, подтверждение записи |
| a5279ed4 и 88ebf2a7 | Импорт ZIP с проверкой CRC, защита от обхода пути, поиск по исходникам, тесты разрешений |
| 3820189b | Ветка developer/** собирает отдельный com.newoether.agora.development |

В предыдущей сессии 9 тестов файлового ядра прошли на JVM. Для каждого коммита точный перечень файлов выдаёт git show --stat SHA. Ограниченный запуск pwd, ls, wc, sha256sum использует реальные процессы. Произвольный Bash, PTY, GitHub и управление сборками из приложения пока не подключены. Работа нового интерфейса, совместимого GGUF и APK на телефоне требует проверки. Постоянная подпись пока не настроена. Ключей в поставке нет.

Следующий этап — объединить утверждённые панели с проектным чатом и редактором, проверить компиляцию F-Droid, затем подключить существующие задания PRoot.

## Интеграция утверждённого интерфейса

Код панели перенесён из Agora-Developer-Workspace-UI.zip, база перед объединением 9eca6825. Добавлены ui/workspacepanel, ProjectPanel.kt, ресурсы 12 локалей и WorkspacePresentationTest.kt. Изменены MainActivity.kt, ChatApp.kt, ChatTopBar.kt и доступ к ProjectEditor. Для чата и рабочего пространства используется один ChatViewModel. Панель читает файлы через DeveloperWorkspace, задачи из Room, результаты project_command из истории текущего чата. Кнопка в панели открывает управление проектами. Вкладки GitHub и сборки пока показывают отсутствие подключения. Ручные команды ограничены четырьмя утилитами; полного PTY и общего хронологического журнала пока нет. Список в панели показывает первые 100 файлов каталога; полный постраничный список доступен через управление проектами.

Запущены 18 JUnit-тестов на JVM: 9 файловых и 9 проекции панели, все прошли. Эта проверка не запускает Android. Проверить на устройстве свайп и конфликт жестов с боковым меню, полноэкранный терминал, сохранение задачи, применение записи после подтверждения. Сборка и результаты инструментального прогона фиксируются отдельно.

## Подпись и обновления

Предыдущий сохранённый этап 50baf63f. Изменены app/build.gradle.kts и .github/workflows/build.yml. У Developer свой идентификатор com.newoether.agora.development, versionCode 38 и имя версии 2.3.4-dev.1. Установится рядом с оригиналом и получит отдельные данные Android. Для обновления увеличивать versionCode и использовать тот же ключ.

Создан отдельный RSA-3072 ключ PKCS12, имя записи agora-developer. Отпечаток SHA-256 сертификата b0a932cd518d382663842b71bd0990b0eebdb1f258d548e6f2862e45909195a2. Ключ и пароль передаются владельцу отдельно от исходников. Сохранить зашифрованный файл ключа в резервной копии и пароль в менеджере паролей. Не передавать эти файлы другому ИИ.

GitHub Actions → Build APK → Run workflow. Для подписанной сборки владелец рабочего репозитория один раз настраивает два Actions Secrets: AGORA_DEV_STORE_B64 — содержимое PKCS12 в Base64, AGORA_DEV_STORE_PASSWORD — пароль. В рабочем репозитории сценарий сверяет сертификат до сборки. Запуски pull_request не получают ключ. Секреты в удалённом репозитории ещё не настроены. Локально Gradle принимает путь AGORA_DEV_SIGNING_STORE и пароль AGORA_DEV_SIGNING_PASSWORD из окружения и параметр -PagoraDevelopmentInstall=true.

## Начальная поддержка Git в Linux

Интерфейс и ядро до добавления Git скомпилировались задачей :app:compileFdroidReleaseKotlin. Для проекта добавлены конкретные команды Git через существующие ProotProcessRunner и SandboxProcessRunner: init, status, diff, diff --cached, branch, log, add -A и commit -m. В гостевой домашний каталог монтируется папка выбранного проекта, общий пользовательский каталог Android в этот запуск не передаётся. Это ограничение путей на уровне приложения. Гость использует штатный rootfs, системной изоляции между программами нет. Для Git требуется предварительно установить Linux и пакет git в настройках Agora. Команда ИИ, меняющая Git, запрашивает разовое разрешение. Ручной вызов показывает вывод и код завершения. Остановка прерывает корутину штатного исполнителя. Проверка на физическом телефоне предстоит. Полноценный PTY, сетевой GitHub и произвольная установка пакетов агентом остаются отдельным этапом. Последний ранее сохранённый коммит f4e5e53d.

## Привязка GitHub

Добавлены ProjectGitHub.kt и GitHubBindingDialog.kt. Панель, ProjectPanel и DeveloperTools используют одну привязку на проект. При вводе токена проверяется ответ GitHub, шифротекст сохраняется отдельно от дерева исходников. При отказе Android Keystore операция завершается без сохранения. project_github получает сведения о репозитории и до пяти запусков build.yml. Запуск сборки требует подтверждения с именем репозитория и ветки, проверки цифрового ID и запрета архивного репозитория и основной ветки. Получение HTTP-ответа о приёме запуска не доказывает успех сборки. Обновить GitHub или сборку на панели можно кнопкой обновления. Проверка с персональным токеном и телефоном ещё не выполнена. Clone, push, PR, получение APK из панели и полноценный PTY пока не реализованы. Предыдущий коммит d3dca354.

## Контрольная точка 11.12.2026 — подготовка первой сборки

Рабочая копия получена из предоставленного владельцем Agora-Developer-Recovered-Full.zip. Все три входных ZIP успешно прошли проверку CRC. База исходников исходного проекта: 0e81af033e130d2bdd3e35d9ac829aa02a008a5f; ранее используемая база архива: d051d76e9c7666212d1001e5154008f7279a18f0. Перед переносом на GitHub необходимо сверить импортированный исходный коммит, не перезаписывать неизвестные изменения. Agora-Backup не изменялся.

Изменены .github/workflows/build.yml (проверка постоянного ключа до сборки нативных зависимостей, проверка SHA-256 сертификата итогового APK), .gitignore (защита от случайного добавления файлов подписи), этот документ и development/checkpoint/Stage1Smoke.kt (самостоятельный JVM smoke-тест). Настройки подписи в Gradle оставлены прежними. Ключ PKCS12 проверен локально: пароль подходит, сертификат соответствует зафиксированному отпечатку. Секреты не помещены в ZIP.

Результаты текущей проверки: 10/10 независимых JVM smoke-тестов на реальных DeveloperWorkspace.kt и WorkspacePresentation.kt, компиляция этих двух файлов Kotlin/JVM 1.9.0 и Java 21 успешна. Проверены запись, версии, защита путей, Unicode, импорт ZIP, отклонение обхода путей, реальные локальные команды, владельцы панели, допуск команд и лимит вывода. Это не повторный запуск оригинального JUnit-набора. Проверка 1811 Kotlin-файлов по лимиту 800 строк не обнаружила превышений до добавления smoke-теста (его размер также менее 800 строк). YAML сценария разобран, shell-синтаксис команд сборки проверен Bash -n. Сценарий GitHub Actions ещё не запускался. Здесь нет Android SDK, Gradle и доступа к загрузке зависимостей Maven; Android-компиляция, инструментальные тесты и проверка телефона не выполнены.

Воспроизведение JVM smoke-теста из корня проекта на Linux с Kotlin и Java:

```sh
kotlinc app/src/main/java/com/newoether/agora/developer/DeveloperWorkspace.kt app/src/main/java/com/newoether/agora/ui/workspacepanel/WorkspacePresentation.kt development/checkpoint/Stage1Smoke.kt -include-runtime -d /tmp/agora-stage1-smoke.jar
java -jar /tmp/agora-stage1-smoke.jar
```

Ограничения, обнаруженные при аудите: ZIP-импорт принимает до 40 МиБ сжатых данных, до 4096 записей и 32 МиБ распакованных файлов; полный архив Agora не помещается. Не расширять лимиты без проверок свободного места и защиты от распаковки чрезмерных объёмов. Git-клонирование/push/PR, скачивание APK через панель и полноценный PTY ещё не реализованы. Приоритет — первая подписанная сборка, затем расширение возможностей.

Удалённый Agora-Development на момент проверки возвращает HTTP 404. Нужно создать/импортировать отдельный приватный репозиторий и дать подключению ChatGPT доступ, затем настроить AGORA_DEV_STORE_B64 и AGORA_DEV_STORE_PASSWORD. Запускать сборку только в рабочем репозитории. Патч не переносит резервные workflows и не заменяет .gitmodules: исходный Git-репозиторий должен сохранить исходные gitlink submodule и их версии. Архив ZIP содержит развёрнутые исходники submodule, но не историю Git. Нельзя накладывать патч вслепую на более новую базу.


## CI Developer, 11.12.2026 — исправление двух тестов

Импорт в публичный Agora-Development, ветка developer/stage1, завершён. Базовый CI run 48681038692: 4615 тестов, 4608 пройдено, 2 ошибки, 5 пропущено; выпуск APK не запускался. Имена двух секретов подписи добавлены владельцем; их содержимое и итоговая подпись CI ещё не проверены.

ChatDrawerContentTest: проверка обновлена на три навигационные кнопки вместо двух, сохранены 46 dp, геометрия Tasks/Remote и порядок, добавлена отдельная проверка очистки фокуса, открытия и закрытия меню для каждой кнопки. UI не изменён. PhonePermissionBackendTest: исходный тайм-аут 35000 мс и закрытие дескриптора не изменены; добавлен внутренний параметр фабрики InputStream с прежним Android-потоком по умолчанию. Тест использует реальное блокирующее чтение с синхронизацией, проверяет отсутствие раннего тайм-аута, код device_timeout, одно закрытие и разблокировку чтения. Причина ClassCastException требует подтверждения отчётом/повторным запуском; новый тест устраняет зависимость от mockkConstructor в рабочем потоке. Тесты не отключены. Повторный Android CI необходим.


## CI Developer, 11.12.2026 — проверка подписи APK

Run 48684990620: все предусмотренные CI тесты (включая Play) прошли, сертификат ключа из GitHub Secrets совпал с ожидаемым, sherpa-onnx и PRoot собраны, assembleFdroidRelease успешно выполнен. Финальная проверка подписи завершилась кодом 1 без вывода фактического сертификата APK; точная первопричина пока не подтверждена. Публикация APK не выполнена.

Исправление: SDK Build Tools 36.0.0 установлен явно; Gradle получает явное значение agoraDevelopmentInstall; проверка ровно одного APK, его криптографической подписи и единственного сертификата через API ApkVerifier вместо grep по выводу CLI, вывод фактического SHA-256, проверка applicationId com.newoether.agora.development. Ожидаемый отпечаток не изменён. Проверки PRoot и все тесты сохранены. Публикация только после успешных проверок. Новый CI необходим; Android SDK здесь отсутствует.


## Stage 2 — расширение GitHub-инструмента локального ИИ

Отдельная ветка developer/stage2 от fd92c694, Stage 1 не изменён. Добавлены реальные REST-операции через существующий зашифрованный токен: account, repositories (пагинация), создание приватного репозитория с начальным коммитом после подтверждения имени и аккаунта, branches, workflows, runs, jobs, artifacts, постраничное чтение логов, выбор workflow по ID для dispatch. Новый репозиторий нужно явно привязать через UI; автоматической смены привязки нет. Защита архива и основной ветки сохранена. Токен не передаётся по redirect и не выводится в модель. Добавлены тесты проверки имени и адреса загрузки логов. API требует соответствующих прав токена; ошибки HTTP возвращаются явно. Android CI и реальные операции с тестовым GitHub-аккаунтом ещё не подтверждены. Clone/push/pull, загрузка APK, произвольный терминал и агентный цикл остаются следующими задачами.


### Stage 2 — проектный Linux-терминал

Добавлен отдельный инструмент project_shell: произвольный shell-скрипт в каталоге проекта PRoot, разовое явное подтверждение каждой команды (без использования глобального доверия shell), ограничение 64 КиБ и тайм-аут 1–120 секунд, потоковый вывод и реальный exit code. Используется штатный SandboxProcessRunner, блокировка rootfs и существующая отмена. Токен GitHub не передаётся в команду. Play-вариант возвращает отсутствие Linux. PRoot не является границей безопасности: гостевой rootfs общий; запускать только доверенный код. Полноценный интерактивный PTY и длительные задания ещё не реализованы. Добавлены тесты проверки лимитов и допуска вызова. Требуется CI и проверка на устройстве.


### Stage 2 — GitHub remote changes

Добавлены create_branch из точного SHA коммита, remote_read (постраничный UTF-8, blob SHA), publish_file (реальный коммит одного локального UTF-8 файла через Contents API с локальной ревизией и ожидаемым удалённым SHA), pull_request (без merge). Все изменения требуют разового подтверждения; публикация файла дополнительно показывает точный снимок текста. Основная ветка и Agora-Backup защищены. Секреты остаются в Android HTTP-клиенте. Это не полноценный git push/clone: не поддерживает бинарные файлы, удаление и атомарный многофайловый коммит; лимит 256 КиБ. Проверка на GitHub с пользовательским токеном и Android CI ещё не выполнены. Тесты валидации добавлены.


## Stage 3 — получение APK и ручной терминал

Подготовлена отдельная ветка work/stage3 от c7a8e9a; текущие сборки Stage 1/2 не прерываются. Добавлены download_apk для агента с подтверждением, список артефактов успешного запуска в панели Build и экспорт APK через Android FileProvider. Проверяются точные ID репозитория, запуска и артефакта, успешный статус, срок хранения, размер, SHA-256 архива из GitHub, CRC, отсутствие опасных путей и наличие ровно одного APK с AndroidManifest.xml; публикация атомарная. ZIP и APK ограничены 256 МиБ каждый. Сама подпись APK этим загрузчиком не проверяется; установка не выполняется автоматически. Ручной терминал при установленном Linux теперь использует проектный shell; результаты project_shell также отображаются в панели. Добавлены тесты загрузчика. Нужна проверка Android CI и реального токена/телефона. Полный authenticated clone/pull/push, PTY и длительный агентный цикл остаются открытыми.


### Stage 3 — импорт исходников GitHub и быстрый CI

Добавлен import_snapshot: после явного подтверждения импорт ZIP строго указанного SHA коммита в пустой проект. Загрузка через REST zipball с отдельным HTTPS codeload.github.com redirect без Authorization; проверка SHA ответа Git API, существующие проверки CRC/путей и атомарная публикация. Удаляется ровно один общий корневой каталог; сохраняются лимиты 40 МиБ ZIP, 32 МиБ распакованных данных, 4 МиБ на файл, 4096 записей. Это снимок исходников без .git и подмодулей, не полноценный clone. Добавлены тесты. Отдельный workflow developer-focused запускает только тесты пакета developer и проверку Kotlin-размера, без сборки APK и доступа к ключу подписи. Полный CI остаётся обязательным для релиза.


### Stage 3 — навигация рабочего пространства

Рабочее пространство остаётся второй страницей существующего HorizontalPager справа от чата. Закрытое боковое меню захватывает свайп только в левой краевой зоне 24dp; центральный свайп передан pager, при открытом меню pager блокируется через фактический drawerProgress. Кнопка Terminal в чате и Back сохранены, общий ChatViewModel не заменён. В верхних вкладках добавлены иконки Терминал, GitHub (Octicons MIT), Файлы, Задачи, Сборка; используются существующие цвета темы. Управление проектами перенесено в компактную кнопку шапки вместо отдельной строки. Focused CI расширен тестами workspace и drawer. Физические жесты, раскладка на Redmi и переход во время работающего ИИ требуют проверки на устройстве.


## Объединённая сборка Developer 2.3.4-dev.2 (39)

Stage 1 run 48695932499: полный CI, подпись, PRoot и публикация APK успешны. Владелец показал установку отдельного пакета 2.3.4-dev.1 (38) на устройстве. Google Play Protect первоначально блокировал установку; причина не подтверждена. Stage 2 повторный запуск 48698797724: unit tests success, выпуск APK ещё выполняется. Focused Stage 3 runs 48700382258 и 48704282725 успешны, включая тесты Developer, drawer/workspace и компиляцию Play. Ветка developer/stage3 содержит все изменения work/stage3, developer/stage2 и stage1 в единой истории. Версия Developer 39, название Agora Developer, прежний applicationId и ключ; оригинальная версия 37/2.3.4 и локализованное название Agora не изменены. Требуется полный CI, проверка финального APK и обновление на устройстве. Физические жесты, токен, модель, импорт, shell и GitHub Actions ещё не подтверждены на смартфоне.


## Оптимизация CI — разделение разработки и выпуска

Новые изменения ведутся в постоянной ветке work/fast-ci (или work/**): автоматически выполняются только focused Developer/Workspace/Drawer тесты, проверка размера Kotlin и компиляция Play. Gradle build cache включён, запись кэша разрешена для рабочей ветки. Полный Build APK запускается на master и специально выделенной постоянной ветке developer/release либо вручную (workflow_dispatch); обычные рабочие коммиты больше не запускают полную сборку. Для выпуска сохранены все исходные тестовые задачи, подпись, проверка applicationId и комплектности PRoot. Тестовые задачи используют Gradle build cache по входным данным; подпись и итоговый APK не кэшируются этим изменением. На developer/release повторно используется только source-built Sherpa AAR с точным ключом по скрипту сборки, версиями зависимостей, NDK, JDK и образом раннера; SHA-256 и ZIP/ABI проверяются до использования. Несовпадение или отсутствие кэша приводит к обычной сборке из источников. Кэш сохраняется после успешного выпуска; без restore-keys и без секретов. Первый выпуск на новой ветке заполнит кэш; фактическое ускорение нужно измерить после следующего выпуска. Stage 3 run 48706423323 не прерывается. Новый процесс не делает сокращённые тесты заменой полного релизного контроля.


## Интеграция Astra Git, 11.12.2026

Astra сохранила восемь коммитов от 071c4b61 до 14fe7ba1: Android smart HTTP, настоящие clone/pull/push выбранной ветки, без PAT в гостевом процессе, UI/инструменты, локальные тесты Git protocol. Код перенесён в историю work/fast-ci, без повторного запуска release. Тесты Astra не выполнялись; независимый targeted CI обязателен. Добавлены проверки смены привязки, опасной локальной конфигурации, alternates, staging и неоднозначного результата push. Проверить устройство и безопасность: PRoot не строгая изоляция; pack checksum не доказывает, что в pack нет лишних объектов, не заявлять защиту от злонамеренного guest. Полный clone всех refs, LFS, checkout подмодулей, аварийное восстановление pull остаются открытыми.


## Проверка dev.2 владельцем и корректировка интерфейса — 11.12.2026

Run 48706423323 SUCCESS, APK artifact 16485638670. Владелец показал обновлённый экран Developer с пятью иконками и пустым проектом, боковую шторку. Это подтверждает установку и визуальное отображение, не работу Git или физического свайпа. По запросу владельца удалена дублирующая кнопка «Разработка» из левой шторки (свайп и кнопка чата сохранены). Горизонтальный LazyRow заменён пятью равными адаптивными вкладками в одной строке; при очень узком экране или увеличенном шрифте подписи могут сокращаться, иконки и выбор доступны. Геометрия Tasks/Remote и проверка фокуса сохранены, тест шторки отражает две оставшиеся кнопки. Проверка нового UI на устройстве ещё нужна. Для следующей задачи Astra выделяется отдельная ветка work/astra-terminal без авто-CI. Git-интеграция ещё проверяется, dev.2 не содержит её.

## Независимый аудит Git — 11.12.2026

База 69165f02: focused CI 48714004142 SUCCESS подтверждён через API. Ветка work/astra-git полностью входит в work/fast-ci. При чтении ProjectGitHub/ProjectGitTransfer обнаружено отсутствие повторной проверки привязки после загрузки pack для clone/pull. Общая проверка теперь применяется непосредственно перед финальным вызовом Git для clone/pull/push: сравнение зашифрованной привязки, повторная проверка ID/имени репозитория, повторная проверка default branch для pull/push, повторная проверка привязки после HTTP, проверка отмены. Это уменьшает окно устаревшего разрешения, но не делает проверку и локальный/удалённый Git атомарными; пользователь не должен менять привязку во время операции. Код ещё не проверен новым CI. Ветка терминала не изменена.

### Сценарий приёмки Git и локального ИИ на устройстве (пока не выполнен)

1. Использовать только новый тестовый репозиторий и отдельную ветку dev, с исходным текстовым и бинарным файлом, установленным Linux/rootfs и git. Не использовать Agora-Backup или master. Ввести PAT через UI привязки, не в чат. Проверить account/repository/branch_tip и записать фактические ID/SHA.
2. В пустом проекте выполнить clone dev с подтверждённым SHA; проверить git status, git log, совпадение HEAD и содержимого обоих файлов. Отдельно проверить отказ при непустом проекте и при отказе пользователя.
3. Изменить файл через project_write с правильной ревизией, выполнить git add/commit, запросить branch_tip, подтвердить push с локальным и удалённым SHA. Сверить HEAD ветки на GitHub. Проверить, что устаревший remote SHA не разрешает push.
4. Сделать второй коммит в dev на GitHub; pull с точными SHA, сверить HEAD и файл. Проверить отказ при dirty tree и расходящихся историях; при смене привязки во время передачи операция должна отклоняться, если смена произошла до повторной проверки. Отдельно проверить отказ при отмене и при недостаточных правах. Не повторять неоднозначный push до проверки remote SHA.
5. Затем повторить шаги 1–4 через локальную GGUF-модель, подтвердить фактические tool calls и реальные результаты. Зафиксировать модель/шаблон, Android-версию, SHA, результаты и ограничения. Отдельно проверить workflow_dispatch и результат Actions до скачивания APK. Полный сценарий до APK ещё не доказан.

## Интеграция терминала Astra — 11.12.2026

Ветка work/terminal-integration объединяет точные коммиты d7af840 (Git-аудит) и 17cf402d (пять сохранённых инкрементов Astra). В существующей вкладке Терминал ProjectTerminalPanel заменяет прежнюю UI-корутину на process-shared SandboxManager: запуск длительной команды, выбор PTY, тайм-аут 1–1440 минут, история с пагинацией, реальное состояние и exit code, остановка, объединённый журнал с абсолютными смещениями и просмотром более ранних страниц, ввод/Enter, Ctrl-C/Ctrl-D и размер PTY. Ввод разрешён только после pty_ready для пользовательского задания. Навигация прекращает наблюдение, но не останавливает уже принятое задание. Play показывает отсутствие возможности. Старые project_shell/project_command результаты остаются в чате, не выдаются за сохранённые задания. TERM=dumb; полноэкранный ANSI-эмулятор не реализован. Новый UI и backend ещё не проверены компиляцией, CI или смартфоном. Не выпускать APK до проверок. Ветка Astra не изменена.

### Целевые проверки терминала

Добавлены исходники ProjectTerminalTest (реальная shell-команда на Linux, exit code, принадлежность проекта/агента, отмена очереди, восстановление, UTF-8 и абсолютные смещения, фильтр известных секретов) и host Python PTY-тест (isatty, foreground process group, stdin, resize, exit code). Focused workflow включает новые тесты и существующий SandboxJobStoreTest. Host PTY не подтверждает работу через Android/PRoot. Исправлена навигация ранних страниц при попадании смещения в середину UTF-8 символа. Старые данные не удалены. Результат нового CI пока не подтверждён.

## Переключатель рабочего пространства — 11.12.2026

По срочному заданию владельца добавлен пункт меню чата «Подключить рабочую область / Отключить рабочую область». Настройка хранится в приватном каталоге устройства, по умолчанию подключено (сохранение прежнего поведения). При отключении pager имеет одну страницу, скрыта иконка перехода, свайп недоступен. DeveloperTools не выдаёт определения project_* и отклоняет новые вызовы, повторно проверяет режим после подтверждения мутаций. Уже принятые фоновые задания не останавливаются; для управления снова подключить workspace. Файлы, токен, история и чат не удаляются. Настройка не отключает обычные не-проектные инструменты чата и не является атомарной отменой уже выполняющегося tool call. Добавлены тесты сохранения режима. Новый код ещё не подтверждён CI. Ранее терминальный CI 48720170155 SUCCESS на 1665a19.

## Уточнение интерфейса владельцем — 11.12.2026

Переключатель рабочей области перенесён из меню в круглую кнопку верхней панели с иконкой терминала: зелёная при подключённой области, серая при отключённой. Состояние отражает сохранённую настройку, доступность инструментария и рабочего экрана. В меню оставлен отдельный переход в подключённую область для доступности и режима без анимаций. Левая шторка теперь распознаёт свайп вправо из центральной области чата, не захватывая свайпы влево к правому workspace и вертикальную прокрутку; при открытой шторке её прежний drag и блокировка pager сохраняются. Добавлен тест классификации направлений, сохранены проверки старой шторки. Предыдущий focused CI 48721963694 SUCCESS на c7d0529. Новый UI требует focused CI и ручной проверки свайпов на Android. Не утверждать, что жесты уже проверены на устройстве.

## Цикл локальной разработки — 11.12.2026

Используется существующий GenerationManager, реальный native tool protocol и сохранение каждого tool round в Room. Для проектных разговоров добавлен предел 32 раунда на Run (не 32 отдельных вызова; в раунде возможны несколько инструментов). По достижении предела результат сохраняется и сообщается необходимость продолжить новым запросом. Несовместимый GGUF при предложенных project_* инструментах больше не переходит молча в plain chat. project_terminal.wait наблюдает существующее задание до 10 секунд, без повторного запуска. Статусы queued/running/failed/cancelled отображаются по реальному результату. GitHub Actions: подтверждение ветки и SHA до dispatch, повторная проверка привязки и SHA, фильтрация runs по workflow/ветке/SHA, точный run_id со сверкой SHA, необязательная сверка SHA при загрузке APK; accepted не означает success. GitHub dispatch по ref не атомарен со сверкой SHA — проверять фактический head_sha запуска, не повторять неопределённые мутации. Добавлены тесты статусов. Это ограниченный многошаговый цикл с ручными подтверждениями и продолжением после остановки, не доказанная полностью автономная работа или автоматическое восстановление незавершённого Run. Длительные сборки наблюдаются отдельными запросами. Реальная модель/Android ещё не проверены. Новый CI не подтверждён.

## Подготовка dev.3 (40)

От 4fbc8e7 подготовлен release-prep/dev3: только versionCode 40, versionName 2.3.4-dev.3 для Developer и эта запись. Обычная версия, applicationId, сертификат и проверки не изменены. Ветка подготовки не запускает сборку. После SUCCESS текущего focused CI 48724845201 проверить, что подготовленный коммит остаётся актуальным; только затем опубликовать его в developer/release для одного полного CI. При изменениях кода подготовить релиз от нового проверенного HEAD. На устройстве пока можно импортировать GGUF и проверить обычный чат на dev.2, но новые Git/PTy/workspace/agent функции проверять только после установки dev.3.

## Исправление локализаций dev.3

Релизный CI 48726850205 остановился на SettingsResourceContractTest.localizedStringKeysMatchDefaultResources: 4638 тестов, 1 failed, 5 skipped; сборка APK не началась. Новые 18 строк терминала и 4 строки переключателя присутствовали только в values и values-ru. Добавлены соответствующие переводы в 10 остальных локалях (ar, de, es, fr, ja, ko, pt-rBR, vi, zh, zh-rTW), проверены точное совпадение имён и позиционных форматных параметров новых строк. Тест и CI не изменены. Новый релизный запуск должен подтвердить исправление; versionCode, ключ и applicationId прежние.

## Вторая ошибка локализаций dev.3

CI 48729534658 повторно провалил SettingsResourceContractTest (4638 тестов, 1 failed, 5 skipped). Предыдущее исправление было неполным: не учтены 8 ключей astra_git.xml. Сверены полные деревья ресурсов последнего успешного полного CI (87e30f8) и текущего релиза: все 278 старых XML неизменны, добавлены только 26 файлов трёх групп; с новыми 10 astra_git.xml получено 36 добавленных файлов. Проверены одинаковые 30 новых ключей и позиционные параметры форматирования во всех 11 локалях. Добавлен ранний Python preflight полного контракта строк перед Gradle в обоих CI, оригинальный JUnit тест сохранён. Никаких изменений Kotlin, подписи или версии. Новый CI должен подтвердить результат.

## Project permissions — device acceptance follow-up

Owner confirmed local GGUF tool calls, file write/read, and project_shell on dev.3. First write required explicit expected=new; model quality remains a limitation. Added per-project one-hour in-memory grants: Manual (default), Trusted (file writes and restricted local Git, branch-scoped clone/pull), Autonomous (also arbitrary PRoot shell/terminal, push, Actions and APK downloads when explicitly scoped). Remote grant requires same private GitHub binding identity and branch, excludes default/archive; creation, PR and direct publish retain individual approvals. Shared guest is NOT strict isolation; explicit warning before grant. Changing/rebinding/restarting or expiry revokes future auto-approval, already accepted jobs may continue. All 12 resource directories receive identical new keys. Unit tests added; device and CI verification pending. No new release APK yet.

Permission follow-up: workspace disconnect revokes all temporary grants; warning shown for both trusted and autonomous modes because Git configuration may execute code. Executor-level tests cover authorized names, unchanged file revision protection, default/manual approval, trusted shell rejection, autonomous shell execution, and revocation on disconnect.

## dev.4 authorization and permissions

Includes verified permission branch d83b379, revision preflight before write confirmation, improved GitHub dialog with repository listing and official fine-grained token template (contents/actions/workflows/pull_requests write, 30 days). GitHub App device-flow client implemented; requires a real registered GitHub App with device flow enabled and repository installation, public client ID in repository Actions variable AGORA_GITHUB_CLIENT_ID. No registration action available through connector; no borrowed client ID, secret, or fake sign-in. Without configuration only the prefilled PAT path is shown; users still select repository, generate and paste token. App user tokens may expire; refresh not implemented; reauthenticate. Tokens encrypted via existing binding, no model/shell access. Same package and signing, versionCode 41. All 12 resource directories receive identical keys. Tests added, full release CI required. Codespaces remote interactive terminal not included. Device test of GitHub still pending.

Release review: repository pagination follows next_page and preserves previous-page navigation; revoked grant test uses a genuinely new file so stale revision rejection is not confused with manual approval. No new APK yet.

## GitHub login without manually creating tokens

Dev.4 CI 48751194467 failed during AGP configuration (`defaultConfig contains custom resource values, but the feature is disabled`); removed the external client-ID resource and build variable. New default login uses the documented GitHub App manifest registration flow: one-time user-owned private app, loopback-only browser handoff with random path/state, explicit GitHub approval and installation, encrypted RSA private key stored in no-backup directory. Installation tokens minted automatically per operation and scoped to the bound repository ID; metadata-only token for listing. Legacy PAT remains optional. App installation auth cannot create personal repositories; create on GitHub and add access (PAT mode retains old capability). No Codespaces. App registration, browser redirects and real installation-token GitHub actions not yet device-verified. Existing scope guards, signing, versionCode 41 retained. Added manifest, callback and RSA JWT tests. Focused CI before next full release.

Browser registration follow-up: bind and serve the loopback socket off the UI thread, refresh repository choices automatically when returning from GitHub, restore existing project binding on entry, sanitize token parser errors and test the actual token request scopes with a fake transport. No live GitHub registration verified yet.

## GitHub login focused CI repair

Run 48753069048 compiled the code and passed locale preflight and host PTY but failed 4/90 tests. Downloaded exact XML reports (artifact 16504512674): all four failures are Android org.json.JSONObject.put/optString not mocked, not assertions about OAuth, JWT or repository scopes. Apply the repository's existing Robolectric runner/SDK 35/plain Application to both GitHub JSON test classes. All original assertions remain; production code unchanged. New focused CI must confirm before release; live registration not yet verified.

## Intermediate APK workflow (owner policy)

Implemented the fast developer release path: pushes to developer/release skip full unit test job, while locale validation, native compilation, package/signature verification and PRoot checks remain. Stable/master and pull request builds retain the existing full-test gate. Manual dispatch defaults to full tests; an explicitly selected fast dispatch is allowed only on developer/release. Failed or cancelled tests never count as success. All Astra branches work/astra-* excluded from automatic focused checks after integration; the current branch dev/parallel-tools does not match automatic CI. Existing dev.4 run untouched. No tests, builds or CI launched for these changes. Workflow unverified until the next authorized build.

## Personal repository creation with GitHub App

Implement POST /user/repos using an installation token only when installation account is a personal User and existing installation grants Repository creation (preferred) or Administration write. Current GitHub REST docs explicitly list installation access tokens for this endpoint (https://docs.github.com/en/rest/repos/repos#create-a-repository-for-the-authenticated-user). No automatic broadening of permissions, no PAT demanded. Token requested with only granted creation permission; fresh account/permission and binding checks immediately before mutation; explicit owner approval preserved. Return actual ID, name, private flag and default branch only after response validation; no automatic retry or auto-binding. Existing dev.4 installations without creation permission require adding the permission on GitHub or browser creation; exact live endpoint and permission support not verified. Legacy token creation also rechecks binding/account and verifies returned owner. No tests or builds run.

## ANSI terminal screen

Added bounded ANSI screen projection for PTY jobs (primary/alternate buffers, cursor, scroll regions, insert/delete/erase, common VT controls, SGR 16/256/RGB colors, basic wide/combining characters). Dedicated Compose view replays retained UTF-8 output by absolute byte offsets, then follows new output, marks truncation, and preserves raw journal mode. Added escape/tab/arrows/backspace/enter controls and live resize. TERM=ansi, not xterm. Not a complete ANSI/VT emulator: no DSR/DA response handling, mouse, full grapheme or resize-history replay; no claims of full compatibility. No test, build or CI run.

## Codespaces remote PTY

User-facing Codespaces selector uses official GitHub CLI list/view and gh codespace ssh in existing project PTY (https://cli.github.com/manual/gh_codespace_list; https://cli.github.com/manual/gh_codespace_ssh). Explicit selection, account ID and repository ID verification through gh api, fresh view and binding checks. SSH prompts/host verification retained; no private Agora credentials handed to Linux. Browser fallback. Requires a guest-installed gh/OpenSSH, separate already-authorized personal CLI account with Codespaces permission, and SSH-capable Codespace; not automatically configured, cannot guarantee guest credential isolation, SSH may consume paid quota, disconnect does not stop cloud VM. UI-owned terminal only; remote agent tool and automatic Codespace creation not implemented. No CI, compilation or tests run.

## Combined dev.5 development candidate

Merged Astra autonomy head faaeef0d476cae6992b4c7a97fcb86c588f4174c and parallel tools head 8fc41935966f96ce842a70f3ce5007000ab4cb4d with both parents; copied Astra's 15 non-overlapping files by exact Git blob identity. The sole overlap is the focused CI workflow: retained the broader exclusion of all work/astra-* branches. No source reconciliation needed beyond that workflow. Existing dev.4 release remains untouched. Version bump deferred until packaging. No tests, compilation or build started; combined candidate is not yet verified. Astra task recovery, pause/stop/resume, loop protection and multi-task journal are described in ASTRA_AUTONOMY_PROGRESS.md.

## dev.5 callback repair and fast packaging

Device dev.4 reproduced browser redirect to local HTTP then Invalid request and a waiting dialog. Exact rejected request was not captured; likely candidates include missing state or oversized/non-ASCII browser headers. Kept strict loopback Host, unique independent callback path, exact matching route and mandatory rejection of conflicting state, duplicate query keys and invalid codes. Accept omitted state only on the secret one-time callback path after registration page submission. Handle realistic bounded headers and same-host absolute HTTP targets; reject malformed callback with immediate stage-specific error instead of indefinite progress. Exchange credentials only with fixed GitHub API; no secret logging. No broadened default app permissions. Previous uncompleted app registration may remain on GitHub; do not auto-delete. Added source assertions for missing/conflicting state (not executed). Dev.5 versionCode 42, original package/signature retained. Includes Astra autonomy merge and all parallel tools. Fast packaging will skip full test suite on developer/release push; no new tests initiated. Real registration on device still required. Exact callback diagnosis remains unconfirmed.

## dev.6: physical device Git staging repair

Device dev.5 confirms automatic GitHub App registration, installation on private Agora-Test, repository discovery and saved binding, remote main branch SHA b538631868cf349905d8eff58ea969e7e0468e30. Clone confirmation rejected with Invalid Git staging directory. This is emitted before fetch by ProjectGitTransfer's canonical-versus-absolute parent guard. Likely Android trusted base alias (/data/user/0 vs /data/data); actual device paths not captured. Canonicalize only OS-provided private base, then create/validate each child without following symlinks, require exact project staging parent and real operation directory at both transfer and PRoot boundary. No weakening of child path guards, no deletion of workspace data. Existing Test contains test.txt; clone must use an empty project, now preflight checks before remote transfer, localized message. Git dialog loads remote default branch automatically and explains missing local HEAD. Extend opaque GitHub credential limit to 4096 visible ASCII across bind, app token grant, device login, REST and smart HTTP; new ~520-character ghs_ format compatible with validation, actual stateless token not yet exercised. Existing encrypted connection retained. Dev.6 versionCode 43, unchanged signing/package. Added regression source assertions, not executed. No tests initiated. Fast APK packaging only when promoted.

## Next development: credential redaction

GitHub's documented stateless installation format uses dots: https://github.blog/changelog/2026-05-15-github-app-installation-tokens-per-request-override-header/. Previous streaming filter stopped at the first dot; diagnostic regex matched only a prefix. Both corrected, including split chunks, and remote GitHub build logs now use the same terminal secret filter in addition to exact token replacement. This does not sanitize historical logs already written; no automatic deletion. Other unknown encodings are not claimed covered. Regression assertions added, not run. No override header required or introduced; transition header was temporary. No new CI, compilation or APK; dev.6 unchanged.

Remote log pagination hardened: scan from beginning through exact-value and prefix streaming filters, expose only sanitized-character offsets, cap raw scan to 8 million UTF-16 characters and page output to 16384; no whole-log buffer. Prevent suffix exposure when a page begins inside a recognized credential. A partial candidate at the raw limit is withheld. Previously saved raw offsets must be reset to zero for the new contract. No tests or CI run.

## Terminal mode refinement

Added DEC G0/G1 line drawing, programmable tab stops, application cursor and bracketed paste modes. ANSI view reports modes only after replay catches up and when retained log is complete; raw mode uses default keys. Input can send text without Enter, or explicit text+Enter, bounded to 4080 UTF-8 bytes before framing, control characters excluded from text field. Added Home/End/PageUp/PageDown/Delete. This remains a bounded ANSI subset; DSR/DA live replies, full grapheme handling and mouse support remain absent. No automatic PTY writes during historical replay. Regression source added, not run; no new CI or build.

## Repository creation least privilege

New private app manifests request the dedicated Repository creation permission (write), not Administration. Official GitHub documentation: https://docs.github.com/en/apps/creating-github-apps/registering-a-github-app/choosing-permissions-for-a-github-app and https://docs.github.com/en/rest/authentication/permissions-required-for-github-apps. GitHub automatically grants access to repositories created by this permission. Existing installations retain previously granted permissions and require owner approval for changes. Ordinary scoped project tokens now explicitly request only granted contents/actions/workflows/pull_requests plus read metadata, excluding repository_creation and administration; listing remains metadata-only. Creation remains explicit user-approved, private, owner-checked. The manifest key and live token minting need device validation; no automatic permissions expansion of existing installations. Updated source assertions only; no tests/build/CI run.

## Codespaces CLI onboarding

Added explicitly confirmed user-owned gh auth login --web --hostname github.com --git-protocol https --scopes codespace PTY, with an Android browser button to the official device login page and instructions to use the one-time code printed by gh. Official reference https://cli.github.com/manual/gh_auth_login. No app token injected, no automatic package installation. CLI config/HOME/XDG/git global config for built-in Codespaces operations are directed to /root within the guest, outside the project worktree, preventing the normal CLI credential file being accidentally committed. Old manually-created CLI credentials in project folders are not moved or deleted. Guest storage is not isolated; CLI OAuth may grant broad account access and may store credentials in plaintext if keyring unavailable, so a separate explicit warning and confirmation precede login. The current repository/account/Codespace identity is rechecked in the actual SSH job before exec, not only in the preview. The existing user-owned PTY restriction remains. No automatic creation of cloud VMs or agent remote tools. Need installed gh and ssh, network, user consent, and real device verification. Tests/build/CI not run.

## Device acceptance: clone metadata integrity repair

Lenovo Legion Y70 dev.6: GitHub App registration and private Agora-Test binding succeeded after browser refresh. Alpine 3.21 and Git 2.47.3 installed separately. Clone reported b538631868cf349905d8eff58ea969e7e0468e30; README.md readable, but Pull failed. git status returned fatal: bad object HEAD (128); git fsck --full exit 10 with missing blob, invalid refs and reflogs; .git/objects/pack contained .l2s.tmp_* and pack/idx/rev entries with Operation not permitted. Strongly implicates PRoot --link2symlink during relocation (https://github.com/termux/proot/issues/183). Use documented core.createObject=rename for built-in Git and persist for newly cloned repos (https://git-scm.com/docs/git-config.html). Rename mode lacks link-based no-overwrite check; retain strict pack indexing and integrity verification. Reject all symlinks, .l2s files and nonregular nodes in staged .git metadata (not worktree) before publication. Verify full fsck in staging and HEAD object, connectivity and status in fresh guest invocation after relocation. Failure retains published files and reports error; no automatic deletion or repair of old checkout. No tests/CI/APK run. Fix requires real-device confirmation. Next: new empty project, clone, git status, pull. Linux/Git onboarding still needs automation.


## dev.7 pre-integration static review

Found a malformed duplicated clone method tail in ProjectGitTransfer.kt on dev/next-tools. Reconstructed the single clone method tail, retained workspace.whileGitWrites, expected HEAD comparison, full pre-publication fsck, and status check; post-publication verification remains in ProotSandboxManager. Source repair commit a434ea6ca02cb945de7ebb471dc93621e784b6ea. No compilation, tests or APK launched. Astra completion must branch from dev/next-tools (not the older developer/release) after checking HEAD; do not overwrite Git integrity repair. Final integration needs real device clone/pull/commit/push, task recovery and APK artifact acceptance. No claim of working runtime until validated.


## dev.7 — Git relocation and workspace regression hardening

Astra completion was verified to have branched from 30822c01a10f87e898ce0c414e0a0205d2b5d5a6; do not modify that branch. On dev/next-tools:
- dfc7504c93aff8e42510369dbc0bbe73fb57d4dc: canonicalize only the trusted Android storage base in DeveloperWorkspace, so alias paths use the same Git mutation guard. Keep project-directory and child symlink rejection.
- 11c181e176aef124157f83017c3ce214fa5e5acf: add three regression source cases for alias lock sharing, .l2s/symlink rejection in Git metadata, and clone publication failure preserving the staged checkout and empty destination.
- d870060a63a855991fe58a42f0bd8de6e7cda543: replace post-relocation connectivity-only fsck with full object verification; require clean status.
- 400acebdcd4ccc947ed5c90aa49233a05871ae7e: require clean status before clone publication, with the existing full fsck and approved HEAD check.

The stronger post-relocation check can take longer and remains bounded by the existing 120-second command timeout. It may reject a larger or problematic checkout rather than falsely report success. No tests, compilation or APK builds initiated. Static review only; run physical Android acceptance on a fresh empty project, then pull/commit/push and validate an actual APK with the local agent. Preserve preexisting signing/package and do not overwrite Astra's separate changes. 

Post-write diff review found an escaping error in the two shell-script edits (JavaScript replacement-string dollar sequence). Corrected both using literal replacement from the pre-edit source: 1ecda87ae89b6dd8f7563e3161b6b8f838bd370e and 8a464497cbb6a67d1e4f9849e3cf7dabefef14a8. Both fetched files exactly matched the intended source after correction. The earlier two intermediate commits must not be cherry-picked individually without their corrective commits. No build or test run.


## Parallel development checkpoint — owner requested documentation, 12 Dec 2026

ChatGPT's current Git/workspace hardening increment is saved; this is not a declaration of full application completion. At inspection Astra was 13 commits ahead and 8 behind dev/next-tools relative to common ancestor 30822c01a10f87e898ce0c414e0a0205d2b5d5a6. Astra is still working. One shared changed source file identified: DeveloperWorkspace.kt. Keep ChatGPT's trusted-base canonicalization and Git mutation guard together with Astra's descriptor-based APK snapshot/copy implementation; review the final diff and tests after both branches stop changing. Do not copy one entire version over the other. Astra journal records local Gradle tools, APK verification/export, Actions dispatch correlation, workflow preparation, output limits, retry after revision changes and task recovery; these are reported source changes, not verified runtime capabilities. No merge, version bump, build or test run at this checkpoint. Full release and physical device acceptance remain outstanding.


## dev.7 — Astra handoff and release integration

Owner confirmed Astra stopped. Merge parents: ChatGPT c07d72174ac6c6daa2519991d9cb4aa2a2e3bcb2, Astra f82d5263023cb96965e465f60ca0a29a35c595ae (18 Astra commits). Keep Astra tree and preserve ChatGPT's Git transfer checks, workspace tests and development history. Reconciled two shared files: DeveloperWorkspace retains canonical trusted storage base and Astra APK copying/starter functionality; ProotSandboxManager retains full post-relocation fsck and clean status checks and Astra package installation. Version 2.3.4-dev.7, code 44; original package/signing unchanged. Astra source includes local Gradle, starter project, dependency installation, APK validation/export, GitHub Actions tracking and task recovery. Compilation, tests and actual phone execution not yet verified. Owner authorized one fast APK release build, full test suite deferred before stable release. Do not claim APK is available until actual artifact is produced.


## dev.8 — device crash mitigation and local exit diagnostics

Owner video dev.7 shows the process disappearing immediately after sending a short prompt in a project chat with displayed context 256K. No Android exception report was available; memory pressure/native failure is a hypothesis, not a confirmed root cause. LocalProvider previously allocated native context from modelConfig.nCtx before applying the smaller request budget. Use effective request/model context for actual allocation; temporary Developer-only ceiling 8192 tokens, no stored settings or model files changed. The displayed configured budget may still be larger; this is a temporary stabilization restriction, not a hardware capacity benchmark. Added context unit-test source. Added visible local exit dialog on reopening the Developer app, using Android API 30+ ApplicationExitInfo (native crash, low memory, signal, ANR, Java crash) and sanitized Java stack frames from existing crash reporter. No network upload, no new permissions, no data reset. Android may have no retained exit record; the dialog cannot prove exact native cause. Version 2.3.4-dev.8 (45), existing package/signing. Compile and device tests not yet verified. Do not claim crash fixed until device retest.


## dev.9 — native SIGILL compatibility build

Physical device dev.8 reproduced NATIVE_CRASH (5), signal 4 SIGILL, RSS 2643432 KiB, Android API 37, timestamp 1797036474467. dev.8 context mitigation did not prevent the crash. The process executed an illegal instruction; the exact shared object and instruction are not established without a native tombstone. Source review: ggml CPU dynamic selection builds seven ARM variants and enables KleidiAI; JNI previously probes all backends. dev.9 Developer arm64 build explicitly loads only the existing ggml-cpu-android_armv8.0_1 library by its CMake target filename (no optimized variant fallback), disables KleidiAI and llamafile optimization, and records the backend name in Android logcat. Standard package selection remains unchanged. Upstream API and baseline variant: https://github.com/ggml-org/llama.cpp/blob/master/ggml/include/ggml-backend.h and https://github.com/ggml-org/llama.cpp/blob/master/ggml/src/CMakeLists.txt ; similar Android SIGILL report https://github.com/ggml-org/llama.cpp/issues/12393 . This is a conservative compatibility experiment; inference may be slower. Existing 8K temporary context cap and exit diagnostics retained to isolate the changed variable. Version 2.3.4-dev.9 (46), existing application ID and signing settings. Build and device acceptance not yet verified. If SIGILL recurs, obtain native tombstone and identify the actual library/instruction before further changes.

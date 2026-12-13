# PocketGravity IDE — Android AI IDE (по типу Antigravity)

Полноценный Android-проект на **Kotlin + Jetpack Compose**, реализующий автономного AI-агента с доступом к выбранной папке смартфона через **Storage Access Framework (SAF)** и **Gemini API (Function Calling)**.

## Возможности
- **Режим агента Full / Safe**: в режиме `Full` агент сам планирует шаги, читает файлы, применяет патчи и создаёт новые файлы до завершения задачи; при отключении автоподтверждения перед каждой записью показывается карточка с **Diff** и кнопками «Принять / Отклонить».
- **Инструменты агента**: `list_files`, `read_file`, `write_file`, `patch_file`, `delete_file`, `search_in_files`.
- **Доступ к папке (Folder)**: выбор любой рабочей директории на телефоне через системный `OpenDocumentTree` с сохранением прав доступа.
- **Просмотр дерева файлов** и встроенный просмотрщик кода.

## Как собрать APK

### Способ 1: Через GitHub Actions (без установки Android Studio на ПК)
1. Создайте новый репозиторий на GitHub и загрузите туда все файлы из этого архива (включая скрытую папку `.github/workflows/build-apk.yml`).
2. Перейдите во вкладку **Actions** в репозитории и запустите workflow **Build Debug APK** (или он запустится автоматически после `git push`).
3. После завершения сборки скачайте готовый `PocketGravity-debug-apk` из раздела **Artifacts** и установите APK на телефон.

### Способ 2: Через Android Studio на ПК
1. Откройте папку `PocketGravity` в **Android Studio** (версия Koala / Ladybug или новее, JDK 17).
2. Дождитесь завершения Gradle Sync.
3. В меню выберите **Build -> Build Bundle(s) / APK(s) -> Build APK(s)**.
4. Готовый файл появится в `app/build/outputs/apk/debug/app-debug.apk`.

### Способ 3: Из командной строки (если установлен Gradle / Android SDK)
```bash
gradle assembleDebug
```

## Первый запуск на телефоне
1. Получите бесплатный API-ключ в [Google AI Studio](https://aistudio.google.com/).
2. Откройте вкладку **Настройки**, вставьте **Gemini API Key** и сохраните.
3. Нажмите на иконку папки в правом верхнем углу и выберите рабочую папку с проектом.
4. Перейдите во вкладку **Агент** и дайте задачу, например: *«Изучи файлы в папке и создай подробный README.md»*.

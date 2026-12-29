# TopHub

Клиенты для общения с нейросетями через OpenAI-совместимые API: Android-приложение и настольный клиент для Windows.

Название TopHub — авторское имя проекта; внутри приложения можно подключить DeepSeek, OpenAI, OpenRouter и другие OpenAI-совместимые API со своими ключами.

## Что в репозитории

- `android/` — исходники Android-приложения (`ru.vltng.deepseek`, версия 7.1):
  - чаты, несколько провайдеров и ключей, выбор модели и загрузка списка моделей из API;
  - память и персонализация, тёмная и светлая темы;
  - вложения (фото, скриншоты, документы), баланс DeepSeek/OpenRouter;
  - голосовой ввод, голосовой чат с анимированным кругом, озвучка ответов;
  - повтор при лимите запросов и автосокращение контекста;
  - Quick Settings плитка не добавлялась (в Android-клиенте её нет).
- `pc/` — настольный клиент Windows на Python/tkinter:
  - `tophub_pc.py`, `run_tophub.bat`, `tophub_logo.png`, `README.txt`;
  - чаты, провайдеры, память, персонализация, темы, озвучка Windows, баланс, вложения, импорт старых чатов;
  - голосовой ввод и голосовой чат пока только в Android-версии.

## Ключи и приватность

В репозитории **нет API-ключей, паролей и личных данных**. Ключи вводятся пользователем в приложении и хранятся только на устройстве:

- Android: в настройках приложения (SharedPreferences / локальная SQLite-база);
- Windows: в `tophub_config.json` и `tophub_chat.db` рядом со скриптом (эти файлы исключены в `.gitignore`).

Ключ из приложения отправляется только на выбранный пользователем API-адрес.

## Сборка Android-версии

Нужны JDK 17+ и Android SDK с build-tools (например, 34.0.0) и платформой android-34.

```bash
cd android
aapt2 compile --dir res -o build/res.zip
aapt2 link -o build/base.apk -I $ANDROID_JAR --manifest AndroidManifest.xml build/res.zip --java gen --auto-add-overlay
javac -source 8 -target 8 -encoding UTF-8 -classpath $ANDROID_JAR -d build/classes $(find src gen -name '*.java')
d8 --lib $ANDROID_JAR --min-api 21 --output build $(find build/classes -name '*.class')
# затем объединить classes.dex с base.apk, resources.arsc сохранить без сжатия,
# выровнять zipalign и подписать своим keystore через apksigner
```

Исходный keystore намеренно не приложен — создайте свой:

```bash
keytool -genkeypair -keystore release.keystore -alias tophub -keyalg RSA -keysize 2048 -validity 10000
```

Приложение использует `minSdkVersion 21` (Android 5.0+) и `targetSdkVersion 34`.

## Запуск ПК-версии

1. Установить Python 3.8+ для Windows (с tkinter).
2. Запустить `pc/run_tophub.bat` или `python pc/tophub_pc.py`.
3. В настройках указать провайдера, базовый URL и API-ключ.

Подробности — в `pc/README.txt`.

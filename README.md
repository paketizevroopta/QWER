# QuestPad
1. Открой папку в Android Studio (Hedgehog+, JDK 17), Build > Build APK.
2. Установи APK на Quest 3: adb install app-debug.apk
3. На Quest должен быть установлен и запущен Shizuku (старт через Wireless ADB; после перезагрузки гарнитуры запускать заново).
4. Звуки: кнопка "+ Звук" или adb push file.mp3 /sdcard/Android/data/com.example.questpad/files/sounds/
5. Запусти QuestPad, выдай доступ Shizuku и микрофону, нажми Старт, потом запускай игру/VRChat.

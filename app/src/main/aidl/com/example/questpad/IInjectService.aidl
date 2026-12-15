package com.example.questpad;

import android.os.ParcelFileDescriptor;

interface IInjectService {
    void destroy() = 16777114;
    // pipe: читаем из него PCM16 mono и подаём в "микрофон". Возвращает "" или текст ошибки.
    String start(in ParcelFileDescriptor pipe, int sampleRate, boolean withVoiceRecognition, int excludeUid) = 1;
    void stop() = 2;
}

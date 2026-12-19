# ClonaVoz 0.1.0

App de prueba: una voz de Piper lee un texto y OpenVoice V2 le cambia el **timbre** para que se parezca al de una muestra tuya.
Paquete `com.optimo.clonavoz`. Compila con Fusion igual que Optimo Voces (AGP 8.5.0, Kotlin 1.9.24, JDK 17, minSdk 26).
Única dependencia: `onnxruntime-android 1.18.0` (solo arm64-v8a).

## Uso
0. **Descargar** (botones de arriba): bajan OpenVoice y una voz Piper de ejemplo desde Hugging Face dentro de la app (necesita internet).
1. **Importar OpenVoice**: elige a la vez `tone_extract.onnx`, `tone_color.onnx` y `tone_config.json`
   (https://huggingface.co/Hinotsuba/OpenVoice-ONNX-v2, MIT, 157 MB + 3,4 MB).
2. **Importar voz Piper**: elige a la vez el `.onnx` y el `.onnx.json` (por ejemplo el modelo entrenado con el cuaderno de Optimo Voces).
   Los fonemas se calculan con las reglas de `Fonemas.kt` (las mismas que Optimo Voces), así que va mejor con modelos entrenados así.
3. **Muestra**: elige un audio (wav, mp3, m4a...) o graba con el micrófono; 5-15 s hablando, sin música ni ruido.
4. Escribe el texto, ajusta *tau* y pulsa **Clonar y reproducir**.
5. Si algo falla o va lento: **COPIAR LOG** y pégalo en el chat.

## Qué registra el log
Dispositivo y RAM, tamaño y tiempo de carga de cada modelo, nombres/formas de entradas y salidas de los ONNX, memoria (Java/nativa/PSS) en
cada paso, tiempos por frase y factor respecto al tiempo real, pico/rms de cada salida (NaN), parecido (coseno) entre la huella de la voz
Piper y la de tu muestra, y errores con su pila. Se guarda en un archivo al instante: si Android cierra la app por falta de memoria, el log de
la sesión anterior aparece al abrirla de nuevo (con aviso de «no terminó limpia»).

## Estructura
- `OpenVoice.kt`: espectrograma (STFT 1024/256, Hann, relleno reflejado), extractor de huella y convertidor de timbre (ONNX).
- `Piper.kt`, `Fonemas.kt`, `Wav.kt`: voz base (copiados/adaptados de Optimo Voces).
- `Clonador.kt`: orquesta (huellas, troceado por frases, medidas). `Audio.kt`: remuestreo, decodificador de audio, troceado.
- `Registro.kt`: el log. `MainActivity.kt`: pantalla (sin recursos de layout; todo por código).

El código es propio; el flujo de uso de los modelos está inspirado en Tsubaki (SmartStack), sin copiar su código GPL.

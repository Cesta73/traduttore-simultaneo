# Traduttore Simultaneo

App Android open source che traduce a voce, nelle cuffie, tra inglese e italiano: audio delle altre app, video salvati e conversazioni dal vivo.

- Trascrizione sul telefono con [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx).
- Traduzione con il proprio piano ChatGPT tramite [Sign in with ChatGPT](https://developers.openai.com/siwc/token-sharing-open-source), oppure offline con Google ML Kit.
- Nessuna chiave API.

Installazione, uso, limiti e codice commentato: [GUIDA.md](GUIDA.md).

Compilazione: `./gradlew assembleDebug` (JDK 17 e SDK Android 36). `python3 strumenti/crea_guida.py` rigenera la guida.

Licenza MIT. I modelli scaricati hanno licenze proprie: Parakeet TDT 0.6B v3 (NVIDIA, CC BY 4.0), Whisper (OpenAI, MIT), Silero VAD (MIT).

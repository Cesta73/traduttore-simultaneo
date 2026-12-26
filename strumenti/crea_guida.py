#!/usr/bin/env python3
"""Rigenera GUIDA.md inserendo il codice reale dei file nel punto segnato da {{CODICE}}."""
from pathlib import Path

root = Path(__file__).resolve().parent.parent
K = "app/src/main/java/app/traduttore/simultaneo/"
R = "app/src/main/res/"
FILES = [
    ("settings.gradle.kts", "Dichiara il progetto e da dove scaricare le librerie."),
    ("build.gradle.kts", "Versioni degli strumenti di compilazione."),
    ("gradle.properties", "Opzioni di compilazione."),
    ("app/build.gradle.kts", "Impostazioni dell'app ed elenco delle librerie."),
    (".github/workflows/build.yml", "Ricetta con cui GitHub compila l'APK nel cloud."),
    ("app/src/main/AndroidManifest.xml", "Carta d'identità dell'app: permessi, schermate, servizi."),
    (K + "Common.kt", "Preferenze e dati condivisi."),
    (K + "ModelStore.kt", "Scarica e verifica i modelli di riconoscimento vocale."),
    (K + "Speech.kt", "Taglia l'audio in frasi e lo trascrive."),
    (K + "AudioMath.kt", "Piccoli calcoli sull'audio."),
    (K + "Voice.kt", "Voce sintetizzata, verso le cuffie."),
    (K + "Translator.kt", "Sceglie tra ChatGPT e traduzione offline."),
    (K + "ChatGptAuth.kt", "Accesso ufficiale «Sign in with ChatGPT»."),
    (K + "ChatGptClient.kt", "Richieste di traduzione a ChatGPT."),
    (K + "LoginService.kt", "Riceve la risposta del login dal browser."),
    (K + "TranslateService.kt", "Il cuore: ascolta, traduce e parla, anche in secondo piano."),
    (K + "VideoDubber.kt", "Prepara in anticipo la voce per i video salvati."),
    (K + "PlayerActivity.kt", "Lettore video sincronizzato."),
    (K + "MainActivity.kt", "Schermata principale."),
    (K + "SettingsActivity.kt", "Schermata delle impostazioni."),
    (R + "layout/activity_main.xml", "Aspetto della schermata principale."),
    (R + "layout/activity_settings.xml", "Aspetto delle impostazioni."),
    (R + "layout/activity_player.xml", "Aspetto del lettore."),
    (R + "values/themes.xml", "Tema grafico."),
    (R + "drawable/ic_launcher.xml", "Icona dell'app."),
    (R + "drawable/ic_notification.xml", "Icona della notifica."),
    ("app/src/test/java/app/traduttore/simultaneo/LogicTest.kt", "Test automatici."),
]
LANG = {".kts": "kotlin", ".kt": "kotlin", ".xml": "xml", ".yml": "yaml", ".properties": "properties"}

out = []
for i, (name, what) in enumerate(FILES, 1):
    code = (root / name).read_text().rstrip()
    out.append(f"### 4.{i} `{name}`\n\n{what}\n\n```{LANG[Path(name).suffix]}\n{code}\n```\n")
template = (root / "strumenti/guida_modello.md").read_text()
(root / "GUIDA.md").write_text(template.replace("{{CODICE}}", "\n".join(out)))
print("GUIDA.md aggiornata:", len(FILES), "file")

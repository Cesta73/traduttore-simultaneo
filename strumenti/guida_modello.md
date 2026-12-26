# Traduttore Simultaneo: guida completa

App Android che ascolta inglese o italiano, traduce e legge la traduzione nelle cuffie Bluetooth.

## 1. Fattibilità e limiti

### 1.1 Abbonamenti

| Abbonamento | Si può usare come motore dell'app? | Perché |
|---|---|---|
| **ChatGPT Plus** | **Sì, senza costi aggiuntivi** | OpenAI offre [«Sign in with ChatGPT»](https://developers.openai.com/siwc/token-sharing-open-source): un'app open source installata in locale può chiedere il permesso di usare il tuo piano. |
| **Claude Pro** | **No** | [Le regole di Anthropic](https://code.claude.com/docs/en/legal-and-compliance) riservano l'accesso con l'abbonamento a Claude Code e alle app Anthropic. Gli altri sviluppatori devono usare un'API a pagamento. Claude Pro ti resta utile per modificare il codice con Claude Code. |

Condizioni da conoscere per ChatGPT:

1. **L'app deve essere open source.** Per questo il progetto ha una licenza libera (MIT). Pubblica il codice su GitHub in un archivio pubblico.
2. **Consuma il tuo piano.** Con Plus, il limite di 5 ore è condiviso tra tutte le app collegate. Se finisce, l'app passa da sola alla traduzione offline.
3. **Costo zero solo con i crediti spenti.** In ChatGPT, *Impostazioni > Utilizzo*, lascia disattivato l'uso dei crediti da parte delle app.
4. **È una funzione in anteprima.** OpenAI può cambiarla. Non accetta audio: per questo la voce viene trascritta sul telefono e a ChatGPT arriva solo il testo.

### 1.2 Audio delle altre app

Android permette la cattura dalla versione 10, con [AudioPlaybackCapture](https://developer.android.com/media/platform/av-capture).

1. Serve il tuo consenso a ogni avvio (Android lo chiama «condivisione schermo», ma l'app usa solo l'audio).
2. Ogni app può vietare la cattura. È probabile per film e musica protetti (Netflix, Spotify e simili). Questo blocco non si può superare e l'app non ci prova: ti avvisa.
3. L'app YouTube provata (versione 20.10.41) permette la cattura. Potrebbe cambiare in futuro.
4. Su molti telefoni recenti il blocco schermo interrompe la cattura.

### 1.3 Sincronia

Una traduzione non può essere pronta prima che la frase sia stata detta. Per non avere sfasamento bisogna quindi controllare il video:

| Metodo | Sincronia | Come funziona |
|---|---|---|
| **Video salvato sul telefono**, aperto nell'app | **Piena** (scarto misurato: 15–112 ms) | L'app prepara la traduzione in anticipo. Se la voce è più lunga della scena, il video aspetta. |
| **YouTube e altre app, «Resta in sincronia» acceso** | **A frasi** | Senti la frase originale, il video si ferma, senti la traduzione, il video riparte. Non accumula ritardo, ma la visione dura circa il doppio. |
| **YouTube e altre app, interruttore spento** | **Con ritardo** di alcuni secondi | Il video non si ferma mai. |

**Limite non superabile:** doppiare YouTube senza pause e senza ritardo richiederebbe di avere l'audio in anticipo, cioè scaricare il video. I [termini di YouTube](https://www.youtube.com/t/terms) lo vietano senza autorizzazione.

**Prima prova questo:** molti video YouTube hanno già il [doppiaggio automatico](https://support.google.com/youtube/answer/15569972?hl=it) in italiano, gratuito e sincronizzato. Nel video tocca *ingranaggio > Traccia audio > Italiano*.

### 1.4 Conversazioni

Nessun traduttore automatico è esatto al 100%. L'app mostra sempre la frase originale accanto alla traduzione, per controllarla. Non affidarti solo a lei per salute, contratti o emergenze.

**Alternativa già pronta:** Google Traduttore ha la [traduzione dal vivo in cuffia](https://blog.google/products-and-platforms/products/translate/live-translate-with-headphones/), gratuita, con qualsiasi cuffia e disponibile in Italia. Vale la pena confrontarla con questa app.

## 2. Architettura scelta

```
 Audio del telefono ─┐
                     ├─► taglio in frasi ─► trascrizione ─► traduzione ─► voce ─► cuffie
 Microfono ──────────┘     (telefono)        (telefono)     (ChatGPT o    (telefono)
                                                             offline)
```

| Compito | Strumento | Costo | Internet |
|---|---|---|---|
| Taglio in frasi | Silero VAD | gratis | no |
| Trascrizione | NVIDIA Parakeet v3 (preciso) o Whisper base (leggero) | gratis | no |
| Traduzione principale | ChatGPT con il tuo piano Plus | incluso | sì |
| Traduzione di riserva | Google ML Kit | gratis | no |
| Voce | Sintesi vocale di Android | gratis | no |

Compromessi:

1. **Qualità.** ChatGPT usa le frasi precedenti per capire il contesto. La traduzione offline è più letterale: nelle prove ha reso «If you miss the last bus» con «Se ti manca l'ultimo autobus».
2. **Velocità.** Nelle prove su telefono virtuale, trascrizione e voce hanno richiesto di solito 1–3 secondi per frase. ChatGPT aggiunge il tempo della rete, che non ho potuto misurare.
3. **Conversazioni.** L'app aspetta quasi un secondo di silenzio prima di tradurre, così lavora su frasi intere. È più lenta, ma più accurata.
4. **Microfono.** Usa quello del telefono e non quello delle cuffie: il microfono Bluetooth farebbe peggiorare l'audio.
5. **Privacy.** L'app non salva l'audio, che resta sul telefono. A OpenAI arriva solo il testo, se usi ChatGPT. Avvisa le persone prima di tradurre una conversazione o una riunione.

## 3. Requisiti e preparazione

1. **Telefono** con Android 10 o successivo, 64 bit, almeno 6 GB di RAM (4 GB con il modello leggero) e circa 1,5 GB liberi.
2. **Cuffie Bluetooth** già abbinate al telefono.
3. **Account ChatGPT Plus**, che hai già.
4. **Account [GitHub](https://github.com/signup) gratuito**, per pubblicare il codice e compilare l'app nel cloud senza computer.

Parole utili:

- **APK**: il file di installazione di un'app Android.
- **Repository**: una cartella di progetto su GitHub.
- **Compilare**: trasformare il codice in un APK.

## 4. Codice per file

Sono gli stessi file della cartella del progetto: non devi copiarli a mano.
Mancano qui solo quelli generati (`gradlew`, `gradlew.bat`, `gradle/wrapper/`), la licenza e il piccolo modello `silero_vad.onnx`.

{{CODICE}}

## 5. Installazione

### 5.1 Ottenere l'APK

**Strada A: è già pronto.** Il file `TraduttoreSimultaneo.apk` si trova nella cartella del progetto. Copialo sul telefono con Google Drive o con un cavo USB.

**Strada B: dal solo telefono, con GitHub** (dopo aver pubblicato il progetto).

1. Apri il repository nel browser del telefono e tocca **Actions**.
2. Tocca **Compila APK**, poi **Run workflow**. Se non vedi il pulsante, attiva la versione desktop del sito.
3. Attendi il segno verde, di solito qualche minuto.
4. Torna alla pagina principale, tocca **Releases** e scarica `TraduttoreSimultaneo.apk`.

Per modificare l'app senza computer puoi usare Claude Code dal sito claude.ai/code, collegandolo al repository.

**Firma degli aggiornamenti.** Android accetta un aggiornamento solo se è firmato con la stessa chiave. Dal computer che ha creato il primo APK, una volta sola, esegui nella cartella del progetto:

```bash
base64 -i ~/.android/debug.keystore | gh secret set KEYSTORE_BASE64
```

Senza questo passaggio, per passare da un APK all'altro dovrai disinstallare l'app e riscaricare i modelli. Non pubblicare mai il file `debug.keystore`.

### 5.2 Installare

1. Sul telefono apri l'app **File** (o Drive) e tocca l'APK.
2. Se Android lo chiede, tocca **Impostazioni** e attiva **Consenti da questa origine**, poi torna indietro.
3. Tocca **Installa**. Play Protect può avvisare che lo sviluppatore è sconosciuto: è normale per un'app fatta da te.

**Dal 2027** Google estenderà a tutto il mondo la [verifica degli sviluppatori](https://developer.android.com/developer-verification). Avrai tre strade gratuite: attivare una volta il «flusso avanzato» (con attesa di 24 ore), installare da computer con ADB, oppure aprire un account a distribuzione limitata per hobbisti.

### 5.3 Primo avvio (con il Wi-Fi)

1. Apri l'app e tocca **Impostazioni**.
2. Punto 1: scegli **Preciso** e tocca **Scarica**. Attendi «Pronto».
3. Punto 2: tocca **Scarica la traduzione offline**. Attendi «Traduzione offline pronta».
4. Punto 2: tocca **Continue with ChatGPT**, accedi nel browser e **autorizza l'uso del piano ChatGPT**. Quando leggi «Accesso riuscito», torna all'app.
5. In ChatGPT, *Impostazioni > Utilizzo*, controlla che l'uso dei crediti sia spento.
6. Collega le cuffie. Punto 3: tocca **Prova la voce nelle cuffie**.
7. Se la voce manca, tocca **Impostazioni voce di Android**, poi l'ingranaggio accanto a «Servizi vocali di Google», *Installa dati vocali*, e scarica italiano e inglese.

### 5.4 Uso quotidiano

**YouTube e altre app**

1. Collega le cuffie, scegli **Audio del dispositivo** e la direzione.
2. Tocca **Avvia traduzione** e conferma la condivisione dello schermo intero.
3. Apri YouTube e avvia il video.
4. Per finire, torna all'app e tocca **Ferma**, oppure usa la notifica.

**Video salvato sul telefono**

1. Scegli **Audio del dispositivo** e la direzione.
2. Tocca **Apri un video salvato sul telefono** e scegli il file. Dopo una breve preparazione il video parte.

**Conversazione dal vivo**

1. Scegli **Conversazione dal vivo** e **Inglese → Italiano**, poi **Avvia traduzione**.
2. Appoggia il telefono vicino a chi parla: senti la traduzione in cuffia.
3. Per rispondere, tocca **Italiano → Inglese** e accendi **Voce dall'altoparlante**: l'altra persona sente l'inglese dal telefono.
4. Quando torna a parlare lei, rimetti **Inglese → Italiano** e spegni l'altoparlante.

## 6. Test e risoluzione dei problemi

### 6.1 Test da eseguire

| # | Prova | Risultato atteso |
|---|---|---|
| 1 | Impostazioni, **Prova la voce nelle cuffie** | La frase si sente solo in cuffia |
| 2 | Un video YouTube parlato in inglese, sincronia accesa | A ogni frase il video si ferma, senti l'italiano, poi riparte |
| 3 | Stesso video, sincronia spenta | Il video non si ferma; il volume si abbassa mentre parla la voce |
| 4 | Un video salvato sul telefono | La voce parte insieme a ogni frase |
| 5 | Dal vivo, leggi in inglese: «The meeting is at 3:45 on March 15th, not on the 16th» | Orario, date e negazione corretti |
| 6 | Dal vivo, Italiano → Inglese con altoparlante | L'inglese esce dal telefono |
| 7 | Modalità aereo con Bluetooth acceso, dal vivo | Traduce ancora, con etichetta `[offline]` |
| 8 | Guarda l'etichetta sotto le frasi | `[ChatGPT]` quando il piano è in uso |

### 6.2 Problemi probabili

| Problema | Causa | Soluzione |
|---|---|---|
| «Non arriva audio: quest'app probabilmente blocca la cattura» | L'app vieta la cattura | Non aggirabile. Prova un'altra app o un file salvato |
| Compare sempre `[offline]` | ChatGPT non collegato o in errore | Leggi il motivo accanto all'etichetta, poi ripeti l'accesso |
| «limite del piano ChatGPT raggiunto» | Quota finita | Attendi il ripristino; scegli il modello più piccolo |
| Il browser non torna all'app dopo il login | Risparmio energetico aggressivo | Riprova senza chiudere l'app, entro 10 minuti |
| L'app si chiude all'avvio della traduzione | Poca memoria | Scegli il modello **Leggero** e chiudi le altre app |
| Si ferma con lo schermo spento | Blocco schermo o risparmio energetico | Tieni lo schermo acceso; imposta la batteria dell'app su «Senza restrizioni» |
| La voce esce dall'altoparlante | Cuffie non collegate o altoparlante acceso | Ricollega le cuffie e controlla l'interruttore |
| Traduce anche quello che dici tu | Il microfono sente tutti | Usa **Ferma** o cambia direzione quando parli |
| Frasi sbagliate in ambienti rumorosi | Voce coperta dal rumore | Avvicina il telefono a chi parla |
| «App non installata» durante un aggiornamento | Firma diversa | Vedi «Firma degli aggiornamenti», o disinstalla prima |

### 6.3 Cosa è stato verificato

Provato su un telefono virtuale con Android 16: download e controllo dei modelli, trascrizione inglese e italiana, traduzione offline, voce, lettore sincronizzato, cattura e pause con la vera app YouTube, avviso di cattura bloccata. Accesso, traduzione, permesso scaduto e limite del piano di ChatGPT sono stati provati con un server finto costruito sulla documentazione OpenAI; il server vero ha accettato la richiesta di accesso.

Non è stato possibile provare: il tuo account ChatGPT, la voce attraverso il microfono (si è verificato solo che l'ascolto parte), le cuffie Bluetooth reali, l'uscita dall'altoparlante con le cuffie collegate, la compilazione su GitHub.

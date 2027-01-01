# Photograin

Editor fotografico non distruttivo per Android, libero (GPL-3.0-or-later) e pensato per F-Droid.
*A non-destructive photo editor for Android, free software (GPL-3.0-or-later), built for F-Droid.*

## Cosa fa (versione 0.1, Fase 1)

- **Anteprima in tempo reale su GPU** (OpenGL ES 3.0) di tutte le regolazioni.
- **Non distruttivo**: l'originale non viene mai modificato; ogni foto ha una "ricetta" JSON
  salvata nello spazio dell'app, con annulla/ripeti illimitati.
- **Luce**: esposizione, contrasto, luci, ombre, bianchi, neri.
- **Colore**: temperatura, tinta, vividezza, saturazione. Per i RAW il bilanciamento del bianco lavora
  sui dati del sensore come in fotocamera: Come scattato, Automatico, Luce diurna, Nuvoloso, Ombra,
  Tungsteno, Fluorescente, Flash (dalle impostazioni registrate nel file, quando ci sono) e
  Personalizzato, con temperatura in kelvin e tinta.
- **Dettagli**: nitidezza, chiarezza, rimozione foschia.
- **Effetti**: vignettatura, grana pellicola.
- **Profili**: la resa di partenza su cui lavorano le altre regolazioni, con intensità 0–200%:
  Colore, Neutro, Paesaggio, Ritratto, Vivido, Monocromatico e profili creativi (Vintage,
  Cinematografico, Pellicola calda, Moderno freddo, B&N contrastato, Seppia), scritti da zero per
  Photograin; anche un LUT `.cube` importato può fare da profilo, o un profilo fotocamera DNG
  (`.dcp`): sui RAW della sua fotocamera le sue matrici colore sostituiscono quelle standard,
  miscelate tra le due luci di calibrazione secondo il bilanciamento del bianco, e mappe
  tinta/saturazione, look e curva tonale diventano una tabella 3D.
- **Stili**: preset pronti (Vivace, Caldo, Freddo, Morbido, Pellicola, B/N…) e preset personali
  salvabili; importazione di LUT `.cube` (3D e 1D) applicati sulla GPU con intensità regolabile; dieci LUT
  creativi di Photograin inclusi e una raccolta di altri 34 da scaricare e importare come zip
  ([docs/LUTS.md](docs/LUTS.md)).
- **Preset di Lightroom**: «Importa preset Lightroom» in Stili legge i file `.xmp` (Lightroom Classic
  7.3+, Lightroom, Camera Raw) e i vecchi `.lrtemplate`, anche più di uno alla volta, con un lettore
  scritto da zero (nessun codice Adobe). Luce, presenza, colore, mixer HSL, B/N, color grading, curve
  (punti e parametrica), dettaglio, vignettatura e grana sono convertiti in modo approssimato; maschere,
  profili, bilanciamento in kelvin e correzioni dell'obiettivo sono esclusi e segnalati.
- **File XMP accanto alle foto**: in Informazioni foto, «File XMP» legge valutazione, scarto e parole
  chiave (anche gerarchiche di Lightroom) da un `.xmp` scelto, e li salva in un `.xmp` con il nome
  della foto, che Lightroom, darktable e digiKam leggono.
- **Preset adattivi**: agiscono solo su ciò che l'IA trova in ogni foto — soggetto (Soggetto in risalto,
  Illumina il soggetto…), cielo (Cielo blu intenso, Cielo drammatico, Tramonto dorato), sfondo (sfocato,
  scuro, attenuato, in B/N), persone (pelle levigata, occhi luminosi, denti più bianchi… col pacchetto
  Maschere IA) e paesaggio (acqua, vegetazione, montagne, edifici). Un secondo tocco li toglie; restano
  maschere normali da rifinire in Ritocco. Puoi salvare una tua maschera IA come preset adattivo, o
  includere le maschere IA in un preset: funzionano anche nella modifica in serie.
- **Preset consigliati**: in Stili, «Consigliati per questa foto» propone fino a 5 preset con il motivo
  (cielo ampio, ritratto, foto scura, colori spenti, dominante calda…), calcolati sul telefono e offline:
  toni e colori dell'anteprima, cielo col modello incluso, volti col rilevatore di Android.
- **Modifica in serie**: scegli più foto e applica a tutte un preset o le regolazioni copiate;
  ogni foto mantiene il suo ritaglio, e puoi esportarle tutte in una cartella.
- **Ritaglio**: proporzioni predefinite, raddrizzamento ±45° anche automatico (dalle linee della foto),
  rotazione, specchio, prospettiva con cursori o a 4 punti (segni qualcosa di rettangolare e viene squadrato),
  Upright guidato (tracci fino a 4 linee che devono diventare verticali o orizzontali) e trasformazione
  manuale con Scala, Proporzioni e Sposta X/Y per recuperare quello che la correzione spinge fuori.
- **Prospettiva automatica (Upright)**: "Verticali auto" rimette dritti i palazzi che pendono,
  "Prospettiva auto" squadra anche la facciata; trova da solo le linee e i punti di fuga e piazza
  i 4 punti della prospettiva, che puoi poi rifinire. Dettagli in [docs/UPRIGHT.md](docs/UPRIGHT.md).
- **Ritocco**: correttivo e clona per togliere macchie, polvere e piccoli oggetti; occhi rossi con un
  tocco per pupilla (il cerchio si adatta da solo al rosso).
- **Confronto prima/dopo**: tieni premuto sulla foto, oppure vista divisa con cursore.
- **Copia/incolla** delle regolazioni tra foto.
- **Interfaccia in stile Lightroom**: grigi neutri e un solo accento blu in tutta l'app; cursori con pallino
  bianco e tracce colorate per temperatura, tinta, saturazione, miscelatore colori e color grading;
  annulla e ripeti sempre a vista; ogni pannello ha il suo pulsante Ripristina, e dal menu ⋮ si ripristinano
  le sole regolazioni (il ritaglio resta), tutto, o la modifica com'era all'apertura.
- **Modifica HDR e Ultra HDR**: con l'interruttore HDR in Luce, esposizione, luci, bianchi e maschere vanno
  oltre il bianco invece di bruciare (intervallo HDR da +1 a +4 EV, e «Luci HDR» per portare nell'HDR le zone
  più luminose delle foto che non ne hanno). Sugli schermi HDR con Android 14 la foto si vede in HDR appena
  lasci un cursore; «Clipping» nell'istogramma mostra l'intervallo HDR. Si esporta in JPEG Ultra HDR (gain map,
  Android 14+): sugli schermi normali è la versione SDR, con le luci che sfumano invece di tagliarsi; sulle
  versioni di Android precedenti si salva quella.
- **Esportazione a piena risoluzione**, elaborata a tasselli per foto più grandi del limite della GPU;
  JPEG, PNG, WebP, AVIF, JPEG XL e TIFF a 16 bit per canale; scegli quali dati EXIF mantenere
  (data, fotocamera, impostazioni, autore, posizione), con il GPS rimosso per impostazione predefinita.
- **Informazioni foto**: dal menu ⋮ dell'editor vedi dimensioni, data, fotocamera, obiettivo ed esposizione dell'originale.
- **AVIF e JPEG XL**: esportazione in entrambi i formati (JPEG XL anche senza perdita, a qualità 100),
  con EXIF e profilo colore; i file `.jxl` si possono anche aprire e modificare.
- **Profili colore**: le foto con profilo ICC ad ampia gamma (Display P3, Adobe RGB…) e i RAW si
  modificano in Display P3 senza perdere i colori più saturi; si esporta in sRGB, Display P3 o
  Adobe RGB con il profilo ICC incorporato.
- **File RAW** (DNG, CR2, CR3, NEF, ARW, RAF, ORF, RW2 e altri) sviluppati con LibRaw:
  anteprima rapida a metà risoluzione, esportazione a piena risoluzione con demosaicizzazione RCD
  o AMaZE (da [librtprocess](https://github.com/CarVac/librtprocess), gli algoritmi di RawTherapee;
  AHD resta tra le Impostazioni) e ricostruzione delle alte luci bruciate dai colori vicini;
  i dati restano a 16 bit per canale fino alla GPU, così ombre e luci si recuperano senza scalini.
  Dei DNG dei telefoni si applicano le correzioni che contengono (mappe di guadagno per angoli scuri e
  dominanti di colore, vignettatura radiale, distorsione e aberrazione cromatica), scritte dalla
  specifica DNG pubblica senza l'SDK Adobe.
- **Correzione dell'obiettivo** con i profili [Lensfun](https://lensfun.github.io/) inclusi (1.580 obiettivi,
  CC BY-SA 3.0): distorsione, aberrazione cromatica e vignettatura; i fisheye vengono raddrizzati in
  una foto rettilinea. Nei panorami da RAW il profilo si applica prima dell'allineamento.
- **Ingrandimento** 2× o 4× all'esportazione, con interpolazione bicubica oppure con l'IA
  ([Real-ESRGAN](https://github.com/xinntao/Real-ESRGAN) eseguito da ncnn, sulla GPU con Vulkan
  quando c'è): il modello è incluso nell'app, nessuna connessione. Provenienza in [docs/MODELS.md](docs/MODELS.md).
- **Preset di esportazione** salvabili (es. «Web 2048 + firma») con metadati **IPTC/XMP** (titolo,
  didascalia, autore, copyright, parole chiave), **nitidezza in uscita** per schermo, carta opaca o lucida,
  **firma** sulla foto e **nomi file da modello** (`{name}`, `{date}`, `{taken}`, `{seq}`…).
- **Maschera cielo automatica con IA (beta)**: modello U²-Net-p dedicato al cielo, incluso e offline,
  con rifinitura tramite pennello/gomma, inversione e intervalli colore/luminosità. Su scene
  difficili controlla e correggi i bordi. Dettagli in [docs/SKY_SELECTION.md](docs/SKY_SELECTION.md).
- **Scontorno con l'IA**: la maschera "Soggetto" trova da sola il soggetto principale
  ([U²-Net](https://github.com/xuebinqin/U-2-Net), versione leggera, eseguito da ncnn sul telefono)
  e si rifinisce col pennello; con un tocco sulla foto seleziona invece l'oggetto toccato
  ([MobileSAM](https://github.com/ChaoningZhang/MobileSAM)). Serve per regolare solo il soggetto o solo lo sfondo, oppure per
  rimuovere lo sfondo: trasparente (PNG, WebP), a tinta unita o sostituito da un'altra foto, che
  riempie la cornice dietro al soggetto. Soggetto e foto di sfondo si spostano, ridimensionano e
  ruotano con le dita, in Posizione. Funziona anche nell'elaborazione
  in serie, dove ogni foto trova il proprio soggetto. Nessuna connessione. Per bordi più fini si
  possono importare dalle Impostazioni il pacchetto [IS-Net](https://github.com/xuebinqin/DIS) (88 MB),
  e per selezionare meglio l'oggetto
  toccato [SAM 2.1](https://github.com/facebookresearch/sam2) tiny (88 MB) o small (102 MB), scaricati
  col browser dalle [release](https://github.com/steve-linux/photograin/releases/tag/models-1). Nelle
  Impostazioni si sceglie per ciascuna maschera la qualità; senza il pacchetto,
  o con poca memoria libera, si usa il modello più piccolo successivo.
- **Sfocatura obiettivo (effetto ritratto)**: ogni maschera ha il cursore *Sfocatura obiettivo*, che sfoca
  la zona come un obiettivo molto aperto, con i punti luminosi che diventano bokeh rotondi e senza aloni
  attorno alle parti nitide. "Sfoca sfondo" (tra le azioni rapide e nelle maschere) sfoca in un tocco
  tutto tranne il soggetto trovato dall'IA; su una maschera lineare dà l'effetto miniatura (tilt-shift).
- **Sfocatura obiettivo con profondità**: «Sfocatura obiettivo» (tra le azioni rapide) e «Sfocatura con
  profondità» (nelle maschere) stimano quanto è lontana ogni parte della foto con
  [Depth Anything V2 Small](https://github.com/DepthAnything/Depth-Anything-V2) (Apache-2.0), eseguito
  da ncnn sul telefono in qualche secondo, e sfocano come un obiettivo vero: nitido alla distanza di
  messa a fuoco, sempre più sfocato davanti e dietro. Mette a fuoco da solo sul soggetto; un tocco
  sulla foto sposta il fuoco; si regolano sfocatura, distanza di messa a fuoco, profondità di campo e
  transizione, e il pennello corregge dove la profondità sbaglia. La maschera **Intervallo di
  profondità** seleziona invece una fascia di distanze per qualsiasi regolazione (schiarire il primo
  piano, togliere foschia solo allo sfondo…). Si importa dalle Impostazioni il pacchetto
  `photograin-depth.zip` (51 MB) dalle [release](https://github.com/steve-linux/photograin/releases/tag/models-1).
  Nessuna connessione.
- **Maschere Persone e Paesaggio con l'IA**: con il pacchetto «Maschere IA» (23 MB, da importare
  dalle Impostazioni come IS-Net) una maschera seleziona da sola pelle del viso o del corpo, capelli,
  abiti, occhi, iride e pupilla, sopracciglia, labbra o denti, oppure acqua, vegetazione, montagne,
  architettura, terreno naturale o artificiale. Modelli MediaPipe e DeepLab (Apache-2.0) eseguiti da
  ncnn sul telefono, senza connessione; si combinano con le altre maschere e si rifiniscono col
  pennello. Dettagli in [docs/AI_MASKS.md](docs/AI_MASKS.md).
- **Riduzione rumore con l'IA**: in Dettagli → Rumore, il cursore «Riduzione rumore IA» toglie grana
  e macchie di colore delle foto scattate con poca luce mantenendo bordi e dettagli, come Denoise di
  Lightroom. Usa [SCUNet](https://github.com/cszn/SCUNet) (Apache-2.0), addestrato sul rumore di foto
  vere, eseguito da ncnn sul telefono (sulla GPU con Vulkan quando c'è): elabora l'anteprima una volta,
  poi il cursore sceglie quanto del risultato vedere; all'esportazione lavora a piena risoluzione,
  prima di ogni altra regolazione, anche in serie. Si importa dalle Impostazioni il pacchetto
  `photograin-denoise.zip` (39 MB) dalle [release](https://github.com/steve-linux/photograin/releases/tag/models-1).
  Nessuna connessione.
- **Stili artistici**: in Stili → Artistici la foto diventa un fumetto, un cartoon o un dipinto,
  prima di ogni altra regolazione, con l'intensità regolabile. Cinque stili non usano modelli e
  sono sempre disponibili, ciascuno con due cursori: Fumetto (colori piatti e contorni neri), Pop
  art (colori saturi, retino a punti e contorni), Pixel art (blocchi con pochi colori, che restano
  netti a ogni risoluzione), Acquerello (velature chiare, pigmento sui bordi, grana della carta) e
  Pittura a olio (filtro di Kuwahara e rilievo del colore). Con il pacchetto
  `photograin-styles.zip` (43 MB) dalle [release](https://github.com/steve-linux/photograin/releases/tag/models-1)
  arrivano cinque cartoon di [DCT-Net](https://github.com/menyifang/DCT-Net) (Anime, 3D, Disegno a
  mano, Schizzo, Artistico; Apache-2.0), che col pacchetto Volti disegnano i
  volti con un modello apposito, e cinque dipinti di Fast Neural Style di
  [pytorch/examples](https://github.com/pytorch/examples/tree/main/fast_neural_style) (Caramella,
  Mosaico, Puntinismo, Colori di pioggia, Udnie; BSD-3-Clause), più lo stile copiato da
  un'immagine a scelta (un dipinto, una trama, un manifesto) con il trasferimento di stile di
  [Magenta](https://github.com/magenta/magenta) (Apache-2.0), tutti eseguiti da ncnn sul telefono.
  Lo stile è calcolato una volta su una copia di 1280 pixel e portato sulla foto a piena risoluzione
  da un filtro guidato, che ne conserva i bordi netti. Nessuna connessione.
- **Rimozione oggetti con l'IA**: nel Ritocco, il pennello "Rimuovi" cancella persone, cavi o
  scritte dipingendoci sopra; [MI-GAN](https://github.com/Picsart-AI-Research/MI-GAN), eseguito
  da ncnn sul telefono, ricostruisce lo sfondo. Le pennellate restano nella ricetta e si ricalcolano
  all'esportazione. Nessuna connessione.
- **Rimozione distrazioni**: nel Ritocco, "Rimuovi persone" trova da sola le persone sullo sfondo
  (con il pacchetto Maschere IA) e le toglie lasciando il soggetto; "Rimuovi polvere" corregge i
  granelli di polvere del sensore sulle zone uniformi, "Rimuovi imperfezioni" corregge brufoli e
  macchioline sulla pelle delle persone (con il pacchetto Maschere IA), e "Visualizza macchie"
  mostra la foto in bianco e nero per scovare quelli rimasti. Vedi [docs/DISTRACTIONS.md](docs/DISTRACTIONS.md).
- **Unione HDR**: dalla schermata iniziale scegli 2-9 scatti della stessa scena fatti a esposizioni
  diverse (bracketing, anche RAW); vengono allineati se fatti a mano libera, uniti con la fusione
  di esposizioni di Mertens e ripuliti dai "fantasmi" di ciò che si è mosso. Il risultato si
  apre nell'editor; dai RAW si può salvare anche un vero DNG HDR in virgola mobile. Algoritmo classico, nessuna IA. Dettagli in [docs/HDR_MERGE.md](docs/HDR_MERGE.md).
- **Unione panorama**: dal menu della schermata iniziale scegli 2-30 scatti fatti ruotando sul
  posto (una o più file, fino a 360°); vengono allineati da soli, uniformati nell'esposizione e
  fusi senza giunture visibili, in proiezione sferica, cilindrica o prospettica, con ritaglio
  automatico o bordi riempiti; dai RAW anche un DNG lineare a 16 bit. Algoritmo classico, nessuna IA, nessuna connessione. Dettagli in
  [docs/PANORAMA.md](docs/PANORAMA.md).
- **Impostazioni**: le foto si salvano in `Immagini/Photograin` (o in una cartella a scelta, o chiedendo
  ogni volta), con nome originale o data e ora; formato, qualità, dimensione, profilo colore e dati
  EXIF/GPS predefiniti; tema chiaro, scuro o di sistema; lingua.
- **Schermata iniziale in stile Lightroom**: schede Home (righe Le tue modifiche e Foto recenti
  che finiscono con una freccia verso l'elenco completo, poi Inizia a modificare e Impara), Tutte le
  foto (tutte le modifiche, con ricerca, filtri e confronto) e Galleria (le foto del telefono per
  giorno e per album, con selezione multipla per la modifica in serie); nelle griglie due dita
  cambiano quante foto stanno in una riga; il pulsante + apre una foto da ovunque.
- **Album, parole chiave e ricerca per contenuto**: crea album e dai parole chiave alle foto
  (dalla Galleria selezionandone più d'una, o da Informazioni foto nell'editor); la ricerca trova
  nome, cartella, parole chiave, album e ciò che la foto mostra (persone, cielo, tramonto, mare,
  spiaggia, montagne, edifici, veicoli, animali, cibo, interni, notte…), riconosciuto offline dal
  modello di scena del pacchetto «Maschere IA».
- **Raccolta assistita**: dalla Galleria (pulsante raffica) raggruppa le foto simili, come le
  raffiche e gli scatti ripetuti, e i doppioni anche a giorni di distanza, e in ogni gruppo
  suggerisce la migliore per nitidezza, occhi aperti ed esposizione. Un tocco tiene o scarta una
  foto; le scelte diventano bandierine Scelta/Scartata e gli scarti si possono spostare nel cestino
  di sistema (da Android 11). Tutto offline: occhi e volti con il pacchetto «Maschere IA», il resto
  senza modelli. Dettagli in [docs/CULLING.md](docs/CULLING.md).
- **Mappa**: nella scheda Mappa le foto del telefono e quelle modificate compaiono dove sono state scattate
  (dati GPS EXIF, letti sul telefono), raggruppate in marcatori con la foto più recente e il numero; un tocco
  mostra le foto del gruppo e il luogo più vicino, un altro le apre. La mappa del mondo inclusa
  ([Natural Earth](https://www.naturalearthdata.com), pubblico dominio) funziona offline; la mappa dettagliata
  di OpenStreetMap è facoltativa e si attiva solo dopo un avviso su cosa riceve il server. Dettagli in
  [docs/MAP.md](docs/MAP.md).
- **Persone**: la scheda Persone raggruppa le foto per volto, come la vista Persone di Lightroom:
  dai un nome a ogni persona, unisci due gruppi della stessa persona, togli una foto sbagliata con
  «Non è questa persona». È spenta finché non la attivi e usa il pacchetto «Volti» (19 MB, YuNet e
  SFace); i volti si analizzano sul telefono, senza rete, e quello che viene trovato resta nella
  memoria privata dell'app, escluso da backup e trasferimenti, cancellabile da Impostazioni → Persone.
- **Sincronizzazione senza Internet**: in Impostazioni → Sincronizzazione scegli una cartella
  (di Syncthing, o di un'app cloud come Nextcloud che la offre ad Android): modifiche, versioni,
  valutazioni, etichette, parole chiave e album ci vengono salvati e uniti con quelli di altri telefoni
  che hanno le stesse foto (riconosciute da nome e dimensione del file). Le foto non vengono copiate.
- **Un solo permesso, facoltativo**: leggere le foto del telefono, chiesto solo aprendo la Galleria
  (da Android 14 si possono condividere solo alcune foto). Senza, si apre tramite le finestre di
  sistema come sempre, e si salva in `Immagini` tramite MediaStore (da Android 10) o nella cartella scelta.

## Manuale d'uso

Il manuale dettagliato in italiano, con tutte le funzioni spiegate passo passo, è in
[docs/manuale/Photograin-manuale.pdf](docs/manuale/Photograin-manuale.pdf)
(sorgente in `docs/manuale/manuale.html`, si rigenera con `node docs/manuale/genera-pdf.js`).

## Architettura

```
app/src/main/java/io/github/steve_linux/photograin/
├── math/      trasformazioni affini (pure Kotlin)
├── model/     ricetta, geometria, ritaglio, cronologia (pure Kotlin, testati sulla JVM)
├── render/    pipeline GPU: geometria → sfocatura separabile → colore; anteprima ed export a tasselli
├── data/      decodifica (anche per regioni e RAW), salvataggio ricette, esportazione
└── ui/        Jetpack Compose: home, editor, pannelli strumenti, overlay di ritaglio
app/src/main/cpp/
├── LibRaw/          sottomodulo git, versione 0.22.3
├── librtprocess/    sottomodulo git, demosaicizzazione e alte luci di RawTherapee
├── libjxl/          sottomodulo git, JPEG XL 0.12.0
├── libavif/, aom/   sottomoduli git, AVIF 1.4.2 con l'encoder AV1 libaom 3.15.2
├── raw_decoder.*    C++ portabile, senza dipendenze Android
├── raw_develop.*    RCD/AMaZE a strisce e ricostruzione delle alte luci, agganciati a LibRaw
├── dng_opcodes.*    correzioni dei DNG (mappe di guadagno, vignettatura, distorsione)
├── dng_writer.*     salvataggio DNG (Bayer o RGB lineare, 16 bit o virgola mobile)
├── hdr_radiance.*   unione HDR dei RAW in luce lineare, salvata come DNG in virgola mobile
├── pano_dng.*       panorama dei RAW salvato come DNG lineare
├── image_codec.*    C++ portabile: codifica JPEG XL/AVIF, decodifica JPEG XL
└── *_jni.cpp        collegamento JNI con l'app
```

La pipeline ha tre passaggi: **geometria** (orientamento EXIF, rotazione, raddrizzamento, ritaglio),
**sfocatura** su una copia ridotta (luminanza locale per luci/ombre, chiarezza e foschia) e **colore**
(tutte le regolazioni). I primi due dipendono solo dalla geometria, quindi muovere un cursore di colore
ricalcola soltanto l'ultimo passaggio.

Anteprima ed esportazione usano lo stesso codice e parametri relativi alla dimensione dell'immagine,
così il risultato esportato corrisponde a quello visto a schermo.

## Compilare

Serve JDK 17 o successivo, l'Android SDK (API 36) e l'NDK 27.0.12077973 con CMake 3.22.1
(Gradle li scarica da solo se mancano). LibRaw, librtprocess, libjxl, libavif e libaom sono sottomoduli git:

```
git submodule update --init    # dopo il clone, una volta
git -C app/src/main/cpp/libjxl submodule update --init third_party/highway third_party/brotli third_party/skcms
./gradlew assembleDebug        # APK di debug
./gradlew testDebugUnitTest    # test unitari
```

Ogni push su GitHub viene compilato da GitHub Actions (`.github/workflows/build.yml`), che pubblica
l'APK di debug come artefatto scaricabile.

## Licenza

Photograin è software libero: puoi ridistribuirlo e/o modificarlo secondo i termini della
GNU General Public License, versione 3 o (a tua scelta) qualsiasi versione successiva. Vedi [LICENSE](LICENSE).

Tutte le dipendenze (AndroidX, Jetpack Compose, Kotlin, kotlinx) sono Apache-2.0, compatibili con la GPL-3.0.
LibRaw è distribuita con doppia licenza LGPL-2.1 o CDDL-1.0; Photograin la usa secondo la LGPL-2.1,
compatibile con la GPL-3.0.
librtprocess (demosaicizzazione RCD e AMaZE e ricostruzione delle alte luci di RawTherapee) è
GPL-3.0-or-later.
libjxl (con highway, brotli e skcms), libavif e libaom sono BSD, compatibili con la GPL-3.0.
ncnn (BSD-3-Clause) con glslang (licenze BSD/MIT/Apache-2.0), il modello Real-ESRGAN (BSD-3-Clause)
il modello U²-Net (Apache-2.0), il modello MI-GAN (MIT) e il modello MobileSAM (Apache-2.0) sono
compatibili con la GPL-3.0, come i pacchetti facoltativi IS-Net, SCUNet e SAM 2.1 (Apache-2.0) e Volti
(YuNet, MIT, e SFace, Apache-2.0).
Nessuna dipendenza da Google Play Services o servizi proprietari.

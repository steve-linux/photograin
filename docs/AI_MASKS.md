# Maschere Persone e Paesaggio (IA)

Nel pannello Maschere, **Persone IA** e **Paesaggio IA** selezionano una parte della foto scelta
fra queste:

| Persone | Paesaggio |
| --- | --- |
| Pelle del viso, Pelle del corpo, Capelli, Abiti | Acqua (mare, lago, fiume, cascata, piscina) |
| Occhi, Iride e pupilla, Sopracciglia, Labbra, Denti | Vegetazione (alberi, prato, piante, fiori, campi) |
| | Montagne (anche colline), Architettura (edifici, muri, ponti, torri) |
| | Terreno naturale (terra, roccia, sabbia), Terreno artificiale (strade, marciapiedi, pavimenti, scale) |

Come le altre maschere automatiche si rifiniscono con Dipingi, Cancella e lazo, si invertono, si
restringono a un intervallo di colore o luminosità e si combinano (aggiungi, sottrai, interseca):
per esempio «Pelle del viso» + «Pelle del corpo» per tutta la pelle, oppure «Denti» con un
intervallo di luminosità per sbiancarli senza toccare la bocca scura. La selezione è di tutte le
persone della foto insieme.

I modelli non sono nell'APK: si importano una volta da **Impostazioni → Modelli IA**, come IS-Net,
dal file `photograin-masks.zip` della release
[`models-1`](https://github.com/steve-linux/photograin/releases/tag/models-1). Senza il pacchetto,
una maschera Persone o Paesaggio avvisa e resta dipingibile a mano. L'app non ha il permesso
INTERNET e non scarica nulla da sola.

## Come funziona

Tutto gira sul telefono, sulla CPU, con [ncnn](https://github.com/Tencent/ncnn), come gli altri
modelli. Per ogni anteprima ciascuna parte si calcola una volta sola e si riusa finché una maschera
la seleziona; l'esportazione usa le stesse maschere viste sullo schermo, l'elaborazione in serie e
le miniature le ricalcolano per ogni foto.

1. **Persone** ([`SceneSegmenter`](../app/src/main/java/io/github/steve_linux/photograin/data/SceneSegmenter.kt)):
   la foto, raddrizzata secondo l'EXIF, è vista come un quadrato di 256 pixel dal modello
   MediaPipe Selfie Multiclass, che per ogni pixel dà la probabilità di sfondo, capelli, pelle del
   corpo, pelle del viso, abiti e altro.
2. **Viso**: ogni gruppo di pixel «pelle del viso» abbastanza grande è un viso. Un quadrato
   attorno a esso, una volta e mezza il lato maggiore, è ritagliato dalla foto senza deformarla e
   passato al modello dei punti del viso di MediaPipe (Face Landmarker), che dà 478 punti e quanto
   è sicuro di vedere un viso. Dai contorni dei punti si disegnano occhi, sopracciglia, labbra
   (contorno esterno meno l'interno) e denti (l'interno della bocca); iride e pupilla sono il cerchio
   dei punti dell'iride, tagliato dal contorno dell'occhio.
3. **Paesaggio**: il modello DeepLab v3+ (MobileNetV2) addestrato su ADE20K vede la foto come un
   quadrato di 513 pixel e dà la probabilità di 150 classi su una griglia di 129×129; ogni parte è
   la somma delle sue classi (elenco in
   [`SceneRegion`](../app/src/main/java/io/github/steve_linux/photograin/model/SceneRegion.kt)).

Le probabilità tornano nelle coordinate della foto salvata e sulla griglia di 1024 pixel delle
maschere pennello; sotto 0,3 il pixel è fuori, sopra 0,6 è dentro, in mezzo sfuma. Se meno dello
0,2% del quadrato è sicuro la maschera resta vuota e l'app lo dice, così una foto senza acqua non
diventa «tutta acqua» per rumore.

## Il pacchetto

`photograin-masks.zip` (22,6 MB) contiene `people.ncnn.*` (pesi fp16), `face.ncnn.*` e
`landscape.ncnn.*` (pesi fp32: in fp16 i punti del viso si spostano di più di un pixel). Provenienza,
licenze e checksum in [MODELS.md](MODELS.md#maschere-ia-persone-e-paesaggio); si rigenera con
[`tools/masks/convert.sh`](../tools/masks/convert.sh) a partire dai file originali scaricati e
verificati con SHA-256. Due esecuzioni danno lo stesso zip.

La conversione passa da TensorFlow a ONNX (tf2onnx) e da ONNX a ncnn (pnnx).
[`tools/masks/fix_onnx.py`](../tools/masks/fix_onnx.py) riscrive le poche operazioni che pnnx non
traduce correttamente, senza cambiare il risultato: ridimensionamenti con fattore non intero o in
modalità `tf_half_pixel_for_nn`, padding dei canali, una somma su un asse (che pnnx tradurrebbe
come somma di tutto) e le finestre dell'attenzione del modello persone, che hanno una prima
dimensione diversa da 1 (ncnn non ha batch).

## Verifica

[`tools/masks/verify.py`](../tools/masks/verify.py) esegue ogni modello con il codice dell'app
(`scene.cpp`, compilato sul PC con ncnn e gli stessi livelli dell'app da
[`tools/masks/CMakeLists.txt`](../tools/masks/CMakeLists.txt)) e con l'originale (onnxruntime, o
TensorFlow per il modello del paesaggio), sulle stesse foto. Su cinque foto di prova (ritratti, una
scena sportiva, un lago con montagne, un cortile):

- persone: stessa classe sul 99,8–100% dei pixel, probabilità diverse in media di 0,0001–0,0013;
- punti del viso: entro 0,001 pixel;
- paesaggio: stessa classe sul 99,99–100% dei pixel, probabilità delle parti entro 0,001.

I test JVM (`SceneRegionTest`) coprono il calcolo delle probabilità, la ricerca dei visi, il
disegno di occhi, iridi e labbra, le otto orientazioni EXIF, il ritaglio e le ricette.

## Limiti

- Il modello Persone è pensato per ritratti e figure intere ben visibili: persone molto piccole,
  in controluce o coperte vengono selezionate male o per niente, e la griglia di 256 pixel dà bordi
  morbidi su capelli sottili (rifinire col pennello, o usare la maschera Soggetto con IS-Net).
- Occhi, labbra e denti richiedono un viso di almeno circa 8×8 pixel nella griglia del modello e
  abbastanza frontale; profili e visi molto inclinati possono mancare.
- Il modello Paesaggio è leggero (34% di mIoU su ADE20K): i confini fra classi simili (prato e
  campo, collina e montagna, muro e edificio) non sono netti e scene insolite possono confonderlo.
- Le persone non si scelgono una per una: la maschera vale per tutte.

## Licenze

- **MediaPipe Selfie Multiclass** e **Face Landmarker** (Google): Apache-2.0, come dichiarano le
  schede ufficiali dei modelli
  ([multiclasse](https://storage.googleapis.com/mediapipe-assets/Model%20Card%20Multiclass%20Segmentation.pdf),
  [Face Mesh V2](https://storage.googleapis.com/mediapipe-assets/Model%20Card%20MediaPipe%20Face%20Mesh%20V2.pdf)).
- **DeepLab v3+ MobileNetV2 ADE20K** (TensorFlow Model Garden): Apache-2.0, la licenza del
  repository `tensorflow/models` con cui i pesi sono pubblicati.

Apache-2.0 è compatibile con la GPL-3.0 o successive dell'app. Nota: il dataset ADE20K, su cui è
addestrato il modello del paesaggio, ha condizioni d'uso proprie per le immagini (ricerca e uso
non commerciale); i pesi sono però distribuiti da Google sotto Apache-2.0, come accade per gli
altri modelli già inclusi (U²-Net su DUTS, MI-GAN su Places2). Non si distribuisce nessuna
immagine del dataset.

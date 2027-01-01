# Modelli inclusi

## Real-ESRGAN (ingrandimento con IA)

`app/src/main/assets/models/realesr_general_x4v3.ncnn.{param,bin}` è il modello
**realesr-general-x4v3** di [Real-ESRGAN](https://github.com/xinntao/Real-ESRGAN)
(Xintao Wang et al.), architettura SRVGGNetCompact (32 convoluzioni da 64 canali, PReLU,
ingrandimento 4×), convertito per [ncnn](https://github.com/Tencent/ncnn) con pesi in fp16.

- **Licenza**: BSD-3-Clause, come il codice di Real-ESRGAN con cui i pesi sono pubblicati.
- **Pesi originali**: <https://github.com/xinntao/Real-ESRGAN/releases/download/v0.2.5.0/realesr-general-x4v3.pth>
  SHA-256 `8dc7edb9ac80ccdc30c3a5dca6616509367f05fbc184ad95b731f05bece96292`
- **Conversione**: [`tools/realesrgan/convert.py`](../tools/realesrgan/convert.py) con
  torch 2.14.1 e pnnx 20260526 (`pip install torch==2.14.1 pnnx==20260526`).
  L'architettura è copiata da Real-ESRGAN in `tools/realesrgan/srvgg_arch.py`.
- **File prodotti**:
  - `realesr_general_x4v3.ncnn.param` SHA-256 `b41dac5ec6a213cc6983792f5e66b066e906aead0e6eaed9bc4644b281186921`
  - `realesr_general_x4v3.ncnn.bin` SHA-256 `8fdd6052f8931091164a570ee7b5c5b2d1dcd991112d464eb9ae1a5b52ece553`

Per rigenerarli:

```sh
cd tools/realesrgan
curl -LO https://github.com/xinntao/Real-ESRGAN/releases/download/v0.2.5.0/realesr-general-x4v3.pth
python convert.py
cp realesr_general_x4v3.ncnn.param realesr_general_x4v3.ncnn.bin ../../app/src/main/assets/models/
```

Verificato rispetto a PyTorch: su un'immagine di prova l'uscita di ncnn differisce di al più
2 livelli su 255 (media 0,5).

### realesr-general-wdn-x4v3 (riduzione del rumore regolabile)

`app/src/main/assets/models/realesr_general_wdn_x4v3.ncnn.bin` sono i pesi di
**realesr-general-wdn-x4v3**, la stessa rete addestrata a togliere meno rumore, pubblicata con
Real-ESRGAN per regolare la riduzione del rumore (`--denoise_strength`). Usa lo stesso
`realesr_general_x4v3.ncnn.param`. L'app mescola i due insiemi di pesi quando carica il modello,
come fa Real-ESRGAN: `x4v3 · f + wdn · (1 − f)`, con `f` = 0,2 (bassa), 0,5 (media, il valore
predefinito di Real-ESRGAN) o 1 (alta, il solo x4v3, come prima).

- **Licenza**: BSD-3-Clause, come sopra.
- **Pesi originali**: <https://github.com/xinntao/Real-ESRGAN/releases/download/v0.2.5.0/realesr-general-wdn-x4v3.pth>
  SHA-256 `1641f8c4464b9f097c9fdda5589273713f67cf59f3d909e0bd688f0cee269dca`
- **Conversione**: [`tools/realesrgan/convert_wdn.py`](../tools/realesrgan/convert_wdn.py), che
  richiede solo numpy (legge il `.pth` senza torch e scrive i pesi nell'ordine del `.param`).
- **File prodotto**: `realesr_general_wdn_x4v3.ncnn.bin` SHA-256
  `bdd5bdc7da2c83411ced54c37a6646aebfe1b3f780bb7e6f877dd8934fbd3cc5`

```sh
cd tools/realesrgan
curl -LO https://github.com/xinntao/Real-ESRGAN/releases/download/v0.2.5.0/realesr-general-wdn-x4v3.pth
python convert_wdn.py
cp realesr_general_wdn_x4v3.ncnn.bin ../../app/src/main/assets/models/
```

## U²-Net-p (scontorno con IA)

`app/src/main/assets/models/u2netp.ncnn.{param,bin}` è il modello **u2netp**, la versione
leggera (1,1 milioni di parametri) di [U²-Net](https://github.com/xuebinqin/U-2-Net)
(Xuebin Qin et al., «U²-Net: Going Deeper with Nested U-Structure for Salient Object
Detection», 2020), convertito per ncnn. Trova il soggetto principale di una foto vista a
320×320 pixel; i pesi restano in fp32, perché in fp16 la maschera si sposta fino a 44 livelli su
255 lungo alcuni bordi.

- **Licenza**: Apache-2.0, come il codice di U²-Net con cui i pesi sono pubblicati.
- **Pesi originali**: `u2netp.pth` di U²-Net, nella versione ONNX pubblicata da
  [rembg](https://github.com/danielgatis/rembg) (MIT):
  <https://github.com/danielgatis/rembg/releases/download/v0.0.0/u2netp.onnx>
  SHA-256 `309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8`
- **Conversione**: [`tools/u2netp/convert.sh`](../tools/u2netp/convert.sh) con pnnx 20260526
  (`pip install pnnx==20260526`; per l'ONNX basta l'eseguibile, non serve torch).
- **File prodotti**:
  - `u2netp.ncnn.param` SHA-256 `faf6e6aa63b8934e7077f4100deeac5f590f64931da03b0000133e5895d1dc42`
  - `u2netp.ncnn.bin` SHA-256 `7e18d54080bc4560dff8f9b39f4a5b0392f6a104cf4d59b4c5d86bd24402c908`

Per rigenerarli:

```sh
cd tools/u2netp
curl -LO https://github.com/danielgatis/rembg/releases/download/v0.0.0/u2netp.onnx
sh convert.sh
cp u2netp.ncnn.param u2netp.ncnn.bin ../../app/src/main/assets/models/
```

Verificato rispetto a ONNX Runtime sulla stessa immagine 320×320: l'uscita di ncnn differisce di
al più 0,5 livelli su 255. La conversione è riproducibile: due esecuzioni danno file identici.

Per F-Droid, `u2netp.ncnn.bin` va aggiunto a `scanignore` nella ricetta di build, come il modello
Real-ESRGAN.

## MI-GAN (rimozione oggetti con IA)

`app/src/main/assets/models/migan.ncnn.{param,bin}` è il modello **MI-GAN** di Picsart AI
Research (Andranik Sargsyan et al., «MI-GAN: A Simple Baseline for Image Inpainting on Mobile
Devices», ICCV 2023), addestrato su Places2 a 512×512, convertito per ncnn con pesi in fp16.
Riempie con lo sfondo circostante la zona dipinta col pennello «Rimuovi»; l'app gli passa un
quadrato attorno alle pennellate, ridotto o ingrandito a 512 pixel, e incolla solo la parte
dipinta.

- **Licenza**: MIT, come il codice e i pesi di [MI-GAN](https://github.com/Picsart-AI-Research/MI-GAN).
- **Pesi originali**: l'esportazione TorchScript dei pesi Places2 a 512 pubblicata da
  [IOPaint](https://github.com/Sanster/IOPaint) (Apache-2.0):
  <https://github.com/Sanster/models/releases/download/migan/migan_traced.pt>
  SHA-256 `038b82d90416f1d1af232486d76d07665aecdd988e0f16090b1e11a61820b800`.
  Ingresso: 4 canali 512×512, cioè `0.5 - maschera` (1 nei buchi) e l'immagine RGB in -1..1 con
  i buchi azzerati; uscita: l'immagine RGB in -1..1.
- **Conversione**: [`tools/migan/convert.sh`](../tools/migan/convert.sh) con pnnx 20260526 e
  torch 2.9.0 (`pip install torch==2.9.0 pnnx==20260526`).
- **File prodotti**:
  - `migan.ncnn.param` SHA-256 `8b61bfd2457b5621bcef343333240a0b146fe5ccc2fdb6b8df5e4a748ad4a692`
  - `migan.ncnn.bin` SHA-256 `e63d3d1d6215b4c41994857dfc4f81bc5e6c7f0d4985230ba5a40adbf51be807`

Per rigenerarli:

```sh
cd tools/migan
curl -LO https://github.com/Sanster/models/releases/download/migan/migan_traced.pt
sh convert.sh
cp migan.ncnn.param migan.ncnn.bin ../../app/src/main/assets/models/
```

Verificato rispetto a PyTorch sulla stessa immagine con un buco di 150×140 pixel: con i pesi in
fp32 l'uscita di ncnn differisce di al più 0,002 livelli su 255; con i pesi in fp16, quelli
inclusi, di al più 11 livelli nella zona riempita (media 0,4), una differenza che non si vede in
un'area inventata dal modello e che dimezza il file (15 MB invece di 27). La conversione è
riproducibile: due esecuzioni danno file identici.

Per F-Droid, anche `migan.ncnn.bin` va aggiunto a `scanignore`.

## MobileSAM (selezione di un oggetto con un tocco)

`app/src/main/assets/models/mobilesam_encoder.ncnn.{param,bin}`,
`mobilesam_decoder.ncnn.{param,bin}` e `mobilesam_prompt.bin` sono il modello **MobileSAM**
(Chaoning Zhang et al., «Faster Segment Anything: Towards Lightweight SAM for Mobile
Applications», 2023), una versione leggera di Segment Anything di Meta con un encoder TinyViT,
convertito per ncnn con pesi in fp16. Su una maschera «Soggetto», un tocco sulla foto seleziona
l'oggetto sotto il dito al posto del soggetto principale; con «Cancella» un tocco esclude una
parte. L'encoder legge la foto una volta (1024 pixel sul lato lungo, dritta secondo l'EXIF),
qualche secondo; ogni tocco dopo passa solo dal decoder, una frazione di secondo.

- **Licenza**: Apache-2.0, come il codice e i pesi di
  [MobileSAM](https://github.com/ChaoningZhang/MobileSAM) e di
  [Segment Anything](https://github.com/facebookresearch/segment-anything) da cui deriva.
- **Pesi originali**: `weights/mobile_sam.pt` del repository MobileSAM, commit
  `f706ad9c4eb7f219c00d9050e46328518ffb65d2`,
  SHA-256 `6dbb90523a35330fedd7f1d3dfc66f995213d81b29a5ca8108dbcdd4e37d6c2f`.
- **Divisione**: [`tools/mobilesam/export.py`](../tools/mobilesam/export.py) esporta
  - l'encoder: immagine RGB normalizzata (media 123,675 / 116,28 / 103,53, deviazione 58,395 /
    57,12 / 57,375) in un quadrato 1024×1024, in alto a sinistra; uscita 256×64×64;
  - il decoder senza maschera di ingresso: l'immagine codificata, un token da 256 valori per
    tocco più uno «nessun punto», e la codifica di posizione delle 64×64 celle; uscita quattro
    maschere 256×256 con i loro punteggi. Con un tocco l'app prende la migliore delle tre
    alternative, con più tocchi la maschera unica;
  - `mobilesam_prompt.bin`: le 2×128 frequenze casuali della codifica di posizione, poi i token di
    un punto escluso, uno incluso, due angoli di riquadro e «nessun punto» (5×256), in float32
    little-endian. La codifica dei tocchi la calcola l'app (`app/src/main/cpp/selector.cpp`),
    così il decoder accetta un numero qualsiasi di tocchi.

  Lo script riscrive due funzioni di TinyViT senza cambiarne il risultato: la divisione in
  finestre usa al più 5 dimensioni (ncnn ne ha 4 oltre al batch) e l'attenzione tiene le
  finestre dietro un batch di 1, altrimenti pnnx ne appiattisce i livelli lineari.
- **Conversione**: [`tools/mobilesam/convert.sh`](../tools/mobilesam/convert.sh) con pnnx
  20260526, torch 2.9.0, torchvision 0.24.0 e timm 1.0.30.
- **File prodotti**:
  - `mobilesam_encoder.ncnn.param` SHA-256 `86de20e97f8090b4941bd64c2e8cad4a38842a5708822e3302dc9da1908fb007`
  - `mobilesam_encoder.ncnn.bin` SHA-256 `8615f54f7f3e4a2ee8a184495b0ba5089698df6d47ac8942622154455f88e4b1`
  - `mobilesam_decoder.ncnn.param` SHA-256 `bf0b0531d55d8a40e2768875a1a7b05674b96cfd2f11fc82cd876acbf664016f`
  - `mobilesam_decoder.ncnn.bin` SHA-256 `d6d93019aa3dd4259fa7d0644b4e0f3a2e127c3804cc36d7acd8df54d46d2486`
  - `mobilesam_prompt.bin` SHA-256 `713f6f9d53996e52b2e71a87edef77c0043279b20498c106e563e067e071e2d4`

Per rigenerarli:

```sh
cd tools/mobilesam
git clone https://github.com/ChaoningZhang/MobileSAM
git -C MobileSAM checkout f706ad9c4eb7f219c00d9050e46328518ffb65d2
cp MobileSAM/weights/mobile_sam.pt .
sh convert.sh
cp mobilesam_encoder.ncnn.* mobilesam_decoder.ncnn.* mobilesam_prompt.bin ../../app/src/main/assets/models/
```

Verificato rispetto a `SamPredictor` di PyTorch su una foto, con un tocco, con tre tocchi diversi
e con un tocco incluso più uno escluso, eseguendo `selector.cpp` con ncnn compilato con gli
stessi livelli dell'app: le maschere coincidono su più del 99,7% dei pixel (le differenze sono sul
bordo) e i valori differiscono di al più 0,09; i punteggi di al più 0,006. Sul PC (4 thread)
l'encoder richiede circa 2 secondi e il decoder 0,08. La conversione è riproducibile: due esecuzioni danno file identici.

Per F-Droid, anche `mobilesam_encoder.ncnn.bin`, `mobilesam_decoder.ncnn.bin` e
`mobilesam_prompt.bin` vanno aggiunti a `scanignore`.

# Pacchetti di modelli (da importare)

I modelli più grandi non sono nell'APK: si scaricano col browser dalla release
[`models-1`](https://github.com/steve-linux/photograin/releases/tag/models-1) e si importano da
Impostazioni → Modelli IA. L'app non ha il permesso INTERNET e non scarica nulla da sola.

Un pacchetto è uno zip, non compresso e con date fisse, che contiene i file ncnn del modello.
L'app lo accetta solo se il suo SHA-256 è quello scritto in
[`ModelPack.kt`](../app/src/main/java/io/github/steve_linux/photograin/model/ModelPack.kt),
così esegue esattamente il file pubblicato qui; lo estrae nella memoria privata dell'app, da cui
si può rimuovere in qualsiasi momento.

## IS-Net (scontorno preciso)

`photograin-isnet.zip` contiene `isnet.ncnn.param` e `isnet.ncnn.bin`: il modello **IS-Net**
(Xuebin Qin et al., «Highly Accurate Dichotomous Image Segmentation», ECCV 2022), nella versione
«general use» addestrata per lo scontorno di oggetti e persone, convertito per ncnn con pesi in
fp16. Quando è installato, la maschera «Soggetto» e «Rimuovi sfondo» usano lui invece di
U²-Net-p: i bordi su capelli e pelo sono più fini, ma lavora su 1024×1024 pixel e richiede circa
320 miliardi di operazioni, quindi sul telefono da qualche secondo a mezzo minuto.

- **Licenza**: Apache-2.0, come il codice e i pesi di [DIS](https://github.com/xuebinqin/DIS).
- **Pesi originali**: l'esportazione ONNX di `isnet-general-use` pubblicata da
  [rembg](https://github.com/danielgatis/rembg) (MIT):
  <https://github.com/danielgatis/rembg/releases/download/v0.0.0/isnet-general-use.onnx>
  SHA-256 `60920e99c45464f2ba57bee2ad08c919a52bbf852739e96947fbb4358c0d964a`.
  Ingresso: RGB 1024×1024, `v / 255 - 0,5`; uscita: la maschera 0..1 (la prima delle sette).
- **Conversione**: [`tools/isnet/convert.sh`](../tools/isnet/convert.sh) con pnnx 20260526.
- **File prodotti**:
  - `isnet_general_use.ncnn.param` SHA-256 `57e6bbcd1add009257da9c0821c57a159a7ed9fc92f4a07bd593d7f918d2abaa`
  - `isnet_general_use.ncnn.bin` SHA-256 `f623708a9a0b58acb4d1edbf9387a7ef0359a8d441bde451494f99328dc7f7fb`
  - `photograin-isnet.zip` (88 MB) SHA-256 `bfbde8053f32c2fdcd5115a0d7818ee1b2d0c49f3ec935028e7453ce6b180e73`

Per rigenerarlo:

```sh
cd tools/isnet
curl -LO https://github.com/danielgatis/rembg/releases/download/v0.0.0/isnet-general-use.onnx
sh convert.sh
```

e caricare `photograin-isnet.zip` nella release `models-1`. Verificato rispetto a onnxruntime
sulla stessa immagine, eseguendo `segmenter.cpp` con ncnn compilato con gli stessi livelli
dell'app: la maschera differisce in media di 0,0008 (su 1) e coincide su più del 99,9% dei
pixel. Sul PC (4 thread) richiede circa 2,5 secondi. La conversione è riproducibile: due
esecuzioni danno lo stesso zip.

A 1024 pixel le attivazioni sono grandi: con le convoluzioni veloci di ncnn (Winograd e sgemm)
il picco di memoria arriva a 2,3 GB sul PC, e su un Galaxy A52s (5,5 GB) il sistema chiudeva
l'app. `segmenter.cpp` le disattiva per i modelli dei pacchetti, legge i pesi dal file senza
tenerne una copia intera e, su ARM, conserva le attivazioni in fp16 (calcoli sempre in fp32): il
picco scende a circa 0,5 GB, misurato con ncnn compilato per aarch64 ed eseguito in qemu, con la
maschera ancora uguale a onnxruntime sul 99,96% dei pixel (differenza media 0,001). Se il
telefono ha meno di 1 GB libero, l'app usa U²-Net-p per quella volta.

## Perché non BiRefNet

Si è provato anche **BiRefNet** (MIT) nella versione leggera con backbone Swin-T, convertito per
ncnn come pacchetto della qualità alta del soggetto. Il modello è addestrato a 1024×1024 e a
512×512, la risoluzione che il telefono regge, dà spesso una maschera vuota: anche in PyTorch, su
paesaggi e su scene con più oggetti, e sullo stesso sasso cambia da pieno a vuoto a seconda di come
la foto è rimpicciolita. A 768 funziona ma su un Galaxy A52s richiede circa 35 secondi e 2,6 GB al
picco; a 1024 la memoria non basta. Il modello ufficiale addestrato a 512 (BiRefNet_512x512) usa
il backbone Swin-L: sul PC è lento quanto Swin-T a 768 e usa ancora più memoria. Per questo la
qualità alta del soggetto resta IS-Net.

## SAM 2.1 tiny e small (selezione oggetti)

`photograin-sam2-tiny.zip` e `photograin-sam2-small.zip` contengono `sam2_encoder.ncnn.{param,bin}`,
`sam2_decoder.ncnn.{param,bin}` e `sam2_prompt.bin`: il modello **SAM 2.1** di Meta (Nikhila Ravi
et al., «SAM 2: Segment Anything in Images and Videos», 2024) nelle taglie tiny e small, con
encoder Hiera, convertito per ncnn con pesi in fp16. Sono i modelli delle qualità **media** (tiny)
e **alta** (small) della selezione di un oggetto con un tocco, al posto di MobileSAM. L'app usa
solo la parte per le immagini, non quella per i video.

- **Licenza**: Apache-2.0, come il codice e i pesi di [SAM 2](https://github.com/facebookresearch/sam2).
- **Pesi originali**:
  <https://dl.fbaipublicfiles.com/segment_anything_2/092824/sam2.1_hiera_tiny.pt>
  SHA-256 `7402e0d864fa82708a20fbd15bc84245c2f26dff0eb43a4b5b93452deb34be69` e
  <https://dl.fbaipublicfiles.com/segment_anything_2/092824/sam2.1_hiera_small.pt>
  SHA-256 `6d1aa6f30de5c92224f8172114de081d104bbd23dd9dc5c58996f0cad5dc4d38`.
- **Divisione**: [`tools/sam2/export.py`](../tools/sam2/export.py) esporta, come per MobileSAM,
  - l'encoder: la foto stirata su un quadrato 1024×1024 (come fa `SAM2ImagePredictor`) e
    normalizzata come MobileSAM; uscite l'immagine codificata 256×64×64, con già aggiunto
    l'embedding «nessuna memoria», e le due mappe più fini che usa il decoder, 32×256×256 e
    64×128×128;
  - il decoder senza maschera di ingresso: l'immagine codificata, un token per tocco più uno
    «nessun punto», la codifica di posizione delle 64×64 celle e le due mappe fini; uscita
    quattro maschere 256×256 con i loro punteggi, scelte come per MobileSAM;
  - `sam2_prompt.bin`, nello stesso formato di `mobilesam_prompt.bin`.

  Lo script usa il codice di SAM 2 così com'è e ne riscrive per l'esportazione quattro funzioni
  senza cambiarne il risultato: l'attenzione di Hiera e quella del decoder come prodotti e
  softmax con le teste unite al batch, la divisione in finestre in 4 dimensioni, il pooling delle
  query su dati 3D, e la codifica di posizione a finestre come costante.
- **Conversione**: [`tools/sam2/convert.sh`](../tools/sam2/convert.sh) con pnnx 20260526, torch
  2.9.1, hydra-core e iopath, dal commit `2b90b9f5ceec907a1c18123530e92e794ad901a4` di SAM 2.
- **File prodotti** (il decoder è lo stesso nelle due taglie, con pesi diversi):
  - tiny: `sam2_encoder.ncnn.param` SHA-256 `00f20c1ca5f2f5d3dd717190feb05a590c30fd39352dff99be337cda2317c365`,
    `sam2_encoder.ncnn.bin` SHA-256 `ef72ef41473d013d7b46e2fca897688021ede445f02ecff0daf62f88c5dc08e7`,
    `sam2_decoder.ncnn.param` SHA-256 `fed92ec0b4966b01ed13c4979ec1db70359d08919f1828516bd944a01c3e97e8`,
    `sam2_decoder.ncnn.bin` SHA-256 `1747fa1e809d55604c07b86a8a1ecfaa420e29110e41c28b5eca5da8d976a97c`,
    `sam2_prompt.bin` SHA-256 `be1fae6f5b6c1b3f91511a8ff0f699396e6ded2ea97552f113aad289ff762890`;
    `photograin-sam2-tiny.zip` (88 MB) SHA-256 `f6f709983cf810afa9a0fde0a354fc9106ee429654e4f24d5af856a2c4fbf32e`
  - small: `sam2_encoder.ncnn.param` SHA-256 `06dd2276ca08255bf3e66ac5be83d00935b5153f6ac42bb0e8a4da6e0177bd7c`,
    `sam2_encoder.ncnn.bin` SHA-256 `0ebd5d568cd027c0945cd75f5d637b32ebbd1edd40b449130d656441aaeebb32`,
    `sam2_decoder.ncnn.param` SHA-256 `fed92ec0b4966b01ed13c4979ec1db70359d08919f1828516bd944a01c3e97e8`,
    `sam2_decoder.ncnn.bin` SHA-256 `91ec410b9b92e68c14a37f63bd46a1026a87764bbcaf1e1821362cf1b7f3bb53`,
    `sam2_prompt.bin` SHA-256 `3a43a0abba1d02eaded6e7b22bfedb5c221e9d077696c8680229504282305efc`;
    `photograin-sam2-small.zip` (102 MB) SHA-256 `7e62d7cf5a7c83fbf7a2fba4e24be34c1a2641f095546b3a2f4938a28de88345`

Per rigenerarli:

```sh
cd tools/sam2
git clone https://github.com/facebookresearch/sam2
git -C sam2 checkout 2b90b9f5ceec907a1c18123530e92e794ad901a4
curl -LO https://dl.fbaipublicfiles.com/segment_anything_2/092824/sam2.1_hiera_tiny.pt
curl -LO https://dl.fbaipublicfiles.com/segment_anything_2/092824/sam2.1_hiera_small.pt
sh convert.sh tiny
sh convert.sh small
```

e caricare i due zip nella release `models-1`. Verificato rispetto a `SAM2ImagePredictor` di
PyTorch su una foto con un tocco, con ncnn 20260526 dal modulo Python e la stessa preparazione di
`selector.cpp`: le tre maschere coincidono su più del 99,98% dei pixel, i valori differiscono di
al più 0,08 e i punteggi di al più 0,001. Sul PC (4 thread) l'encoder richiede circa 2,5 secondi
(tiny) o 2,9 (small), il decoder 0,07–0,09. L'app li usa se ha almeno 1 GB libero, altrimenti
passa alla taglia sotto o a MobileSAM. La conversione è riproducibile: due esecuzioni danno lo
stesso zip.

## SCUNet (riduzione rumore con IA)

`photograin-denoise.zip` contiene `scunet.ncnn.param` e `scunet.ncnn.bin`: il modello **SCUNet**
(Kai Zhang et al., «Practical Blind Image Denoising via Swin-Conv-UNet and Data Synthesis»,
Machine Intelligence Research 2023), nella versione `scunet_color_real_psnr` addestrata a togliere
il rumore di foto vere (rumore di sensore, di elaborazione e di compressione JPEG), convertito per
ncnn con pesi in fp16. Con il pacchetto installato compare il cursore «Riduzione rumore IA» in
Dettagli → Rumore: l'app elabora l'anteprima una volta, poi il cursore mescola il risultato con la
foto (0 = spento, 100 = tutto il risultato). All'esportazione, anche in serie, il modello lavora
sull'originale a piena risoluzione prima di ogni altra regolazione (`AiDenoiseSource`).

- **Licenza**: Apache-2.0, come il codice e i pesi di [SCUNet](https://github.com/cszn/SCUNet)
  (l'architettura è copiata in `tools/scunet/scunet_arch.py`).
- **Pesi originali**: <https://github.com/cszn/KAIR/releases/download/v1.0/scunet_color_real_psnr.pth>
  SHA-256 `fa78899ba2caec9d235a900e91d96c689da71c42029230c2028b00f09f809c2e`.
  Ingresso: RGB 0..1; uscita: RGB 0..1 senza rumore.
- **Conversione**: [`tools/scunet/convert.sh`](../tools/scunet/convert.sh) con pnnx 20260526,
  torch 2.9.0, timm 1.0.30 ed einops (`pip install torch==2.9.0 pnnx==20260526 timm==1.0.30 einops`).
  [`export.py`](../tools/scunet/export.py) riscrive l'attenzione a finestre senza cambiarne il
  risultato (al più 3·10⁻⁷ di differenza rispetto all'originale): al più 4 dimensioni, come vuole
  ncnn, la maschera delle finestre spostate come due piccole costanti invece di una da decine di MB,
  e l'attenzione come `F.scaled_dot_product_attention`, che pnnx traduce nel layer `SDPA` di ncnn.
  `SDPA` gira sulla GPU con Vulkan; i due `MatMul` per blocco che sostituisce (56 in tutto) ncnn li
  esegue solo sulla CPU, e ogni tassello faceva avanti e indietro tra GPU e CPU 28 volte. Il modello lavora
  su tasselli fissi di 256×256 pixel; `app/src/main/cpp/denoiser.cpp` li sovrappone di 48 pixel e
  li sfuma l'uno nell'altro, rispecchia i bordi delle immagini più piccole e aggiunge alla foto solo la
  differenza calcolata dal modello, così i valori oltre 0..1 dei RAW conservano il loro margine.
- **Descrizione nell'app**: dal pacchetto l'app legge solo i pesi (`scunet.ncnn.bin`); la
  descrizione del modello è `app/src/main/assets/models/scunet.ncnn.param`, che `convert.sh` copia lì.
  Così la descrizione può cambiare senza un nuovo pacchetto: con l'attenzione in `SDPA` i pesi sono
  rimasti identici byte per byte, e il pacchetto già pubblicato vale ancora.
- **File prodotti**:
  - `scunet.ncnn.param` (nell'app) SHA-256 `19be635b072ae07511eb486c42393eeb437d444b202e1b27c1ff1bb8a263db1c`
  - `scunet.ncnn.bin` SHA-256 `9a99eaadc01e70d52acb2748e78ab21c183847af0daafe3a692cb770ffcf0fa8`
  - `photograin-denoise.zip` pubblicato (39 MB) SHA-256 `9a791008cadfebc43798a99994d5212117d86dbc49f4b222c098e8be9fadad0d`,
    con la prima descrizione (`01a04357…`, attenzione in `MatMul`) che l'app non usa più. Rigenerato
    oggi contiene la descrizione nuova e ha SHA-256 `732ab225a38c451e5a0df1437ccfed4bc7ca54c6747a7b7b77340fb253a1e45c`:
    non serve ripubblicarlo, e l'app riconosce solo quello pubblicato.

Per rigenerarlo:

```sh
cd tools/scunet
curl -LO https://github.com/cszn/KAIR/releases/download/v1.0/scunet_color_real_psnr.pth
sh convert.sh
```

La conversione è riproducibile: due esecuzioni danno gli stessi file. Se cambiano i pesi, caricare
`photograin-denoise.zip` nella release `models-1` e aggiornare `ModelPack.DENOISE`.

Verifiche sul PC:
- su un tassello, ncnn sulla CPU in fp32 differisce da PyTorch di al più 0,4 livelli su 255 (media 0,1);
  la descrizione con `SDPA` differisce da quella con `MatMul` di al più 0,02 livelli (media 0,000);
- con Vulkan (lavapipe), attivazioni in fp16 e calcoli in fp32, come nell'app, di al più 0,2 livelli
  (0,34 con `SDPA`, media 0,02)
  rispetto alla CPU; con anche i calcoli in fp16 lo scarto sale a 2,5 livelli, per questo restano in
  fp32. Le attivazioni non superano 125 in valore assoluto, quindi l'fp16 non va in overflow;
- su una foto di 448×640 elaborata a tasselli da `denoiser.cpp`, il risultato differisce da quello
  di PyTorch sull'immagine intera in media di 0,5 livelli, senza giunture visibili.

Costo: circa 160 miliardi di operazioni per tassello, cioè circa 2,5 milioni per pixel. Sul PC (4
thread, CPU) un tassello richiede circa 1,6 secondi; su un telefono con Vulkan ci si aspetta da
qualche secondo a circa un minuto per l'anteprima (2560 pixel sul lato lungo) e qualche minuto per una
foto da 12 megapixel sulla sola CPU. Misurato su un Galaxy A52s (Adreno 642L) con Vulkan: 8,9 s per
tassello con l'attenzione in `MatMul`, 7,8 s con `SDPA`; le istruzioni subgroup di ncnn, che su quella
GPU davano colori persi e una trama a griglia, sono spente (`use_subgroup_ops = false`, anche per
Real-ESRGAN). Memoria: circa 0,45 GB sul PC per un tassello in fp32; senza GPU
l'app richiede 600 MB liberi, altrimenti avvisa invece di farsi chiudere dal sistema.

## Cielo IA (beta)

`app/src/main/assets/models/skyseg.ncnn.{param,bin}` è il piccolo modello pubblico per il cielo
(U²-Net-p) di [xiongzhu666/Sky-Segmentation-and-Post-processing](https://github.com/xiongzhu666/Sky-Segmentation-and-Post-processing),
revision `1f7811b32b64ddc957269defff84bc87a3f0b74f`. È distinto dai pesi U²-Net-p per il soggetto.

- **Licenza**: MIT, copyright 2021 xiongzhu666. Copia in `tools/sky/LICENSE` e nel pacchetto
  dell’app, `assets/models/skyseg.LICENSE.txt`; credito anche nelle Impostazioni.
- **Originali**: `skysegsmall_sim-opt-fp16.param` e `skysegsmall_sim-opt-fp16.bin` nel repository
  e nella revisione indicati. Lo script [tools/sky/fetch.py](../tools/sky/fetch.py) verifica i
  checksum originali e cambia soltanto i nomi dei blob `input.1` → `in0`, `1959` → `out0`.
  Non converte né riaddestra i pesi.
- **Input**: RGB 384×384, `(pixel / 255 - media) / deviazione`, medie 0,485 / 0,456 / 0,406,
  deviazioni 0,229 / 0,224 / 0,225, come nel demo ncnn originale.
- **Output**: probabilità sigmoid del cielo, senza normalizzazione min/max per immagine.
  I pesi sono fp16; inferenza CPU con attivazioni fp32. Nessun download o permesso INTERNET.
- **SHA-256 originali**:
  - param: `7af3523130445db42d94503558c08ce991932f843b92e4e921c99d732768895e`
  - bin: `ff1e18f71dc0a0cf8a56b634c59f68d296deffd015cbed27a6d5e302f991faf2`
- **SHA-256 inclusi**:
  - `skyseg.ncnn.param`: `f08be25ad568990c631c1355e99c1efebd4d9c840fca891825575ede93b5e22b`
  - `skyseg.ncnn.bin`: `ff1e18f71dc0a0cf8a56b634c59f68d296deffd015cbed27a6d5e302f991faf2`

È il modello piccolo/demo, non quello ad alta precisione non pubblicato dall’autore. Scene
complesse e immagini senza cielo possono produrre falsi positivi. Limitazioni e verifica in
[SKY_SELECTION.md](SKY_SELECTION.md). Per F-Droid aggiungere `skyseg.ncnn.bin` a `scanignore`
come gli altri modelli inclusi.

## Maschere IA (persone e paesaggio)

`photograin-masks.zip` contiene tre modelli, convertiti per ncnn da
[`tools/masks/convert.sh`](../tools/masks/convert.sh) con tensorflow-cpu 2.22.0, tf2onnx 1.17.0,
onnx 1.23.2 e pnnx 20260526 (`pip install tensorflow-cpu==2.22.0 tf2onnx==1.17.0 onnx==1.23.2
pnnx==20260526`). Funzionamento, verifica e limiti in [AI_MASKS.md](AI_MASKS.md).

- **`people.ncnn.*`**: MediaPipe **Selfie Multiclass 256×256** (Google, 2023): sfondo, capelli,
  pelle del corpo, pelle del viso, abiti, altro. Pesi fp16.
  - **Licenza**: Apache-2.0 (scheda del modello).
  - **Originale**: <https://storage.googleapis.com/mediapipe-models/image_segmenter/selfie_multiclass_256x256/float32/1/selfie_multiclass_256x256.tflite>
    SHA-256 `c6748b1253a99067ef71f7e26ca71096cd449baefa8f101900ea23016507e0e0`.
    Ingresso RGB 256×256 in 0..1; uscita 256×256×6 (punteggi prima del softmax).
- **`face.ncnn.*`**: il modello dei punti del viso (`face_landmarks_detector.tflite`) di MediaPipe
  **Face Landmarker v2** (Face Mesh V2 con iridi, 478 punti). Pesi fp32.
  - **Licenza**: Apache-2.0 (scheda del modello).
  - **Originale**: <https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task>
    SHA-256 `64184e229b263107bc2b804c6625db1341ff2bb731874b0bcc2fe6544e0bc9ff`, da cui si estrae
    solo il modello dei punti. Ingresso RGB 256×256 in 0..1 (il viso con un po' di margine); uscite
    i 478 punti (x, y, z in pixel del quadrato) e il punteggio di presenza di un viso.
- **`landscape.ncnn.*`**: **DeepLab v3+ MobileNetV2** addestrato su ADE20K
  (`deeplabv3_mnv2_ade20k_train_2018_12_03`, TensorFlow Model Garden). Pesi fp32.
  - **Licenza**: Apache-2.0, come il repository [tensorflow/models](https://github.com/tensorflow/models).
  - **Originale**: <https://storage.googleapis.com/download.tensorflow.org/models/deeplabv3_mnv2_ade20k_train_2018_12_03.tar.gz>
    SHA-256 `9565ccd0f43dc5fa92e4b99537049890c27e420527a76f28265e861c6f55776c`. Si usa il grafo
    congelato da `sub_7` (la foto già 513×513 in -1..1) a `logits/semantic/BiasAdd` (151 classi su
    129×129), senza la preelaborazione e il ridimensionamento finale del grafo.
- **File prodotti**:
  - `people.ncnn.param` SHA-256 `6a14e09f042b74dad6061288daa3e0b4a25c8d10fc3ccb97f818160602486072`
  - `people.ncnn.bin` SHA-256 `874c210f7507998bd683be012109861eec55e713f27bfa6cd1076473cd7c7ae2`
  - `face.ncnn.param` SHA-256 `c06c23e18fab69d61af23b534b5ef1d9c4d07cb48c9c1c6fe6206da710c50aa4`
  - `face.ncnn.bin` SHA-256 `3dbf24820e7aab0bf102f6ae57e3e2ea1f81bd094b772ac184f34d028b56a063`
  - `landscape.ncnn.param` SHA-256 `241685aec917ff64d7301302d5406a6252f1a0c834c60f803f12334a79ec388c`
  - `landscape.ncnn.bin` SHA-256 `b3391cb91bc4e0923e3dbded2cf20e5fa146aac9d9c4451f88e8b15d810a94e1`
  - `photograin-masks.zip` (22,6 MB) SHA-256 `951ed1cbd0b38836834a354870332761eb8eafdd7e82c7b66601a0c9d118bdae`

Per rigenerarlo:

```sh
cd tools/masks
sh convert.sh
```

e caricare `photograin-masks.zip` nella release `models-1`.

## Depth Anything V2 Small (profondità)

`photograin-depth.zip` contiene `depth.ncnn.param` e `depth.ncnn.bin`: il modello **Depth Anything
V2 Small** (Lihe Yang et al., «Depth Anything V2», NeurIPS 2024), un ViT-S DINOv2 con testa DPT
(25 milioni di parametri), convertito per ncnn con pesi in fp16. Stima la profondità relativa di
una foto (l'inverso della distanza, a meno di scala e spostamento) per le maschere «Intervallo di
profondità» e la sfocatura obiettivo con profondità.

- **Licenza**: Apache-2.0. Attenzione: solo la versione Small lo è; Base, Large e Giant sono
  CC-BY-NC-4.0 e non si possono usare.
- **Pesi originali**: la versione per la libreria transformers,
  [depth-anything/Depth-Anything-V2-Small-hf](https://huggingface.co/depth-anything/Depth-Anything-V2-Small-hf),
  commit `5426e4f0f36572d16453bbda7a8389317b1bef99`:
  - `config.json` SHA-256 `c56698d3643dde1f83ea2212759e6b31a22b8f827246a36dd007ee8a22b3ff75`
  - `model.safetensors` SHA-256 `3152477ce0d8d6978d76b995120de97cb5b928701fd0f817769f59e249a16b70`

  Ingresso: RGB 518×518 (multiplo dei blocchi da 14 pixel del ViT), normalizzato con media
  0,485 / 0,456 / 0,406 e deviazione 0,229 / 0,224 / 0,225; uscita: 518×518 valori, più grandi
  per ciò che è più vicino.
- **Conversione**: [`tools/depth/convert.sh`](../tools/depth/convert.sh) con torch 2.9.0,
  transformers 5.26.0 e pnnx 20260526 (`pip install torch==2.9.0 transformers==5.26.0
  pnnx==20260526 ncnn`); scarica gli originali e ne controlla lo SHA-256.
  [`export.py`](../tools/depth/export.py) traccia il modello a 518×518, [`verify.py`](../tools/depth/verify.py)
  confronta ncnn con PyTorch.
- **File prodotti**:
  - `depth.ncnn.param` SHA-256 `785691202c905046f10862eba906d41445f617420a86897e827fe597bdaa7586`
  - `depth.ncnn.bin` SHA-256 `0287ccf554653779e78308217210c9436e71435a499b19b4b2a730772fd49598`
  - `photograin-depth.zip` (51 MB, 50 604 952 byte) SHA-256 `aec771af22250ddcdd9a665b490d3a7ec2b17d6e6ca23660b901017591fbbe12`
## Volti (vista Persone)

`photograin-faces.zip` contiene due modelli dell'[OpenCV Model Zoo](https://github.com/opencv/opencv_zoo),
convertiti per ncnn da [`tools/faces/convert.sh`](../tools/faces/convert.sh) con pnnx 20260526 e
onnx (`pip install pnnx==20260526 onnx`). Servono solo alla scheda Persone, che è spenta finché
l'utente non la attiva; l'app li carica solo allora.

- **`yunet.ncnn.*`**: **YuNet** (Shiqi Yu et al., «YuNet: A Tiny Millisecond-level Face Detector»,
  Machine Intelligence Research 2023), versione `2023mar`. Trova i volti in un quadrato di
  640×640 pixel (la foto ridotta in alto a sinistra, il resto nero) e per ognuno dà riquadro,
  punteggio e cinque punti: occhi, punta del naso, angoli della bocca. Ingresso BGR 0..255;
  uscite: per le griglie da 8, 16 e 32 pixel, probabilità di classe e di oggetto, riquadro e punti,
  decodificati in `FaceDetection.kt` come fa `FaceDetectorYN` di OpenCV (punteggio
  √(classe·oggetto) ≥ 0,9, sovrapposizioni oltre 0,3 scartate). Pesi fp16, 110 kB.
  - **Licenza**: MIT, copyright 2020 Shiqi Yu (file `LICENSE` della cartella del modello nello zoo).
  - **Originale**: <https://media.githubusercontent.com/media/opencv/opencv_zoo/main/models/face_detection_yunet/face_detection_yunet_2023mar.onnx>
    SHA-256 `8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4`.
- **`sface.ncnn.*`**: **SFace** (Yaoyao Zhong et al., «SFace: Sigmoid-Constrained Hypersphere
  Loss for Robust Face Recognition», IEEE TIP 2021), una MobileFaceNet. Legge il volto allineato
  in 112×112 pixel (RGB 0..255) e dà 128 numeri: due volti della stessa persona hanno coseno alto.
  L'allineamento (`FaceAlignment.kt`) è la similitudine (rotazione, scala uniforme, spostamento)
  che porta i cinque punti di YuNet il più vicino possibile al modello di ArcFace, come in
  `FaceRecognizerSF` di OpenCV. Pesi fp16, 19 MB.
  - **Licenza**: Apache-2.0 (file `LICENSE` della cartella del modello nello zoo).
  - **Originale**: <https://media.githubusercontent.com/media/opencv/opencv_zoo/main/models/face_recognition_sface/face_recognition_sface_2021dec.onnx>
    SHA-256 `0ba9fbfa01b5270c96627c4ef784da859931e02f04419c829e83484087c34e79`.
  - [`fix_onnx.py`](../tools/faces/fix_onnx.py) toglie il dropout (che in inferenza non fa nulla)
    e fonde l'ultima batch norm nel livello completamente connesso che la segue: il risultato non
    cambia (al più 2·10⁻⁶ con onnxruntime) e all'app non serve il livello BatchNorm di ncnn.
- **File prodotti**:
  - `yunet.ncnn.param` SHA-256 `b5b3d417feee8493f735eb95b82cca07a6ddf2652c7c6e9171b69506d57b1700`
  - `yunet.ncnn.bin` SHA-256 `203db997aa617f13fae3e0c7e2b137e997825a18c3121b8d96c65c9a19a90e7b`
  - `sface.ncnn.param` SHA-256 `7c4f8f749bcf40fe6ced23c62803ed723b341bdd7de59e7cfbf07fb492357552`
  - `sface.ncnn.bin` SHA-256 `f06efb2085beecd74569a128b9daf3babfd40e233eb6c07544e53842765578f3`
  - `photograin-faces.zip` (19,4 MB) SHA-256 `19f153cb9a07b9c68fc8c70b47ee0c05b71c5c6f1a3a9ba30205e912065ec6de`

Per rigenerarlo:

```sh
cd tools/depth
sh convert.sh
```

e caricare `photograin-depth.zip` nella release `models-1`. Verificato rispetto a PyTorch sullo
stesso ingresso, con ncnn in fp32 sulla CPU come nell'app: con i pesi in fp32 l'uscita differisce
di al più 0,001 livelli su 255 (sull'intervallo dei valori); con i pesi in fp16, quelli inclusi,
di al più 2,4 livelli (media 1,5), quasi tutto uno spostamento uniforme (deviazione 0,4 livelli)
che l'app toglie comunque: dopo aver riportato i valori a 0..1 la differenza massima è 0,7 livelli
e la correlazione con PyTorch 0,99999. Il modello richiede circa 117 miliardi di operazioni.

Nell'app ([`DepthEstimator`](../app/src/main/java/io/github/steve_linux/photograin/data/DepthEstimator.kt),
[`DepthMap`](../app/src/main/java/io/github/steve_linux/photograin/model/DepthMap.kt)) la foto,
raddrizzata secondo l'EXIF, viene schiacciata nel quadrato 518×518; l'uscita è riportata a 0..1
tra il 1° e il 99° percentile (0 la cosa più lontana della foto, 1 la più vicina), girata come la
foto salvata e ingrandita alla griglia delle maschere (1024 pixel sul lato lungo). Il modello vede
la foto a bassa risoluzione, quindi i bordi della profondità sono morbidi: un filtro guidato (He,
Sun e Tang, 2010) con la luminosità della foto, raggio 6 celle, li allinea ai bordi veri. La
sfocatura con profondità è una maschera di profondità invertita con la sfocatura obiettivo:
nitida nell'intervallo a fuoco, poi sempre più sfocata con la differenza di inverso della
distanza, come la sfocatura di un obiettivo vero, fino al massimo del cursore.
cd tools/faces
sh convert.sh
```

e caricare `photograin-faces.zip` nella release `models-1`. La conversione è riproducibile: due
esecuzioni danno lo stesso zip.

**Verifica** ([`tools/faces/verify.py`](../tools/faces/verify.py), con `masks_probe` compilato da
`tools/masks`, cioè lo stesso `scene.cpp` dell'app e ncnn con gli stessi livelli): su quattro foto
con sei volti, ncnn trova gli stessi volti di onnxruntime (le uscite grezze di YuNet differiscono di
al più 0,06, senza effetto sui volti trovati) e le caratteristiche di SFace hanno coseno ≥ 0,99998
con quelle di onnxruntime. Sulla foto di prova di SFace (una persona da vicino, poi la stessa in un
gruppo di cinque, con il volto di 29×37 pixel) la stessa persona ha coseno 0,49, le altre coppie al
più 0,27.

**Raggruppamento** (`FaceIndex.kt`): ogni volto nuovo va alla persona il cui volto medio gli
somiglia di più, da un coseno di 0,363 in su (la soglia di OpenCV per SFace), altrimenti diventa una
persona nuova; due volti della stessa foto non vanno mai alla stessa persona. Dopo ogni gruppo di
foto, le persone senza nome i cui volti medi hanno coseno ≥ 0,45 si uniscono, tranne se compaiono
insieme in una foto o se l'utente ha detto che un volto non è di quella persona. I nomi, le unioni e
i «Non è questa persona» dell'utente restano: un volto rifiutato non torna più alla stessa persona.
Si analizzano le foto della Galleria (se l'app può leggerle) e quelle modificate, a 1024 pixel sul
lato lungo; un volto più piccolo di 14 pixel nel quadrato di YuNet (circa un ventesimo della foto) è
ignorato, perché troppo piccolo per riconoscerlo.

**Privacy**: tutto avviene sul telefono e l'app non ha il permesso INTERNET. I volti trovati (riquadro
e 128 numeri ciascuno), le persone e i nomi sono in `no_backup/faces/index.bin`, che Android non copia
mai nei backup né nel trasferimento a un nuovo telefono; l'interruttore è in `faces.xml`, escluso
dalle regole di backup. Impostazioni → Persone → «Cancella tutti i dati dei volti» cancella il file;
spegnendo Persone si può scegliere se cancellarli o tenerli.

**Limiti**: le soglie sono quelle consigliate per SFace e sono state provate su poche foto; con
luce scarsa, volti di profilo, occhiali scuri o bambini che crescono una persona può risultare divisa
in più gruppi (si uniscono con «Unisci») o, più di rado, due persone simili possono finire insieme
(si separano con «Non è questa persona»). YuNet vede volti da circa 10 a 300 pixel nel suo quadrato:
in una foto di gruppo molto ampia i volti lontani possono sfuggire.

## Stili artistici (DCT-Net, Fast Neural Style, Magenta)

`photograin-styles.zip` contiene i modelli degli stili artistici di Stili → Artistici
([`ArtStyle`](../app/src/main/java/io/github/steve_linux/photograin/model/ArtStyle.kt)), convertiti
per ncnn con pesi in fp16 da [`tools/styles/convert.sh`](../tools/styles/convert.sh). Lo stile
«Fumetto» non è nel pacchetto: è un filtro scritto per Photograin (`comicFilter` in
`app/src/main/cpp/stylizer.cpp`): levigatura bilaterale che conserva i bordi, luminosità divisa in
bande morbide e contorni da una differenza di gaussiane, come in Winnemöller, Olsen e Gooch,
«Real-Time Video Abstraction», SIGGRAPH 2006. Nello stesso file, senza modelli né dati esterni:
«Pop art» (`popArtFilter`: bande di luminosità in colori saturi, retino a punti a 45° nelle ombre,
contorni), «Pixel art» (`pixelArtFilter`: media a blocchi e pochi livelli per canale, portata sulla
foto col pixel più vicino), «Acquerello» (`watercolorFilter`: velature spostate da un rumore
frattale, pigmento che si accumula sui bordi, grana della carta) e «Pittura a olio»
(`oilPaintFilter`: filtro di Kuwahara, Kuwahara et al. 1976, e rilievo illuminato da sinistra in
alto). Questi quattro, che hanno trame proprie, sono portati sulla foto così come sono
(`directMaps`) invece che col filtro guidato, che farebbe riaffiorare i dettagli della foto.

- **DCT-Net** (Yifang Men et al., «DCT-Net: Domain-Calibrated Translation for Portrait
  Stylization», SIGGRAPH 2022), Alibaba DAMO Academy: cinque stili cartoon, Anime, 3D, Disegno a
  mano, Schizzo e Artistico. Ognuno è una U-Net di 1,5 milioni di parametri per la foto intera
  (`cartoon_bg`) e, per Anime e Disegno a mano, una seconda per i volti (`cartoon_h`; negli altri
  stili è la stessa).
  - **Esclusi**: gli stili `sd-design` e `sd-illustration`, benché ModelScope li dia come
    Apache-2.0: gli autori li hanno addestrati su immagini generate con Stable Diffusion, e la sua
    licenza CreativeML OpenRAIL-M considera «derivato» anche un modello addestrato su dati sintetici
    prodotti dal modello, con i suoi limiti d'uso, che non sono una licenza libera.
  - **Licenza**: Apache-2.0, come il [codice](https://github.com/menyifang/DCT-Net) e i modelli su
    ModelScope (`damo/cv_unet_person-image-cartoon*_compound-models`, licenza «Apache License 2.0»).
    Il testo della licenza è nel pacchetto (`LICENSE-DCT-Net.txt`).
  - **Originali**: i grafi TensorFlow congelati `cartoon_bg.pb` e `cartoon_h.pb` (per Anime
    `cartoon_anime_bg.pb` e `cartoon_anime_h.pb`) e la maschera `alpha.jpg` dei modelli di ModelScope,
    con gli SHA-256 in `convert.sh`.
  - **Conversione**: [`export_dct.py`](../tools/styles/export_dct.py) legge i pesi dal grafo e
    ricostruisce il generatore in PyTorch come lo esegue TensorFlow: padding «SAME» (una riga e una
    colonna dopo, per le convoluzioni con passo 2) e ingrandimento bilineare 2× senza centri a metà
    pixel, scritto come una deconvoluzione per canale con pesi fissi. Differisce dal grafo di al più
    2·10⁻⁵. Il filtro guidato finale del grafo (raggio 1, eps 0,005) è fatto in C++ nell'app.
  - **Nell'app** (`Stylizer` in `stylizer.cpp`): BGR in -1..1, bianco oltre la foto fino a un
    multiplo di 16 come nella pipeline di DCT-Net; su una copia di 1280 pixel sul lato lungo, a
    tasselli di 512 pixel con 64 di margine (il modello è tutto convolutivo e la sua portata è minore),
    che danno lo stesso risultato della foto intera. Con il pacchetto Volti, YuNet trova i volti
    (occhi distanti almeno 20 pixel); ognuno è allineato sui suoi cinque punti nel quadrato di
    288 pixel della pipeline di DCT-Net (`warp_and_crop_face`, rapporto 0,75), passa dal modello dei
    volti e torna al suo posto sfumato con la maschera del pacchetto.
- **Fast Neural Style** (Justin Johnson et al., «Perceptual Losses for Real-Time Style Transfer
  and Super-Resolution», ECCV 2016), l'implementazione di
  [pytorch/examples](https://github.com/pytorch/examples/tree/main/fast_neural_style) con
  instance norm: cinque dipinti, Caramella (candy), Mosaico, Puntinismo, Colori di pioggia
  (rain princess) e Udnie (dal quadro di Francis Picabia, 1913).
  - **Licenza**: BSD-3-Clause, come pytorch/examples con cui sono pubblicati i pesi; la versione
    ONNX dell'[ONNX Model Zoo](https://huggingface.co/onnxmodelzoo) è Apache-2.0. Il testo della
    licenza BSD è nel pacchetto (`LICENSE-fast-neural-style.txt`).
  - **Originali**: `candy-9.onnx`, `mosaic-9.onnx`, `pointilism-9.onnx`, `rain-princess-9.onnx`,
    `udnie-9.onnx` dell'ONNX Model Zoo su Hugging Face, con gli SHA-256 in `convert.sh`.
  - **Conversione**: [`export_fns.py`](../tools/styles/export_fns.py) ricostruisce la TransformerNet
    dai pesi dell'ONNX (differenza da onnxruntime al più 0,001 su 0..255).
  - **Nell'app**: RGB 0..255 sulla copia intera di 1024 pixel sul lato lungo in una volta sola,
    perché le instance norm vedono tutta la foto; rispecchiata fino a un multiplo di 4.
- **Stile di un'immagine** (Magenta, Golnaz Ghiasi et al., «Exploring the structure of a
  real-time, arbitrary neural artistic stylization network», BMVC 2017), nella versione distillata
  per telefoni di TensorFlow Hub (`google/magenta/arbitrary-image-stylization-v1-256`, varianti
  TFLite fp16-prediction e fp16-transfer): una rete di previsione (MobileNet) trasforma un'immagine
  a scelta di 256 × 256 pixel in un codice di 100 numeri, e una rete di trasferimento con instance
  norm condizionate dipinge la foto in quello stile.
  - **Licenza**: Apache-2.0, come il [codice di Magenta](https://github.com/magenta/magenta) e i
    modelli su TensorFlow Hub / Kaggle Models (`google/arbitrary-image-stylization-v1`, licenza
    «Apache 2.0»). Il testo della licenza è nel pacchetto (`LICENSE-magenta.txt`). Addestrata su
    Painter by Numbers, DTD e ImageNet; a differenza degli stili esclusi di DCT-Net, nessun dato
    viene da un modello con licenza non libera.
  - **Originali**: `magenta_arbitrary-image-stylization-v1-256_fp16_prediction_1.tflite` e
    `..._fp16_transfer_1.tflite` da `storage.googleapis.com/download.tensorflow.org`, con gli SHA-256
    in `convert.sh`.
  - **Conversione**: [`export_ast.py`](../tools/styles/export_ast.py) passa i due TFLite a ONNX con
    tf2onnx, libera altezza e larghezza della rete di trasferimento (il suo grafo non contiene misure)
    e li confronta con l'interprete TFLite (codice al più 1·10⁻⁶, immagine al più 0,002 livelli su
    255), poi pnnx in fp16. Nell'app, ncnn differisce da onnxruntime di al più 0,12 livelli. L'ordine
    degli strati che pnnx scrive in `ast.ncnn.*` può cambiare da una conversione all'altra, con lo
    stesso risultato.
  - **Nell'app**: il codice si calcola una volta dal quadrato centrale dell'immagine scelta e resta
    nella modifica (`artStyleCode`, Base64 dei 100 float), non l'immagine: la ricetta funziona da
    sola, anche copiata su altre foto. La foto passa in una volta sola (le instance norm vedono
    tutta l'immagine) sulla copia di 1024 pixel, rispecchiata fino a un multiplo di 4.
- **Dalla copia alla foto**: lo stile si calcola una volta su una copia piccola, come vuole il
  modello (la misura dei tratti dipende dalla risoluzione), e poi `styleMaps` ne ricava un filtro
  guidato (He, Sun e Tang, 2010; raggio 2, eps 0,001 sulla copia): per ogni pixel e canale, a e b
  con stile ≈ a · foto + b. `applyStyleMaps` li legge con interpolazione bilineare per qualsiasi
  parte della foto a qualsiasi dimensione, così l'anteprima e l'esportazione a piena risoluzione (a
  tasselli, anche in serie) hanno lo stesso stile con i bordi netti della foto grande. La copia
  viene dalla foto senza la riduzione rumore IA, sia nell'anteprima sia nell'esportazione.
- **Descrizioni**: tutti gli stili di una famiglia hanno la stessa descrizione ncnn, quindi il
  pacchetto ne ha una per famiglia (`dct.ncnn.param`, `fns.ncnn.param`) e un `.bin` per stile;
  Magenta ha le sue due reti (`ast_code.ncnn.param`/`ast_code.bin`, `ast.ncnn.param`/`ast.bin`).
- **File prodotti**:
  - `dct.ncnn.param` SHA-256 `e18843f39170d0d81a0890b12a09153d82ff3e643ff8f6212ccc828c06c62152`
  - `fns.ncnn.param` SHA-256 `496893cabcb6b0af874efc479717375b50bd3341943581553333a60fcf8da5ad`
  - `ast_code.ncnn.param` SHA-256 `de8eaf1f4f56a29cc61faf25708f15eae57f54b18cddd56bac7a6bd8466509ba`
  - `photograin-styles.zip` (42,6 MB) SHA-256 `f7fea13bb9905fe78dfab414a44cdd2ab398d69c52c5c990bd748d7bebed6908`

Per rigenerarlo, con tensorflow-cpu 2.15.1, torch 2.9.0, pnnx 20260526, onnx, onnxruntime e pillow
(`pip install tensorflow-cpu==2.15.1 torch==2.9.0 pnnx==20260526 onnx onnxruntime pillow "numpy<2"`,
con Python 3.11):

```sh
cd tools/styles
sh convert.sh
```

e caricare `photograin-styles.zip` nella release `models-1`. La conversione è riproducibile: due
esecuzioni danno gli stessi file.

**Verifica** ([`tools/styles/verify.py`](../tools/styles/verify.py), con `style_probe` compilato da
[`tools/styles/CMakeLists.txt`](../tools/styles/CMakeLists.txt), cioè lo stesso `stylizer.cpp`
dell'app con il suo ncnn, sulla CPU in fp32 con pesi fp16): DCT-Net differisce dal grafo
TensorFlow originale di al più 1,4 livelli su 255 (media 0,1), sia in un solo passaggio (720×720)
sia a tasselli (1154×720 e 1763×1100); Fast Neural Style differisce da onnxruntime di al più 0,2
livelli.

## Ricerca IA (CLIP, ricerca per contenuto)

Pacchetto `photograin-search.zip`, importato dalle Impostazioni come gli altri. Serve alla
ricerca della Galleria e della home per ciò che le foto mostrano («cane», «bambina», «mare»,
«tramonto», «bianco e nero»...). Sostituisce, per la ricerca, il contenuto trovato dal modello
di scena del pacchetto maschere, che conosce solo zone (cielo, acqua, persona...) e prendeva per
esempio un cane per una persona.

- **`clip.ncnn.*`**: la metà per le immagini di **CLIP ViT-B/32** (Radford et al., «Learning
  Transferable Visual Models From Natural Language Supervision», 2021) addestrata da LAION su
  LAION-2B (`laion/CLIP-ViT-B-32-laion2B-s34B-b79K`, OpenCLIP). Legge il quadrato centrale della
  foto ridotto a 224×224 col bicubico di Pillow, come la preparazione originale di CLIP
  (`ClipInput.kt`), normalizzato con media e deviazione di CLIP, e dà 512 numeri. Pesi fp16,
  176 MB; in memoria, in fp32 come gli altri modelli dell'app, circa 350 MB, liberati appena
  finisce l'analisi.
  - **Licenza**: MIT (scheda del modello su Hugging Face).
  - **Originale**: <https://huggingface.co/laion/CLIP-ViT-B-32-laion2B-s34B-b79K/tree/1a25a446712ba5ee05982a381eed697ef9b435cf>,
    `model.safetensors` SHA-256 `74813fbcdc750f235c9784c367ca1394d2a5c25eb0aac92761752ac239db7cff`.
  - Con ncnn in fp32 sulla CPU, sulle 25 foto di prova dei video, il coseno con PyTorch sullo
    stesso ingresso è 1,0000.
- **`concepts.bin`**: il vocabolario, scritto da [`build_pack.py`](../tools/clip/build_pack.py)
  a partire da [`concepts.tsv`](../tools/clip/concepts.tsv): 159 concetti, ognuno con le parole
  italiane e inglesi che lo trovano (singolare o plurale, frasi come «bianco e nero») e i 512
  numeri della metà per i testi di CLIP (media di alcune frasi inglesi in quattro forme, «a photo
  of ...»). Il telefono non ha bisogno del modello dei testi: confronta la foto con questi numeri.
  Per ogni concetto c'è anche quanto vale il coseno sulle foto che non lo mostrano (mediana e
  deviazione), misurato sulle 2476 foto della prima metà della validazione di COCO 2017
  (escluse quelle etichettate con le sue categorie COCO, se ne ha): una foto mostra il concetto
  se il suo coseno supera la mediana di 3,2 deviazioni. Sulle foto di prova la soglia 3,2 dà
  l'85% di concetti giusti tra quelli trovati e ne trova il 71% di quelli presenti; con 3,0 si
  trova qualcosa in più (73%) ma il 78% è giusto.
  - Le foto analizzate ricordano la versione del vocabolario (`VERSION` in `build_pack.py`):
    con un pacchetto nuovo vengono analizzate di nuovo.
- **Perché non TinyCLIP** (ViT-40M/32, MIT): metà dei pesi, ma su COCO, a parità di soglia,
  trova meno oggetti e sbaglia di più (precisione media 0,66 contro 0,70 a 3 deviazioni).
- **File prodotti**:
  - `clip.ncnn.param` SHA-256 `67207efee9bb65f0083d0d00c61fc82aab1a59df3cbd4a8048b50777dae74c8f`
  - `clip.ncnn.bin` SHA-256 `c06dfe6074a38e8535b4e889cd2ece3ef49e5502cccee139ad437aa06461710d`
  - `concepts.bin` SHA-256 `158a9b59d84668680c8d3be55054b39594209a19282526bc0074c7d383ff3010`
  - `photograin-search.zip` (176,2 MB) SHA-256 `325090313ea4042773e499b42d87450c3f5d9649ae906f07109f56b283287819`

Per rigenerarlo, con torch 2.9.0, transformers 4.57, pyarrow e pnnx 20260526
(`pip install torch==2.9.0 "transformers<5" pyarrow pillow pnnx==20260526`):

```sh
cd tools/clip
# scaricare il modello e le foto di COCO come scritto in testa a convert.sh, poi
sh convert.sh
```

e caricare `photograin-search.zip` nella release `models-1`. Per aggiungere parole a un
concetto o concetti nuovi basta modificare `concepts.tsv`, aumentare `VERSION` e rifare il
pacchetto.

# Studio: riduzione del rumore nel dominio RAW

*Study (no code): denoising RAW data before demosaicing. Written December 2026.*

Oggi Photograin toglie il rumore **dopo** lo sviluppo: SCUNet (Apache-2.0, via ncnn) lavora sulla
foto RGB già demosaicizzata e con curva tonale, più la riduzione classica nello shader. Questo
studio valuta se e come spostare (o affiancare) la riduzione del rumore **prima** del demosaicing,
sui dati del sensore, come fanno Lightroom «Denoise» e DxO DeepPRIME.

## Perché nel RAW

- Il rumore del sensore è semplice da descrivere: per ogni ISO è quasi solo
  Poisson + gaussiano, con varianza `a·x + b` lineare nel segnale (`x`). Dopo demosaicing,
  bilanciamento del bianco, matrice colore e curva diventa correlato tra pixel e tra canali, e un
  modello deve indovinarlo.
- Il demosaicing su dati rumorosi crea artefatti (labirinti, falsi colori) che nessun passaggio
  successivo può togliere del tutto: pulire prima migliora anche RCD/AMaZE (punto 2).
- I guadagni si vedono soprattutto ad alti ISO e nelle ombre recuperate dei RAW, cioè dove
  Photograin spinge già (HDR, ombre, esposizione).

## Opzioni valutate

### 1. PMRID (Megvii, ECCV 2020)

[Repository](https://github.com/MegEngine/PMRID), [articolo](https://arxiv.org/abs/2010.06935).
Rete U-Net leggera pensata proprio per i telefoni (circa 70 ms per megapixel su Snapdragon 855),
con la *k-Sigma transform* che rende un solo modello valido a tutti gli ISO una volta noti i
parametri `a, b` del rumore.

- **Licenza**: il file LICENSE del repository è Apache-2.0 e i pesi PyTorch/MegEngine sono nella
  cartella `models` dello stesso repository, quindi ricadono sotto quella licenza; non c'è una
  dichiarazione separata per i pesi. Compatibile con GPL-3.0-or-later.
- **Limite principale**: addestrato con il rumore di **un solo sensore** (OPPO Reno 10x). La k-Sigma
  transform generalizza la *quantità* di rumore, non la sua *forma* (pattern di banding, rumore
  a bassa frequenza, filtri Fuji X-Trans non Bayer). Su fotocamere diverse serve una calibrazione
  `a, b` per ISO, che non abbiamo per ogni modello.
- Formato: Bayer RGGB impacchettato 4 canali a metà risoluzione; X-Trans escluso.

### 2. RawForge / TreeNet (2025)

[Repository](https://github.com/rymuelle/RawForge), MIT. Modelli recenti (NAFNet-like) che lavorano
sul CFA, addestrati su **RawNIND** (Brummer e De Vleeschouwer, UCLouvain, 2025), un dataset di
coppie rumoroso/pulito di **molte fotocamere**. Esistono varianti leggere ed esportazioni ONNX.

- **Licenza**: codice MIT; la licenza dei pesi e quella del dataset RawNIND **vanno verificate**
  (non ho trovato una dichiarazione esplicita sui pesi). Progetto in alpha.
- Più adatto di PMRID per la varietà di sensori, ma pesi e dimensioni vanno misurati su telefono.

### 3. Unione di raffiche (burst merge), senza IA

Come HDR+ di Google: più scatti uguali, allineati a tile e mediati con pesi robusti nel dominio
Bayer. Riduce il rumore di `√N` senza inventare dettagli, nessun modello né licenza da
verificare, e riusa l'allineamento e la scrittura DNG appena fatti (punto 4: `hdr_radiance.cpp`
è già una media pesata con rimozione fantasmi). Limite: servono raffiche, che le fotocamere
fanno solo in modalità apposite; non aiuta sul singolo scatto.

### 4. Classico sul singolo RAW (non IA)

Trasformata di Anscombe generalizzata (rende il rumore gaussiano costante) + BM3D o NL-means sui
quattro piani Bayer. Ben capito, nessun peso, ma lento su telefono (BM3D) o meno efficace delle
reti; ragionevole come riserva quando il modello non c'è.

## Proposta

1. **Prima la raffica (opzione 3)**: «Unisci raffica» accanto a HDR e panorama, che scrive un DNG
   Bayer pulito sviluppabile come gli altri RAW. Rischio basso, tutto codice nostro, si appoggia
   a quello del punto 4.
2. **Poi un modello sul singolo RAW**, scaricabile come pacchetto modelli (come SCUNet), dopo una
   prova a confronto PMRID vs TreeNet su RAW di 4-5 fotocamere diverse (servono campioni reali,
   per esempio da raw.pixls.us, oggi bloccato dalla rete di questo ambiente). Criteri: qualità su
   sensori non visti, ms/MP su un telefono di fascia media, licenza dei pesi chiara per F-Droid.
   I parametri del rumore si stimano dal file stesso (DNG `NoiseProfile` quando c'è, altrimenti
   dalle zone piatte o dal nero ottico), così da non dipendere da tabelle per fotocamera.
3. SCUNet resta per JPEG, HEIC e per chi preferisce agire dopo lo sviluppo.

## Dove si innesterebbe

Il punto naturale è lo stesso delle correzioni DNG: in `raw_decoder.cpp`, dopo `unpack()` e
`applyLensShading()`, prima di `dcraw_process()`, sui dati `raw_image` con il nero già noto. Un
callback come quelli di `raw_develop.cpp` basta; la rete gira con ncnn come gli altri modelli.

## Fonti

- Wang et al., *Practical Deep Raw Image Denoising on Mobile Devices*, ECCV 2020:
  https://arxiv.org/abs/2010.06935 e https://github.com/MegEngine/PMRID (LICENSE Apache-2.0).
- RawForge: https://github.com/rymuelle/RawForge (LICENSE MIT, README con i ringraziamenti a
  RawNIND e NAFNet).
- Brummer, De Vleeschouwer, *Raw Natural Image Noise Dataset*, 2025:
  https://doi.org/10.14428/DVN/DEQCIM
- Hasinoff et al., *Burst photography for high dynamic range and low-light imaging on mobile
  cameras* (HDR+), SIGGRAPH Asia 2016.

# Raccolta assistita

Come la «raccolta assistita» di Lightroom: tra molte foto trova quelle che si somigliano
(raffiche, scatti ripetuti, copie) e in ogni gruppo suggerisce quella da tenere. Si apre dalla
Galleria con il pulsante raffica: guarda le foto selezionate, oppure quelle che la Galleria
mostra (album e ricerca compresi), al massimo le 1500 più recenti.

Tutto avviene sul telefono, senza Internet e senza nuove dipendenze: il codice è GPL-3.0-or-later
come il resto dell'app e i soli modelli usati sono quelli già presenti nel pacchetto «Maschere IA»
(persone e punti del volto, vedi [MODELS.md](MODELS.md) per le licenze).

## Cosa misura

Ogni foto viene decodificata una volta a 1024 pixel di lato lungo; le misure sono salvate in
`culling.json` nella memoria dell'app, così le volte successive sono immediate.

- **Somiglianza**: hash percettivo a 64 bit (DCT di un'immagine 32×32 in scala di grigi, le 8×8
  frequenze più basse confrontate con la loro mediana) più il colore medio. Prima della DCT ogni
  valore dell'immagine 32×32 è sostituito dalla sua posizione in ordine di luminosità, quindi
  l'hash non cambia schiarendo, scurendo o cambiando contrasto e curva tonale. Resiste anche a
  ridimensionamento e ricompressione.
- **Nitidezza**: varianza del laplaciano in una griglia 6×6, media delle tre celle migliori, dopo
  una leggera sfocatura che non fa passare il rumore per dettaglio. Così un soggetto a fuoco su
  sfondo sfocato conta come nitido.
- **Esposizione**: quota di pixel bruciati (sopra 250) o chiusi (sotto 4).
- **Occhi** (con il pacchetto «Maschere IA»): il modello delle persone trova i volti, quello dei
  volti ne dà i 478 punti; per ogni volto si calcola l'*eye aspect ratio* (Soukupová e Čech, 2016)
  dell'occhio meno aperto: circa 0,3 aperto, sotto 0,18 chiuso. Si misura anche la nitidezza
  attorno agli occhi del volto più grande.

## Gruppi

- **Doppioni**: hash che differiscono di pochi bit (3, 5 o 6 secondo il rigore), in qualunque
  momento siano state scattate.
- **Simili**: hash entro 10, 14 o 18 bit e scattate a meno di 1, 3 o 15 minuti l'una dall'altra.
- In entrambi i casi il colore medio deve essere simile, confrontando la quota di ogni canale sul
  totale (differenza massima 0,04) e non i livelli: una copia più chiara o più scura di uno o due
  stop resta nello stesso gruppo, una foto di colore diverso no.

Il rigore si sceglie in alto: Rigorosa, Normale (predefinita), Ampia.

## La migliore

Dentro ogni gruppo le foto sono confrontate tra loro, non con soglie assolute:

- nitidezza rispetto alla più nitida del gruppo (agli occhi, se tutte hanno un volto);
- occhi aperti rispetto ai più aperti del gruppo, con una penalità per ogni volto a occhi chiusi;
- penalità se la foto ha molte più luci o ombre bruciate della migliore esposta.

A parità vince la prima scattata. Accanto a ogni foto compaiono i motivi: «La più nitida»,
«Occhi aperti», «Occhi chiusi», «Sfocata», «Luci o ombre bruciate», «Copia».

## Cosa si può fare

- **Un tocco** su una foto la tiene o la scarta (la cornice indica quelle tenute); tenendo premuto
  la si apre nell'editor.
- **Segna scelte e scarti**: le tenute ricevono la bandierina Scelta, le altre Scartata (le stesse
  di Informazioni foto e dei filtri della libreria, sincronizzate con le altre etichette).
- **Sposta nel cestino** (da Android 11): gli scarti vanno nel cestino di sistema, dopo una
  conferma di Photograin e una del sistema; restano recuperabili per 30 giorni.

## Limiti noti

- Gli occhi chiusi si riconoscono solo con il pacchetto «Maschere IA» installato; senza, la scelta
  si basa su nitidezza ed esposizione.
- I volti molto piccoli (sotto circa il 3% del lato della foto) non vengono analizzati.
- Una foto a fuoco ma mossa in modo uniforme e una leggermente sfocata possono avere nitidezze
  simili: il suggerimento è un punto di partenza, la scelta finale resta a chi guarda.
- Le foto non in un gruppo non vengono giudicate (Lightroom segnala anche le foto sfocate isolate:
  qui le soglie assolute sarebbero poco affidabili tra scene diverse).

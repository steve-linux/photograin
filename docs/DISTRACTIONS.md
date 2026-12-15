# Rimozione distrazioni

Nel Ritocco, sopra i tipi di correzione, quattro comandi trovano da soli quello che disturba la foto.

## Rimuovi persone

Serve il pacchetto **Maschere IA** (`photograin-masks.zip`, vedi [AI_MASKS.md](AI_MASKS.md)) e la
rimozione oggetti (MI-GAN). Il modello delle persone del pacchetto calcola dove sono le persone
(tutte le sue classi tranne lo sfondo); ogni gruppo di pixel che si toccano è una persona.
`Distractions.removable` sceglie quali togliere:

- non quelle minuscole (meno dello 0,04% della foto: quasi sempre rumore del modello);
- non quelle enormi (oltre il 25%: non resta abbastanza attorno per ricostruirle);
- non il soggetto: la persona più grande, se copre almeno il 2% della foto ed è almeno 2,5 volte
  più grande di tutte le altre. Una sola persona piccola, per esempio un passante in un paesaggio,
  viene tolta; due persone grandi uguali vengono tolte entrambe.

Ogni persona diventa una rimozione a sé (`RetouchType.REMOVE`), fatta di pennellate orizzontali che
la coprono con un margine, quindi si vede, si allarga dipingendoci sopra o si elimina come una
rimozione dipinta a mano. Chi è già coperto da una rimozione viene saltato, così il comando si può
ripetere.

Il modello vede la foto ridotta a 256 × 256: persone molto piccole possono sfuggire, e MI-GAN
lavora su 512 pixel, quindi le persone grandi vengono ricostruite con meno dettaglio.

## Rimuovi polvere

Un rilevatore classico, senza IA, sull'anteprima già ritoccata (`Distractions.dust`). Un granello
di polvere sul sensore è una macchia piccola, morbida, scura e rotonda su una zona uniforme. Si
cerca così:

1. la luminanza leggermente ammorbidita (3 × 3) si confronta con la media della zona attorno
   (raggio 2,5 volte la macchia più grande, lo 0,8% del lato lungo); i pixel più scuri della zona
   di oltre una soglia, e di oltre alcune volte la trama locale, sono candidati;
2. i candidati che si toccano formano una macchia; si scartano quelle sul bordo, troppo grandi,
   allungate (fili, bordi) o poco piene;
3. l'anello attorno a ogni macchia deve essere uniforme e più chiaro su tutti i lati: così trame,
   fogliame e bordi non vengono scambiati per polvere;
4. foglie e rametti contro il cielo sono macchie scure anche loro, quindi si scartano le macchie
   troppo scure per essere polvere (oltre il 35% della luminosità attorno: la polvere attenua, non
   annerisce), quelle con altre cose scure entro 5 volte il loro raggio (il resto del ramo) e
   quelle di un colore diverso dal cielo attorno (la polvere scurisce senza cambiare tinta).

La **Sensibilità** abbassa sia la soglia sia il multiplo della trama richiesto. Ogni granello
diventa una correzione Correggi (`RetouchType.HEAL`) con la sorgente scelta come per un tocco a
mano; quelli già coperti da una correzione vengono saltati.

## Rimuovi imperfezioni

Brufoli, macchioline e piccoli segni scuri sulla pelle delle persone. Serve il pacchetto **Maschere
IA**: lo stesso modello delle persone della maschera Pelle trova la pelle del viso e del corpo, e i
punti del viso (face landmarks) trovano occhi, sopracciglia e labbra, che vengono tolti dalla pelle
con un margine dell'1,2% del lato lungo (ciglia, angoli degli occhi e bordo delle labbra non sono
imperfezioni). Poi un rilevatore classico, senza un modello in più (`Blemishes.find`), lavora
sull'anteprima già ritoccata ridotta a 1600 pixel, solo nel riquadro attorno alla pelle:

1. luminanza e rossore (rosso meno la media di verde e blu), leggermente ammorbiditi, si
   confrontano con la media della pelle attorno (solo pixel di pelle, così capelli e occhi non
   contano); sono candidati i pixel più scuri o più rossi di una soglia e di alcune volte la trama
   della pelle (i pori);
2. i candidati che si toccano formano una macchia; si scartano quelle troppo piccole, troppo grandi
   (raggio oltre l'1% del lato lungo), allungate (rughe, capelli) o poco piene;
3. l'anello attorno deve essere almeno per il 90% pelle (così il contorno del viso, l'attaccatura
   dei capelli e i bordi di occhi e labbra restano come sono), e la macchia deve staccarsi dalla
   sua dispersione;
4. le macchie troppo scure (oltre il 50% della luminosità attorno: narici, pupille, la fessura
   delle labbra) non sono imperfezioni.

Ogni imperfezione diventa una correzione Correggi (`RetouchType.HEAL`); la sorgente si sceglie come
per un tocco a mano ma solo tra le zone di pelle, così non si copia un capello o lo sfondo. Un neo
da tenere si elimina come ogni correzione. La **Sensibilità** è la stessa di Rimuovi polvere; le
imperfezioni già coperte da una correzione vengono saltate, così il comando si può ripetere.

Limiti: è pensato per i ritratti, dove il viso è grande; su una persona piccola nella foto le
imperfezioni sono di pochi pixel e non vengono cercate. Le lentiggini fitte possono essere prese
per imperfezioni a sensibilità alta: conviene partire bassi e alzarla.

## Visualizza macchie

Mostra la foto in bianco e nero: bianco dove il dettaglio fine si stacca dalla zona attorno di
oltre una soglia, nero dove la foto è uniforme. La polvere appare come anelli bianchi sul cielo
nero. Il cursore Sensibilità abbassa la soglia, ed è lo stesso usato da Rimuovi polvere, così si
vede più o meno quello che verrà trovato. La vista si aggiorna dopo ogni correzione.

## Riflessi su vetro

Non inclusi. A dicembre 2026 non ho trovato un modello di rimozione dei riflessi che sia insieme
libero (licenza compatibile con la GPL-3.0), leggero abbastanza per la CPU di un telefono e con
pesi pubblicati: i migliori (per esempio WindowSeat, Apache-2.0) sono modelli di diffusione da
miliardi di parametri, e altri progetti non dichiarano la licenza dei pesi.

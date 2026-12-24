# Unione panorama (panorama stitching)

Dalla schermata iniziale, nel menu **⋮ → Unisci panorama**, scegli 2-30 scatti fatti ruotando sul
posto, ciascuno sovrapposto al successivo per circa un terzo. Una fila o più file, fino al giro
completo di 360°. Photograin trova da solo dove si sovrappongono, mostra un'anteprima e lascia
scegliere la proiezione e il ritaglio; il risultato viene salvato come JPEG (qualità 97, con i
metadati dello scatto centrale) nella cartella delle esportazioni e si apre nell'editor.

*From the home screen menu, **Merge panorama** takes 2-30 overlapping shots taken by turning on the
spot and stitches them into one photo, with spherical, cylindrical or perspective projection,
automatic crop and blended seams. Everything runs on the phone.*

## Come funziona

Tutto è codice nostro in `app/src/main/cpp/pano_stitch.cpp` (C++ portabile, senza dipendenze
Android) con il collegamento JNI in `pano_jni.cpp`. Nessun modello di IA, nessuna libreria esterna,
nessuna connessione. Il test sul computer (`tools/pano/pano_test.cpp`) gira in CI: scatti sintetici
di un mondo noto, confrontati con il mondo dopo l'unione.

1. **Punti caratteristici**: angoli di Harris distribuiti su una griglia, con descrittori binari
   orientati come ORB (E. Rublee et al., 2011), su ogni scatto ridotto a 1280 pixel.
2. **Coppie**: per ogni coppia di scatti, corrispondenze reciproche col test del rapporto e
   un'omografia stimata con RANSAC; la coppia vale se gli inlier superano 8 + 0,3 × corrispondenze
   (M. Brown, D. G. Lowe, *Automatic Panoramic Image Stitching using Invariant Features*, 2007).
3. **Focale**: dall'EXIF (equivalente 35 mm) se c'è, altrimenti dalle omografie (Szeliski e Shum,
   1997), altrimenti 26 mm, il grandangolo tipico dei telefoni.
4. **Rotazioni**: un albero di copertura delle coppie più forti dà la prima stima (metodo dei
   quaternioni di Horn), poi un *bundle adjustment* (Levenberg-Marquardt con pesi di Huber)
   affina tutte le rotazioni e la focale insieme. Le coppie che restano in disaccordo (finestre
   ripetute, alberi simili) vengono scartate e il calcolo ripetuto. Gli scatti che non si
   sovrappongono a nessun altro restano fuori, e la schermata lo dice.
5. **Orizzonte**: il panorama viene ruotato in modo che l'orizzonte sia dritto (l'asse orizzontale
   di ogni scatto giace in piano).
6. **Esposizione**: guadagni per scatto e per canale (compensazione di Brown e Lowe) rendono uguali
   luminosità e colore nelle zone comuni, così le giunture non si vedono anche se la fotocamera ha
   cambiato esposizione o bilanciamento del bianco tra uno scatto e l'altro.
7. **Proiezione**: sferica (fino a 360° × 180°), cilindrica (verticali dritte) o prospettica
   (tutte le linee dritte, fino a circa 150°). All'apertura ne viene scelta una in automatico:
   prospettica se ci sta senza stirare troppo i bordi, cilindrica per una fila, sferica per il resto.
8. **Fusione**: ogni pixel del panorama viene dallo scatto in cui è più centrale (giunture a metà
   delle sovrapposizioni), poi una fusione multibanda (Burt e Adelson, 1983) unisce le basse
   frequenze su una fascia ampia e i dettagli su una stretta. Gli scatti vengono aggiunti uno alla
   volta, quindi in memoria c'è sempre un solo scatto a piena risoluzione.
9. **Bordi**: con *Ritaglio automatico* il panorama si riduce al rettangolo più grande coperto
   interamente dagli scatti; senza, i vuoti si riempiono sfumando i colori vicini.

La dimensione finale segue la memoria libera del telefono (e non supera i 100 MP); se serve
ridurla, la schermata lo dice.

## Limiti noti

- Il modello è una fotocamera che ruota su sé stessa: se ci si sposta tra uno scatto e l'altro, gli
  oggetti vicini possono sdoppiarsi lungo le giunture (parallasse). Le giunture non aggirano
  ancora gli oggetti in movimento.
- Non c'è la "deformazione dei bordi" (*boundary warp*) di Lightroom, che stira il panorama per
  riempire il rettangolo; il riempimento con l'IA dei bordi è un possibile passo successivo.
- I RAW vengono corretti con il profilo Lensfun dell'obiettivo (distorsione, aberrazione cromatica e
  vignettatura) prima dell'allineamento; i DNG dei telefoni si correggono da soli e i JPEG escono già
  corretti dalla fotocamera. I fisheye non vengono raddrizzati per il panorama.
- Il risultato è un JPEG a 8 bit; se tutti gli scatti sono RAW, «Salva anche un DNG» unisce gli
  scatti una seconda volta senza curva tonale (guadagni di esposizione riportati in luce lineare)
  e scrive accanto al JPEG un DNG lineare a 16 bit in Display P3, da sviluppare come un solo RAW.
  Richiede circa il doppio del tempo; i JPEG non possono dare un DNG.

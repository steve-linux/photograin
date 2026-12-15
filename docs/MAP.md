# Mappa delle foto

La scheda **Mappa** mostra le foto dove sono state scattate, come la vista Mappa di Lightroom.

## Da dove vengono le posizioni

- Foto del telefono (se l'accesso è stato dato) e foto modificate in Photograin.
- La posizione è letta dai dati GPS EXIF, sul telefono, una volta per foto, in background; l'indice
  sta in `noBackupFilesDir/map/locations.tsv` e non esce mai dal telefono.
- Da Android 10 il sistema nasconde il GPS delle foto senza il permesso `ACCESS_MEDIA_LOCATION`:
  viene chiesto insieme all'accesso alle foto, solo dalla scheda Mappa.

## Le due mappe

| | Mappa offline (predefinita) | OpenStreetMap (facoltativa) |
|---|---|---|
| Dati | Natural Earth 1:110m e 1:50m, città 1:10m (pubblico dominio), inclusi nell'app (`assets/basemap/world.pgmap`, testo) | tasselli di tile.openstreetmap.org, © contributori di OpenStreetMap (ODbL) |
| Rete | nessuna | sì, solo dopo il consenso |
| Dettaglio | coste, laghi, confini, città | strade e luoghi |

Il file della mappa offline si rigenera con `tools/basemap/build_basemap.py` (istruzioni nel file).

## Regole d'uso dei tasselli di OpenStreetMap

Photograin segue la [tile usage policy](https://operations.osmfoundation.org/policies/tiles/):
User-Agent proprio (`Photograin/<versione> (+https://github.com/steve-linux/photograin)`), al massimo
2 connessioni, cache sul telefono di almeno 7 giorni con riconvalida (ETag / If-Modified-Since), solo i
tasselli visibili (niente scaricamento in blocco né anticipato), zoom massimo 19, attribuzione sempre
visibile e collegata a openstreetmap.org/copyright. Se il server risponde 403 o 429, Photograin smette
di chiedere fino alla riapertura e mostra la mappa offline.

## F-Droid

L'app ora dichiara il permesso `INTERNET`, usato solo da questa mappa e spento finché la persona non lo
attiva. Non serve nessun anti-feature: i tasselli di OpenStreetMap sono un servizio con dati liberi (non
`NonFreeNet`), nulla viene tracciato, e la descrizione dell'app dice cosa riceve il server.

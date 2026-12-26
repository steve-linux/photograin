# LUT creativi di Photograin

Photograin ha dei LUT creativi suoi, scritti da zero come trasformazioni di tono e colore in
[`tools/luts/generate.py`](../tools/luts/generate.py): nessuno è ricavato da LUT, pellicole o
preset di altri programmi. Sono rilasciati con la stessa licenza dell'app, **GPL-3.0-or-later**.

## Inclusi nell'app

Dieci look in `app/src/main/assets/luts/`, tabelle .cube 17×17×17 (circa 100 KB di testo l'una,
circa 32 KB compressi nell'APK). Compaiono per primi in **Stili › LUT**, funzionano offline e non
si possono eliminare. Il nome del file è anche l'identificativo del look nelle ricette
(`builtin:<file>`, vedi `BuiltInLuts.kt`): non va mai rinominato.

Ottanio e arancio, Ora dorata, Nordico, Pellicola sbiadita, Bleach bypass, Noir, Pastello,
Cross processing, Ritratto morbido, Verde cupo.

## Raccolta scaricabile

Altri 34 look, tabelle 33×33×33, in `photograin-luts.zip` (circa 7 MB), allegato alla release
[`luts-1`](https://github.com/steve-linux/photograin/releases/tag/luts-1). Nell'app il pulsante
**Altri LUT** apre il link nel browser; poi **Importa .cube o .zip** aggiunge tutti i look dello zip
in una volta. L'app resta senza accesso a Internet. L'importazione accetta qualsiasi zip di file
.cube, non solo questo.

Lo zip è generato e pubblicato dal workflow [`luts.yml`](../.github/workflows/luts.yml) quando
`tools/luts/` cambia su `main`, così si possono aggiungere look senza un nuovo rilascio dell'app.
Lo stesso workflow controlla che i look inclusi nell'app corrispondano al generatore.

## Rigenerarli

```sh
pip install numpy
python3 tools/luts/generate.py --assets app/src/main/assets/luts   # i look inclusi
python3 tools/luts/generate.py --pack photograin-luts.zip          # la raccolta
```

L'uscita è deterministica: lo stesso script scrive sempre gli stessi byte. I LUT lavorano su
valori sRGB codificati, come i .cube di uso comune; l'app li applica dopo le altre regolazioni di
colore, con la loro intensità.

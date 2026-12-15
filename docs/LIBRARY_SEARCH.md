# Search and organize recent photos

The home screen can search filenames and version names, including the localized automatic
version labels. Matching ignores case and accents; separate words must all occur somewhere
in the file/version name. Existing minimum-star filtering combines with the search and the
new All / Edited / Unedited version filter. Edited means the saved recipe differs from an
untouched EditState; it is evaluated per version, while stars belong to the source photo.

Sort by recently opened (the existing recents order), filename A–Z, or highest rating.
Equal keys retain recent order. Filenames appear below grid tiles; the search and filters
also apply to the existing original/edited comparison view. Results count versions. Reset
filters clears the query, star threshold, edit-status filter and ordering together.

This is a metadata-only view of existing recents (currently at most 24 source photos,
plus their versions), not a scan/index of the entire gallery. Names and saved recipes load
on the IO dispatcher once per home visit. Search does not decode images or request gallery
access. A missing provider name falls back to the URI segment, and existing thumbnail
handling remains in place. Filter state survives configuration changes; it is not a new
persistent library preference or album system.

Tests cover case/accent/multiword matching, automatic labels, combined filters, stable
ordering, empty results, Turkish system locale, and per-version edit state.

## Color labels

Next to stars and the pick/reject flag, a photo can carry one of Lightroom's five color
labels: red, yellow, green, blue or purple. It is set in the photo information dialog (tap
the chosen color again to clear it) and, like stars and flags, belongs to the source photo
and is shared by its versions. Tiles show a dot of the label's color in the rating badge.

The library's label filter ticks any number of colors plus "No label"; a photo shows when
its label is one of those ticked, and with none ticked every photo shows. It combines with
the star, flag, edit-status and text filters, and Reset filters clears it too. Labels travel
through the sync folder with the rest of the photo's catalog data.

Exports write the rating and label as XMP (`xmp:Rating`, `xmp:Label` with Lightroom's
English names "Red", "Yellow", "Green", "Blue", "Purple"), in the same packet as the export
dialog's title, caption and keywords, where Lightroom, Bridge, darktable and digiKam read
them: an APP1 XMP segment in JPEG, an iTXt `XML:com.adobe.xmp` chunk in PNG, an `XMP ` chunk
in WebP and tag 700 in TIFF. A rejected photo is written as rating -1, the Bridge and
darktable convention; picks have no standard XMP property. The export dialog's "Rating and
label" chip leaves them out. AVIF and JPEG XL exports do not carry XMP yet: their native
encoders take EXIF only. XMP sidecars saved from the photo information dialog carry the label
too, and reading one (from Lightroom, for example) sets the photo's label.

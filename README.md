# Thor Reader

> **Thor Reader+** is a modified fork of [Thor Reader](https://github.com/dylosama/ThorReader)
> by dylosama, changed in November 2026 (first changes 2026-11-29). It installs next to the
> original app (application id `dev.thorreader.app.plus`, launcher name "Thor Reader+"), with its
> own library and settings. It has its own version numbers since 6.0 (before: 0.3.1-plus.25). Same license: GNU AGPL v3. Changes from the original:
>
> - **Library** has larger list text and progress bars. Press Start or tap “…” for the notebook and settings.
>   On the Online tab, choose several catalogs in Sources and see which ones are unreachable.
> - **Top upright** shows one tall page on the top screen. Hold the Thor as in Book mode.
> - **Zoom while scrolling** through pictures with a pinch, X or the reader menu → More → Zoom.
>   Above full width, drag sideways or use left and right to pan. Each library book keeps its zoom.
> - **Either stick** turns pages and scrolls while reading.
> - **Pinch text** to change its size in pages or continuous scroll. Lift your fingers to apply the size.
> - **Where you were** shows the last lines or page you read when you reopen a library book after 14 days.
>   For text books it also shows your latest highlights and notes. Turn it off in Settings → General → Screen.
> - **The language of the app** (Settings → General): the one of the console, or another one just for the app. Titles, authors and
>   genres stay as they are.
> - **Notes and links** in EPUBs: touch the number of a note, or press A, to read it without leaving the page. Links go to their
>   place and B comes back. Web links are never opened, only shown.
> - **Font, line spacing and alignment** of each book (reader menu → Text), seen on the page while choosing.
> - **Trim borders, contrast and warm filter**: bigger drawings, darker pale scans, softer colours in the evening (reader menu → Picture, or Page theme).
> - **First page alone** (comics and PDF, reader menu → More): page 1 on its own, then 2-3, 4-5, for scans whose double pages
>   are split over two views. Kept for the whole series.
> - **Next in series**: going past the last page of a manga, comic or book offers the next one, from the library or your catalog.
>   Nothing opens or downloads without a press.
> - **Series read online in the library**: they sit among your files, one entry per series, with a cloud, their new
>   chapters and your place in each; they stay visible without a network. "Read" one, or "Add to library": nothing is downloaded.
>   "Read" is beside "Download" on the Online shelf, in a series' collection, on a book's card and after the last page. A filter (Y → Where)
>   shows what is on the console or online.
> - **Read a catalog's chapter without downloading it** (Suwayomi, Komga, Kavita, page by page). Its series
>   joins the library, and the next chapter follows, from your files or the catalog.
> - **Read-aloud EPUBs** (EPUB 3 with Media Overlays): the book's own audio, the sentence being read marked on the page,
>   also with the screens off. X to listen. A sleep timer stops it after a while or at the end of the chapter.
> - **Listening to any other book** (EPUB, MOBI, FB2, TXT, DOCX…): Android's voice reads it, in the book's language, with the same bar,
>   marks and buttons. The speech engine and the voice are chosen in the reader menu.
> - **Highlights, notes and look up** in books: hold a word or press Y, then mark it, write a note, or give it to a dictionary or
>   translation app you pick.
> - **Notebook**: the highlights, notes and bookmarks of all books in one place, with a search. One press goes to the passage. Export them
>   as Markdown files, one per book, for Obsidian. Use Export to choose or change the folder.
> - **Edit a catalog** (Settings → Catalogs): change its name, address or sign-in. Books, series and places stay.
> - **Your own shelves**: lists of books and whole series that you name (sort menu → Group by → Shelf; "Add to shelf" in the menu of
>   a book or series).
> - **Several bookmarks per book**, and a panel on the bottom screen with the chapters, the marks and every page in small.
> - **Search in a book** (EPUB): from the reader menu, with the places marked on the pages. Y / X go from one to the next.
> - **A keyboard in your language**: AZERTY, QWERTZ, QWERTY or kana (from romaji), accents by holding a key, and every gamepad
>   button used. Searches ignore accents.
> - **Missing volumes** of a manga series up to its last one, counted by AniList or MangaUpdates: no catalog needed.
> - **Reading journal** (Settings → Journal): time, pages and finished books, the days in a row, a calendar and your year. Kept on
>   the console.
> - **Panel by panel** (X, comics and PDF): one panel at a time on the top screen, the whole page
>   with that panel marked on the bottom one.
> - **Backup and restore** (Settings → Backup): your places, bookmarks, book info, covers and
>   settings in one file, without your books, passwords or sign-ins. The file is not encrypted.
>   **Automatic backup** does it once a day at most in a folder you choose, and keeps the 5 latest copies.
> - **Watched folders**: folders added with "Add folder" are re-scanned when the app comes back
>   and every 15 minutes: new books are added, deleted files leave the library, changed files are
>   read again (Settings → Library → Watched folders).
> - **In-between volumes** such as "Ghost in the Shell 1.5" are volumes, not chapters.
> - **More info sources**, chosen per type in Settings → Library → Book info: MangaUpdates (manga,
>   no account) and Metron (comics, your own API token), next to AniList and ComicVine, or
>   "Best match" from all of them.
> - **Per-volume info for manga**: after the series, the volume itself is looked up on Open Library
>   (under the series' other names too) for its own year, ISBN, subtitle, story and cover.
> - **Volume / chapter numbers filled on import** from ComicInfo, the file name ("Ch. 47",
>   "Chapitre 47", "Tome 11", "T.11") or the ComicInfo title; a chapter file named only
>   "Chapitre 47" takes its folder's name as the series.
> - **"Choose the right match"**: after "Look up all books again" (or "Refresh info"), a window
>   lists the top results for each unsure book, to pick one, search under another name, skip it
>   or dismiss it.
> - **Suwayomi**: add a Suwayomi server as a catalog by its address on your network (e.g.
>   `192.168.1.20:4567`, the OPDS path is added for you). Chapters download as CBZ named
>   "Series - Chapter", also those Suwayomi hasn't downloaded itself (fetched page by page, without
>   touching its reading progress), and a series lists them first to last. Plain http is allowed for
>   catalogs on your own network only.
> - **Book info from your server**: a book downloaded from Calibre, Calibre-Web or Komga keeps the title,
>   series, tags, year and summary it has there. Your own edits take priority. "Update from server" (menu of a book or
>   series, or Settings → Catalogs) takes the changes made there since.
> - **Send to Calibre** lets you review your edits side by side and choose which fields to send back to the Calibre content
>   server. Open the book menu or choose "Save and send…" in Edit info. Confirmed fields follow Calibre again.
>   Backups keep the link between the book and its catalog.
> - **Online shelf** (Library | Completed | Online): every series and book of your catalogs, with
>   what is already in the library; filters per catalog, Series / Books, "Not in library".
>   **Series info** gives an online series the series name and author its chapters take in the
>   library. Volumes already downloaded show a check and are never downloaded twice (tracked
>   by file, so renaming the series doesn't lose them). A series' collection offers the volumes
>   the catalog has and the library doesn't ("Download all"), and so does the card on the bottom
>   screen for the online series with the focus. The card of a book of your library says which
>   volumes come next in your catalog and downloads them; "Open series" in a book's menu does the
>   same for the gamepad. Offline, the shelf shows what was found last time.
> - **Automatic downloads** (Settings → Catalogs): keep 1–5 volumes / chapters downloaded ahead of
>   where you are, from your catalog, whatever folder your volumes come from; remove finished ones
>   (all, all but the last, all but the last 2) - catalog downloads only, or watched folders too
>   when you allow it.
> - **Downloads screen**: every download with its progress, size, speed, Cancel / Retry; a badge
>   in the library and an Android notification while downloading.
> - A series' missing volumes are listed in reading order, and those before your first volume are
>   hidden until "Earlier". Calibre in other languages is recognised. "Mark as completed / unread"
>   sends a book back to its first page.
> - **Filters (Y)**: in the library, Y opens a Filters pop-up - Library: type, reading state,
>   genre, needs review; Online: catalog, Suwayomi (Mihon) category, series / books, in the
>   library or not. French and English genre names are merged ("Drame" = "Drama").
> - **Spines and back covers**: generated spines look printed (the cover's colour, the volume
>   number in a box, the series in tall condensed type, author, publisher, a small picture from
>   the cover); Edit info can set one back cover for a whole series.
> - **Reading mode per type** (Settings → General): Books, Manga and Comics each open in the
>   mode you choose (Book, Book reversed, Top screen, Bottom screen, Top upright, or the last one used); a
>   book whose mode you change yourself keeps its own.
> - **Save page**: Select opens the reading menu, whose "Save page" puts the page(s) on screen
>   in Pictures/Thor Reader.
> - **Aurora look**: one set of colours and text styles everywhere, a white gamepad
>   focus ring that shows on any cover, white chosen chips; the theme colour is kept for each
>   screen's main button. Its own line icons instead of emoji and text signs. That colour can come
>   from the book's cover (Settings → General → Theme colour → "From cover", the default). The
>   library's background shows the cover's colours and drifts gently for 20 seconds after you pick
>   another book (Settings → Animations → Background: Gentle, Fluid - the colours flow past each other
>   without mixing - or Still); pop-ups are frosted glass.
>   The library has a new bar with one sort menu, an even grid of covers with titles and progress,
>   the current book's details under the cover flow, and a gamepad help line; closing a pop-up puts
>   the gamepad back where it was. The bottom screen shows the card of the book you're on, with
>   its series and a button to read (Settings → Library → "Book details on the bottom screen").
>   The reading menu has quick tiles, a page slider with the chapters marked, which the gamepad can
>   move, and the same page numbers everywhere; B closes an open part first, then the menu.
>   Pop-ups keep their title and buttons on screen while the list scrolls, open with the gamepad on
>   something harmless and never lose it; the built-in keyboard is black, with a strip that follows
>   the cursor. Settings are one glass sheet with a tab column, switches, and a question before
>   anything saved is removed or signed out. A series opens as one grid with a button to go on
>   reading; the volumes you don't have take one row per run, with their download.
> - **Updates from the app** (Settings → About): it looks for its own new versions on GitHub (once an
>   hour at most, can be turned off) and says so in a pop-up when the app opens. It shows what's new, downloads the version when
>   you ask, checks it, and Android asks before installing it.
> - Fixed: a catalog search template with leftover parameters crashed on Android (a regex Android
>   rejects).

A reading app designed for the AYN Thor to read books, comics, and manga in whatever
orientation you want.

[<img src="docs/badge_obtainium.png" alt="Get it on Obtainium" height="54">](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22dev.thorreader.app.plus%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2FZarteHM%2FThorReaderPlus%22%2C%22author%22%3A%22ZarteHM%22%2C%22name%22%3A%22Thor%20Reader%2B%22%2C%22additionalSettings%22%3A%22%7B%5C%22includePrereleases%5C%22%3Atrue%7D%22%7D)

Thor Reader+ looks for its own updates and installs them when you ask (**Settings → About**), so
Obtainium is optional.
If you prefer [Obtainium](https://github.com/ImranR98/Obtainium), tap the badge on the Thor (with
Obtainium installed), or add `https://github.com/ZarteHM/ThorReaderPlus` in Obtainium.
Thor Reader+'s versions are full releases: "Include prereleases" isn't needed. The original app is at
[dylosama/ThorReader](https://github.com/dylosama/ThorReader).

Thor Reader is made for the **AYN Thor**, the dual-screen Android clamshell handheld. It uses both
screens the way a book would: hold the Thor sideways and the two screens become the two pages
of an open book. You can also read on one screen and use the other for touch controls or another app.

**New in 0.3:** three library views (List, Grid, Cover flow), series collections for books and
manga, a 3D Inspect view, page-turn and open/close animations, reading progress sync with
CrossPoint / KOReader, OPDS catalogs and burn-in protection. 0.3.1 polishes and fixes all of it
after a full review - see [CHANGELOG.md](CHANGELOG.md).

## Screenshots

Taken on an emulator with the Thor's two screens, in a drawn device. The covers and the manga were drawn for these
pictures.

| | |
|---|---|
| ![Cover flow: books turned to show spine and cover](docs/screenshots/1-cover-flow.jpg) **Cover flow** - the library as books standing turned; the chosen one's card is on the bottom screen | ![Grid view](docs/screenshots/2-grid.jpg) **Grid** - covers, with a small mark for the mode each book opens in |
| ![List view](docs/screenshots/3-list.jpg) **List** - title, author and progress | ![Inspect](docs/screenshots/4-inspect.jpg) **Inspect** - a 3D book to spin and zoom |
| ![Manga collection](docs/screenshots/5-manga-collection.jpg) **Manga collections** - volumes, chapters and the ones you're missing | ![Settings, Sync tab](docs/screenshots/10-sync.jpg) **Sync** - reading progress with CrossPoint / KOReader |
| ![Book mode across both screens](docs/screenshots/6-book-mode.jpg) **Book mode** - hold the Thor sideways: two screens, two pages | ![Page curl](docs/screenshots/7-page-curl.jpg) **Page curl** - the sheet turns across the hinge (or flip, slide, fade) |
| ![Read-aloud](docs/screenshots/8-read-aloud.jpg) **Read-aloud books** - the audio plays and the sentence is marked | ![Search in a book](docs/screenshots/9-search.jpg) **Search** - every place in the book, with its page |

## Reading modes

Each book remembers its own mode. Switch from the reader menu.

| Mode | How you hold it | What you see |
|---|---|---|
| 1. Book | Sideways, top screen on the left | Left page on the top screen, right page on the bottom screen |
| 2. Book reversed | Sideways the other way | Left page on the bottom screen, right page on the top screen |
| 3. Top screen | Normally | A two-page spread on top with controls below |
| 4. Bottom screen | Normally | One page (or two) below with controls above |
| 5. Top upright | Sideways, top screen on the left | One tall page on top with the controls turned the same way below |

The controls let you turn pages, jump through the book, open Contents, set a bookmark and
change text size or zoom while scrolling through pictures. The gamepad stays with the book.
After 15 seconds without a touch the controls fade to black. Tap once to wake them.

Under **Settings → General → Screen**, turn off **Controls on the free screen** to leave the
bottom screen free in either Top mode. **Controls on the top screen** works independently in
Bottom screen mode. Both start on. If you switch to another app above the book, the controls
stay away for that reading mode. The library’s **i** button brings back the bottom screen
after you use another app there.

## Features

- Books are laid out to the exact size of each screen; no line is ever cut between pages.
- Running chapter header and page numbers, in the book's own font.
- Themes: Paper, Sepia, and Night (pure black with grey text, for OLED).
- Comics and manga: fit-to-screen, double-page spreads split across both screens in book
  modes, right-to-left reading (auto-detected from ComicInfo.xml, or set per series),
  double-tap and pinch zoom. In book modes, swipe up on the small screen's page to see it on
  the big screen; swipe up again on the big screen to swap back. Buttons: d-pad right or Y in
  Mode 1, Y in Mode 2.
- Quick navigation: page scrubber, go to page, chapter list, and "back to where I was".
- Page turns by tap, swipe, d-pad and shoulder buttons (hold to flip quickly), always in the
  physically right direction for the current mode. In right-to-left manga the shoulders are
  swapped by default so the easy one goes forward ("Swap L1/R1 for manga" in the reader menu).
- Page-turn animations (reader menu, "Page turn"): a realistic paper curl drawn on the GPU,
  Flip, Slide, Fade or None, per book if you like, at Fast / Normal / Slow speed. Buttons and
  taps curl the page from its bottom (or top) outer corner. In the book
  modes one sheet turns across the hinge from one screen to the other; swipes make the page
  follow your finger. Held buttons and jumps use a quick slide; below 15 % battery pages fade.
- Opening a book lifts its cover out of the library and swings it open across the screens (and
  closes it back into its row); Settings: "Open & close animation".
- Inspect a book (popup on its mode button): a 3D book with the real cover, a spine, the back
  cover and its thickness; spin it, zoom, and read its details on the bottom screen.
- Theme colour: pick the app's accent colour in Settings (8 colours or any hue).
- Reading position, mode and text settings are remembered per book.
- Book modes can use a different text size on each screen ("Same text size on both screens" off
  in the reader menu); the text still flows from one screen to the next without losing a line.
- Library: "Library | Completed" switch, search, and one row to sort the list (Recently read,
  Recently added, Progress, Title) or group it (Author, Series, Genre, Type: Books / Manga /
  Comics); tap the active option again to reverse it. Names in the Author, Series and Genre
  lists can be hidden (swipe left or hold; Settings shows them again), and you can add an
  author or series to books yourself ("+ Add author" / "+ Add series"). Each row shows where you are, the page
  count, the year first published and the format ("277 / 1794 Pages · Published: 1965 · EPUB");
  finished books get a gold star and are also listed under "Completed". Works with the d-pad
  and A/B as well as touch.
- Typing (search, Edit info, Settings) happens on a built-in keyboard on the bottom screen, so
  the list on the top screen stays visible and filters as you type. D-pad + A to type (hold A, or Y,
  for accents), B to delete, X for a space, Start for OK; a physical or Bluetooth keyboard also works.
  Its layout follows the language of the app (Settings → General → Keyboard). In Japanese it writes
  kana, not kanji: paste a kanji title, or search with its part in kana. Server addresses and accounts start
  in Latin letters.
- Bookmarks, as many as you like in a book, shown as a ribbon on the page (choose its colour; swipe it up to remove).
  Closing the lid or leaving the app bookmarks your page automatically, and the ribbon slides
  away again when you come straight back.
- A short first-run tutorial (can be shown again from the reader menu).

## Supported formats

- **Books:** EPUB, MOBI, AZW, AZW3 (KF8), FB2, TXT, HTML / HTM / XHTML, Markdown (.md), DOCX,
  ODT, RTF.
- **Fixed layout:** PDF, XPS.
- **Comics / manga:** CBZ, CBR (RAR4 and RAR5), CB7, CBT, single pictures (JPG, PNG, WEBP, GIF, AVIF), and
  a folder of pictures added with "Add folder" (shown as one comic).

Kindle books (MOBI / AZW / AZW3) must be DRM-free; DRM-protected books show "This book is
DRM-protected". Pictures next to an HTML or Markdown file are shown when the file was added
with "Add folder" (Android only lets apps see a file's neighbours then).

## Book info (looked up online)

Thor Reader fills in missing book details - authors, series, genres, a description, and
whether something is a book, manga or comic - by looking them up online. Only these details
are looked up; your books never leave the device and their files are never changed. You can
correct anything with **Edit info** (in a book's popup in the library); what you change by
hand is never overwritten. Turn it off in **Settings** (the sliders icon in the library).

- **Manga** (AniList) and **books** (Open Library) work automatically, no account needed.
  Japanese manga found this way read right-to-left automatically (unless you set a direction).
- **Comics** (ComicVine) need a free ComicVine API key, and every person needs their own:
  ComicVine limits how often one key may be used, so a key can't be shared or built into the app.
  1. In the library, tap the sliders icon (Settings), then **Get a free key**. This opens
     https://comicvine.gamespot.com/api in the browser.
  2. Create a free account, then copy the key shown on that page.
  3. Paste it into **ComicVine key**, tap **Save key**, then **Test key** ("Key works").
  The key is stored encrypted on the device. Comics that contain a ComicInfo.xml (for example
  tagged with ComicTagger) use that information without a key.
- Books that couldn't be matched confidently show under **Needs review** in the library.

## Privacy & security

**No tracking.** Thor Reader has no analytics, no ads, no crash reporting and no background
work. It never sends your books or your library anywhere. Your reading position is only sent
if you sign in to reading progress sync yourself (Settings → Sync), and only to the sync
server you chose.

**What it can access**

- Only the files and folders you pick with **Add files** / **Add folder** (Android's file
  picker). It has no storage permission, reads your files in place and never changes them.
- Its own private storage: the library database, cover pictures, and caches it can re-create
  (unpacked comics, page layouts, converted books, saved online answers - limit and
  **Clear cache** in Settings).
- Permissions: Internet (book info, sync and catalogs), network state (to retry a lookup when
  you're back online, and to say so on the Online shelf when you're not), vibration (the small tick at the end of a book), notifications (the
  progress of downloads from a catalog; asked the first time something downloads), listening to a book with the screens off and installing
  apps (only updates of Thor Reader+ itself, when you ask for one; you allow it in Android's
  settings, and Android asks again before it installs). Nothing else.

**Updates** - this is on by default; turn it off in **Settings → About** ("Check when the app opens"). When the app opens or comes back (once an
hour at most, and only if the check is on), it asks api.github.com for the list of Thor Reader+
versions. The request carries no account, no identifier, and neither your device model nor the
version you have; like any website, GitHub sees your internet address. The new version itself is
downloaded from GitHub (github.com, githubusercontent.com) only when you ask.

**Network calls** - updates as above; book info only when **Look up book info online** is on (Settings), HTTPS
only:

| Service | When | What is sent |
|---|---|---|
| api.github.com | when the app opens or comes back, once an hour at most (on by default), or when you press **Check now** | nothing but the request |
| github.com, release-assets.githubusercontent.com | when you press **Download** for a new version | nothing but the request |
| graphql.anilist.co | manga and unlabelled comics | the series name |
| openlibrary.org, covers.openlibrary.org | books; manga volumes | the title and author, or the ISBN; for a manga volume, the series name (or one of its other names) and the volume number; cover download |
| api.mangaupdates.com | manga, with the manga source on "Best match" or MangaUpdates; manga series (their collection, or their card on the bottom screen), when AniList has no number of volumes | the series name (or AniList's name for it) |
| metron.cloud | comics, only if you entered a Metron token | the series name and issue number, your token |
| comicvine.gamespot.com | comics, only if you entered a key | the series name and issue number, your key |
| en.wikipedia.org | manga series (their collection, or their card on the bottom screen) | the series name (or AniList's name for it) |
| www.wikidata.org, query.wikidata.org | book series collections | the series name, or a book's title (for a book with no series) |

Each book is looked up once, answers are cached (30 days for book info), and failures are
retried later (never in a loop). Book content never leaves the device.

Two features you switch on yourself in Settings, under **Sync** and **Catalogs**:

| Service | When | What is sent |
|---|---|---|
| Your sync server (CrossPoint, KOReader or your own) | only after you sign in | your username and a hash of your password; per book, a fingerprint of the file (not the book itself), your position and percentage, and a device name; also the book's title, author and file name (and series, to CrossPoint's server) unless you turn off "Send book title and author" |
| OPDS catalogs you add | while you browse or search one; with the Online tab open, its full list (at most hourly), the covers on screen, and the list of volumes of a series you stay on (while the bottom screen shows its card) or whose collection you open | your search words; the catalog's login if it needs one |

Catalogs use HTTPS, except a catalog on your own network (a home Suwayomi, Calibre, Kavita or
Komga server: localhost, 10.x, 172.16-31.x, 192.168.x, 169.254.x, local IPv6 addresses,
Tailscale's 100.64-127.x, .local / .lan / .home.arpa names), which may use plain http - and
then only to addresses on that same network. Over plain http a catalog's login is only sent to
a server's **IP address** (for example 192.168.1.20), never to a name like nas.lan or
server.local: such names are answered by whatever Wi-Fi the phone is on (a café's too), so they
can browse a catalog without a login, but to sign in over http use the server's IP address, or
use https. A login sent over http travels unencrypted on your network. A Tailscale address
(100.64-127.x) gets the login only while Tailscale is on: Tailscale encrypts that traffic
itself.

**Safety**

- The ComicVine key is encrypted with a key kept in the Android Keystore, never written to
  logs, and the app's data is excluded from backups and device transfers.
- Comic archives and e-books are checked before use: file names inside archives can't escape
  their folder, and oversized or "zip bomb" content is refused. XML in books is read without
  external entities. Damaged files show a message instead of crashing.
- No JavaScript is ever run (there is no web view; MuPDF's PDF scripts are off), and books
  can't load anything from the internet.
- Release builds only log warnings and errors, never file contents or keys.

## Install

1. On the Thor, open this repository's **Releases** page and download the latest
   `ThorReaderPlus-x.y.z.apk` (or download it on a computer and copy it over).
2. Open the APK on the Thor. If Android asks, allow installing apps from that source
   (Settings › Apps › Special app access › Install unknown apps).
3. Open **Thor Reader+**, tap **+ Add files** or **+ Add folder**, and pick your books.
   Files stay where they are; nothing is copied.

Updates install over the previous version and keep your library, from **Settings → About** or from Releases.

## Building from source

Requires JDK 17 and the Android SDK (platform 34).

```
.\gradlew assembleDebug      # -> app\build\outputs\apk\debug\ThorReader-<version>-debug.apk
.\gradlew assembleRelease    # -> app\build\outputs\apk\release\ThorReader-<version>.apk
```

Release builds are signed with a keystore described by a local, untracked
`keystore.properties` file (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`).

## Credits and licences

Thor Reader is free software, licensed under the **GNU Affero General Public License v3.0**
(see [LICENSE](LICENSE)), because it is built on MuPDF.

- **[MuPDF](https://mupdf.com)** by Artifex Software — document rendering and layout.
  Licensed under the GNU AGPL v3.0 (commercial licences available from Artifex).
- **[junrar](https://github.com/junrar/junrar)** — reading CBR (RAR) comics.
  Licensed under the UnRAR licence (free to use; may not be used to re-create the RAR
  compression algorithm).
- **[Apache Commons Compress](https://commons.apache.org/proper/commons-compress/)** — reading
  CBZ and CB7 comics. Apache License 2.0.
- **[XZ for Java](https://tukaani.org/xz/java.html)** — LZMA/7z decompression. Zero-Clause BSD
  (0BSD) licence.
- Online book info: [AniList](https://anilist.co) and [MangaUpdates](https://www.mangaupdates.com)
  (manga), [Open Library](https://openlibrary.org) (books, manga volumes),
  [Metron](https://metron.cloud) and [ComicVine](https://comicvine.gamespot.com) (comics, with your
  own token / key). Metadata only.
- **[commonmark-java](https://github.com/commonmark/commonmark-java)** — Markdown to HTML (used
  when MuPDF can't open a .md file itself). BSD 2-Clause licence.
- Apache Commons Compress also reads CBT (tar) comics.
- The AZW3/KF8, MOBI, DOCX, ODT and RTF readers are Thor Reader's own code (AGPL v3), written
  from the public format descriptions; converted books are kept as EPUB files in the app's
  private storage.
- AndroidX, Jetpack Compose and Room — Apache License 2.0.

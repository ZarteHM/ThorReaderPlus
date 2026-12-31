# Thor Reader — Project Plan

Android e-reader app for the **AYN Thor** (dual-screen Android clamshell handheld).
The owner has no coding experience: all code work is done by Claude; anything the owner
must do is explained in plain words.

## Status

| Milestone | Status |
|---|---|
| 1. Dual-screen setup | DONE (2026-11-23). Gyro auto-detection removed in milestone 2. |
| 2. Manual modes + real reading + comics/manga | Rounds 1–3 tested on Thor. Step 10 (quick page navigation, app icon, GitHub + signed release) = **v0.1.0**, BUILT 2026-11-24 |
| 2b. v0.2.0 (step 11): per-screen font size, more formats, tutorial, library views/search/sort, completed books | BUILT 2026-11-24, to test on Thor (see "v0.2.0" below) |
| 3. Bookshelf | not started |
| 4. Animations (book enchant-out, OpenGL page curl) | not started |
| 5. Polish | not started |

## Project setup

- Folder: `C:\Users\Dylan\thor-reader`
- Package: `dev.thorreader.app`
- Kotlin + Jetpack Compose, Gradle with wrapper
- minSdk 33, targetSdk 34, ABI arm64-v8a
- Log tag `ThorReader` for all logging.
- Second screen is driven with `android.app.Presentation` (written from scratch; the old
  `zelda-ds` project was not on this PC).

### Thor display facts (measured)

- Display id **0** = top screen, 1920x1080, density 2.30625.
- Display id **4** = bottom screen, 1240x1080, density 2.30625. (The bottom screen's id is 4, not 1.)
- Find the bottom display by id 4; fall back to "the first non-default display" if id 4 isn't present.

## Licensing

- **MuPDF** (`com.artifex.mupdf:fitz`, from Artifex's Maven repo `https://maven.ghostscript.com`)
  is licensed under the **GNU AGPL v3** (or a commercial licence from Artifex). Using it means
  this app, if distributed, must also be released under the AGPL with full source code
  available to its users. Fine for personal use; revisit before any public/commercial release.
- **junrar** (CBR/RAR): UnRAR licence (free use; may not be used to re-create the RAR
  compression algorithm). RAR4 and RAR5; password-protected archives are refused.
- **Apache Commons Compress** + **XZ for Java** (CBZ/CB7): Apache 2.0 / public domain.
- AndroidX / Room / Compose: Apache 2.0.

## How the app works (as of milestone 2)

### Reader controls in 6.7

- T46 adds Top upright. `isBook` still means two screens, `isSideways` turns input and content and `isTopOnly` leaves the bottom free.
- T47 uses X or More → Zoom in continuous picture scroll. Above full width, left and right pan. Up, down and the shoulders still scroll.
- T48 routes the right stick through the same key handler as the left stick only while reading.
- T49 previews 6–24 pt during a pinch. With separate text sizes, only the touched screen changes.

### Five manual reading modes (orientation sensor NOT used)

On-device testing showed gravity auto-detection was unreliable, so it was removed from the UI
and startup. (The unused sensor code was deleted in step 20.)

1. **BOOK**: device held sideways. Top screen = LEFT page, bottom screen = RIGHT page, both
   rotated 90 degrees so text is upright when held that way.
2. **BOOK REVERSED**: device held sideways the other way. Top screen = RIGHT page, bottom
   screen = LEFT page, rotated the opposite direction.
3. **TOP SCREEN**: device held normally. Two-page spread on the top screen only. The bottom
   screen shows touch controls unless disabled or left to another app.
4. **BOTTOM SCREEN**: device held normally. Reading on the bottom screen only, single page by
   default, with a setting for a two-page spread. The reader moves to display 4
   (`ActivityOptions.setLaunchDisplayId`). The existing top window can stay for touch controls.
   If the device refuses that, the app falls back to a black top screen + Presentation on the
   bottom screen (logged).
5. **TOP UPRIGHT** uses the top screen alone, turned as in Book. It has one 1080 × 1920 slot.
   The bottom screen works as in Top screen. Opening and closing use a fade.

**Reading controls**. Two separate switches under General → Screen start on. In Top modes,
`BottomUse.PANEL` follows the keyboard, marks, panel reading and recap. The library card and the
controls share `CardYield` and the library recall button. In Bottom mode, MainActivity keeps its
own window without focus. It releases it when hidden by another app. BottomActivity never
starts a task for controls. Both activities use the same session in ThorApp.
`PanelLight` counts 15 seconds from display or finger lift. Only touching the controls resets it.
Check gamepad focus after a touch on both screens on a Thor, then switch apps, close the book
and change modes during reading. Check the saved page and that no controls remain behind.

**Page sizes in book modes**: each screen uses its FULL area. Top page is 1080 wide x 1920
tall (rotated); bottom page is 1080 x 1240. Reflowable books lay out each page to the exact size
of the screen it lands on. Book title, chapter, progress and clock live in the tap-to-open
reader menu (no permanent header/footer).

**Switching modes**: (a) reader menu (opened by press-and-hold, see below), with five
labelled mode buttons with icons, or (b) Select, when enabled, cycles 1→2→3→4→5 with a brief
on-screen label. Last mode is remembered. Touch works on whichever screen(s) show pages; d-pad
and shoulder buttons turn pages in every mode, and the direction follows the mode so "next
page" always moves the right way physically.

### Real reading (MuPDF)

- MuPDF Android library from Artifex (latest stable at time of writing: 1.28.5).
- Formats: EPUB, PDF, MOBI, FB2, XPS, TXT, CBZ, CBR (junrar), CB7 (commons-compress).
- "Add books": Storage Access Framework, multiple files OR a whole folder (scanned for supported
  files). URI permissions are persisted; files are NOT copied.
- Temporary list screen (title, author, format, cover thumbnail). Book data is in a Room
  database that the future shelf will use.
- Metadata extracted and cached on import: title, author, series + number, genre/subjects,
  page count, cover image. Sources: EPUB OPF (incl. calibre:series and belongs-to-collection),
  ComicInfo.xml in CBZ/CBR/CB7 (Series, Number, Writer, Genre, Manga), PDF metadata, FB2
  title-info, filename parsing as fallback.
- Current position remembered per book; reopens there.
- Pages pre-rendered ahead and behind for instant turns (no animation yet).
- Reader menu: font size, margins, page theme (Paper / Sepia / Night = pure black, grey text).
  Text settings only apply to reflowable formats.
- **Menu & touch (changed after testing)**: the menu opens by PRESS-AND-HOLD anywhere on a page
  (default 2 s, setting 0.5–3 s in the menu); a ring fills up while holding, letting go early
  does nothing. Start button also opens it. Single tap: left half = previous page, right half
  = next page (flipped in right-to-left). "Return to reading" and "Close book" are big buttons
  at the top of the menu.
- **No line is ever split across pages.** Content that can't fit one page (huge image, table,
  very tall PDF/comic page) gets a page that scrolls on its own (vertical drag), with a fade and
  a "more" hint at the bottom; horizontal swipes still turn pages. Every overflow is logged
  (`OVERFLOW` in logcat) with book, chapter/page and how much it overflowed.
- **Fast opening**: reflowable books open at the saved position after laying out only the
  current chapter; the rest is laid out in the background (small progress pill, never a
  blocking screen) and cached on disk per text layout. Font/margin changes are debounced 400 ms.
  Comics read image sizes from file headers only, cached on disk.
- **Mode changes never close the book.**
- **Manga direction per series**: setting the reading direction on one volume applies it to
  every book in the same series, including volumes imported later. Library has a per-book
  "Manga (right-to-left)" toggle (also series-wide).

### Comics and manga

- Fixed-layout pages (comics, PDF, XPS) are scaled to fit each screen, aspect kept, black around.
- Right-to-left reading: auto-enabled when ComicInfo.xml says `Manga = YesAndRightToLeft`, plus a
  per-book "Reading direction" toggle in the reader menu. In RTL, page order across the two
  screens, tap zones, swipes and button directions all flip.
- Double-page spreads (image much wider than tall): in book modes split down the middle, one
  half per screen, ordered for the reading direction. In modes 3/4 shown whole.
- "First page alone" (reader menu, More; off by default): `paginateFixed` puts a `BlankUnit` before page 1, so page 1
  is in the second slot of the first view and 2-3, 4-5 share one. Only with two pages per view, and not when page 1 is
  a double page. `LayoutConfig.firstAlone`; pref string set `first_page_alone` (series keys / "book:<id>", only the
  ON ones), in backups as `firstAlone`. Endless scroll keeps the layout it has until pages are shown again.
- Changing the layout of a comic / PDF stays on the page the last one was opened at while it is on screen
  (`Pagination.placeToKeep`), so switching a setting or mode back and forth doesn't drift.
- Double-tap to zoom, pinch to zoom/pan on comic/PDF pages; double-tap again to reset.

### Per-book modes, library and reader details (step 6)

- **Each book remembers its own mode (1–4).** A newly imported book gets the last mode used
  while reading. Opening a book switches to its saved mode; changing mode while reading saves it
  to that book.
- **Closing a book always returns to Mode 3** (Top screen) with the library on the top screen
  and the bottom screen released — from any mode, including Mode 4 on display 4 (clean move back
  to display 0; the Back guard from step 5 covers the handover). The book's saved mode is not
  changed. **The app always starts in Mode 3 on the library.** The Select button does nothing in
  the library (modes belong to books now).
- **Library row**: no mode-button row, no per-row Manga/Remove buttons. One square icon button at
  the right end of each row shows that book's mode icon. Tapping it opens a small popup beside it
  (to the right; to the left if there's no room) with the five modes (current highlighted), a
  "Manga (right-to-left)" toggle (whole series), and "Remove from library" in a warning colour
  with a confirm step (never deletes the file). Tapping outside / Back closes it. D-pad + A work
  inside it.
- **Running header and page number** (like a printed book), toggle "Header & page number" in the
  reader menu (updated in step 8):
  - **Books (EPUB, MOBI, FB2, TXT)**: PLAIN TEXT, no pill — drawn into the page in the book's own
    body font, 80% of the text size, in the theme's muted text colour. Space is reserved in
    pagination (band grows with the font size) so text never overlaps.
    - Chapter header only on the LEFT page of each view (left screen in modes 1/2, left page of a
      spread in modes 3/4), top-left; every page in single-page Mode 4. Right-to-left books:
      top-right of the RIGHT page.
    - Page number bottom-right on every page (bottom-left in right-to-left books).
    - Header text: the DEEPEST TOC entry containing the page; if that is only a part/book name
      (has sub-entries, starts with Part/Book/Volume…, or repeats the book title) or there is no
      TOC: the h1/h2/h3 heading at the start of the current section (EPUB HTML); otherwise
      "Chapter N", numbering the real text sections (≥ 12 lines) within that part, from the
      spine. The book's own title is never shown. Source logged per section
      ("Header for '…' section N: … from TOC/HEADING/NUMBERED").
    - Long titles truncated with "…". Page numbers appear once the whole book is laid out.
  - **Comics / manga / PDF**: page number only, bottom-right, as a small house-style pill over
    the art (art keeps full size).
- **Edge feedback**: trying to turn past the first/last page (tap, swipe, d-pad, shoulder) shows
  a soft dark curved shadow growing from that page's outer edge — follows the finger on a swipe
  and eases back on release; a quick in-out pulse on tap/button — plus one light haptic tick.
  Respects reading direction and book modes (shown on the screen holding the edge page). (The
  "End" label was removed in step 8.)
- **Reader menu** shows the book cover (cached cover, or a generated placeholder from title and
  author) with title, author and progress, right under "Return to reading" / "Close book".

### Quick page navigation (step 10, part of v0.1.0)

- **Scrubber**: tapping the page number (bottom corner; bottom-left in RTL) opens a thin
  house-style bar along the bottom of that page. Dragging moves through the book with a floating
  "Page N of M · chapter" label; pages follow live (throttled to ~10 updates/s). Letting go jumps
  there; tapping outside or B cancels and returns. D-pad left/right = 1 page, shoulders = 10
  pages (physical direction, so RTL runs right-to-left), A = confirm, B = cancel.
  (Look changed by Aurora L7: "p. N", chapter, "of M" on a glass bar; see "Visual style", Reader menu.)
- **Holding** a page-turn button or the d-pad flips continuously: one turn at once, then after
  450 ms every 320 ms, speeding up ×0.85 per turn down to 60 ms; stops on release, at the edge of
  the book, on focus loss/pause, mode change, opening the menu or the scrubber, or closing the book.
  (System key-repeat is ignored.) The release is looked at before anything can take it (`HeldButton`,
  `ThorApp.stopIfReleased`).
- **Reader menu**: full-width progress slider, -10 / -1 / +1 / +10 (views, not pages; mirrored in
  RTL: +10 +1 … -1 -10), "Go to page" number pad (PDF/comics: real page numbers; books: this
  layout's page numbers, available once fully laid out), "Chapters" list (TOC / running-header
  names) with the current chapter highlighted.
- **Back to page N**: after any jump (scrubber, slider, ±, go-to-page, chapter) a "↩ Back to page N"
  house pill shows for 6 s; the menu offers it for 2 minutes. A burst of jumps within 10 s keeps
  the original place. Positions are stored as Anchors (location in the book), never page numbers.
- Code: `ReaderSession` (beginScrub/scrubTo/scrubPhysical/endScrub, jumpTo/jumpBy/jumpToPage/
  jumpBack, backTarget), `Pagination` (pageCount, viewOfPage, pageNumberOfView, chapters),
  `ui/Navigation.kt` (ScrubTrack, ScrubberBar, BackPill, PageSteps, JumpChips, NumberPad, ChapterList),
  `ThorApp.startRepeating/handleScrubKey`.

### v0.2.0 (step 11)

0. **Debug signing**: when `keystore.properties` exists, the debug build is signed with the
   release key, so debug and release APKs install over each other (library kept). Same
   applicationId; debug label "Thor Reader (dev)" (`res` value overridden per build type).
1. **Separate font size per screen** (book modes 1/2): menu toggle "Same text size on both
   screens" (default on). Off: "Top screen" / "Bottom screen" size controls. Modes 3/4 show one
   control (mode 3 edits the top size, mode 4 the bottom size; identical while the toggle is on).
   - How the text stays continuous: the book is laid out ONCE, at the larger of the two sizes,
     in a column as wide as the larger-text screen allows. The screen with the smaller size
     draws the same lines scaled down (vector, so still sharp) in a slightly narrower centred
     column, and fits proportionally more lines per page. Every page is still whole lines of
     one single flow, so nothing is lost, repeated or cut. Trade-off: the smaller-text screen
     has wider side margins (by the size ratio, e.g. 9 vs 10 pt = 10% narrower column).
   - `LayoutConfig.slotFontPt` (per slot, reading order), `fontPt` = the larger (layout size);
     `SliceUnit.scale`; layout id / disk cache keyed by both sizes (LAYOUT_VERSION 4).
   - Text settings (sizes, same-size toggle, margins) are now saved PER BOOK (Room columns);
     a book without its own settings takes the current ones the first time it opens.
2. **More formats** (decided at run time where MuPDF might do it natively: the app logs
   `MuPDF native support: ...` at start, from `Document.recognize`):
   - HTML/HTM/XHTML: MuPDF natively; images next to the file are supplied through a MuPDF
     `TreeArchive` when the file was added with "Add folder" (SAF only lets us see siblings
     then). Single picked files show text without pictures.
   - Markdown, DOCX: MuPDF natively when it recognises them, otherwise our own converters.
   - AZW3/KF8, AZW, ODT, RTF: our own small converters (no new libraries) -> a cached EPUB in
     `filesDir/converted/`, which MuPDF then reads like any EPUB (chapters, headings, TOC).
     MOBI/AZW/AZW3: DRM detected from the file header -> "This book is DRM-protected".
   - CBT: tar via the existing Apache Commons Compress (random access, like CBZ).
   - Single image files (JPG/PNG/WEBP/GIF/AVIF, decoded by Android) = a one-page comic; with
     "Add folder", a folder holding images and no books = one comic (named after the folder).
3. **Tutorial badges**: house-style pill with a small arrow, 4 steps in order (library empty ->
   add buttons; first book; reading -> hold/Start; menu -> mode buttons). Step stored in prefs
   (`tutorial_step`); a tap anywhere (not consumed) or doing the step advances. Reader menu:
   "Show tutorial again". Start (and the Menu key) open the reader menu; key codes are logged.
4. **Library**: "Library | Completed" switch, view chips All · Authors · Series · Type · Genre
   (category lists with counts -> books, back arrow / B), search (title, author, series), sort
   (Recently read, Recently added, Title, Author, Progress; Completed also "Date completed").
   View and sort remembered. Everything focusable for d-pad + A / B.
5. **Row second line**: "412 pages · EPUB · 37%" (pages = `Book.layoutPages` saved when a full
   layout finishes, else the import page count; "Not started" instead of 0%).
6. **Completed**: reaching the last page (by turning/jumping) sets `Book.completedAt`. Gold star
   after the title. Popup: "Mark as completed" / "Mark as unread" (unread keeps the position).
   Completed books live in the Completed view (default sort: date completed).
7. versionName 0.2.0, versionCode 2. Room DB v4 (migration 3->4 adds the new columns).
8. **Bookmark (step 12, still v0.2.0)** (several per book since 0.3.1-plus.21: see "Marks"): ONE per book, stored as an Anchor (book location:
   `Book.bookmarkChapter` / `bookmarkFraction`, fixed pages use fraction 0.5 for the right half of
   a split spread), so it survives font/margin/mode changes. Reader menu: "Bookmark" toggle under
   Return / Close (two-page views ask "Left page / Right page"), "Go to bookmark" when it is on
   another page, round colour swatch -> picker (8 presets, blue default; "Custom" hue slider; live
   ribbon preview; one global colour, `Settings.bookmarkColor`). Ribbon: slim notched ribbon from
   the top edge, top-left of a left page / top-right of a right page (single pages: top-left, or
   top-right in RTL, like the running header). Swipe UP on it = off (slides up; no page turn, no
   hold ring).
   - **Auto**: leaving while a book is open (last activity stopped - app backgrounded, swiped
     away, lid closed - or ACTION_SCREEN_OFF) sets the bookmark on the later page of the view
     (right-hand page; left-hand in RTL). Coming straight back to the same open book (activity
     started again / ACTION_SCREEN_ON while visible) removes it after 1.2 s so the ribbon is seen
     sliding away. Mode-change handovers are ignored (2 s guard). If the book was closed or the
     app killed, the bookmark simply stays. Every on/off is logged: `Bookmark ON/OFF ... (reason)`.
   - While the menu is open the d-pad moves through the menu (no page turns) and B closes the
     colour picker, then the menu.
   - Completed books stay in the Library view too (star); the Completed view lists only them.
     Their row line is "22 / 22 · CBR" with the page in green (`CompletedGreen`).
   - Library row line: "277 / 1794 · EPUB" (current page in the bookmark colour, from
     `Book.lastPage` of the last-used layout; estimated from progress if unknown), "Not started ·
     EPUB" if never opened. Room DB v5 (`MIGRATION_4_5`).

### App icon (step 10)
- `icon.svg` (repo root) is the master design on the 108×108 adaptive grid.
- Adaptive icon: `res/drawable/ic_launcher_background.xml` (#17181C),
  `ic_launcher_foreground.xml` (all artwork; the SVG's scale 0.8 around (54,54) = vector `group`
  pivot 54/54, scale 0.8; rounded rects and circles as arc path data with identical coordinates;
  the R's bowl kept as the same arc command), `ic_launcher_monochrome.xml` (same paths, white,
  for themed icons). `mipmap-anydpi-v26/ic_launcher(.round).xml`. Label "Thor Reader".

### GitHub and releases (step 10)
- Repo: https://github.com/dylosama/ThorReader (branch `main`). Commits are authored as
  `dylosama <dylosama@users.noreply.github.com>` (keeps the personal email private).
- LICENSE = AGPL-3.0 (required by MuPDF). README has modes, formats, install, credits.
- `.gitignore` excludes build output, local.properties, .idea, *.apk/*.aab, keystores,
  keystore.properties, all e-book/comic files, and step*.md task prompts.
- **Release signing**: keystore `C:\Users\Dylan\keys\thor-reader-release.jks` (outside the repo,
  PKCS12, alias `thor-reader`, RSA 4096, valid 100 years). Passwords only in
  `keystore.properties` (git-ignored) which `app/build.gradle.kts` reads. **The .jks file and
  its password must be backed up**: without them no update can ever install over v0.1.0.
- Version: versionName 0.2.0, versionCode 3 (increase versionCode for every release; code 3 =
  0.2.0 re-release with the step-21 fixes).
- Build: `.\gradlew assembleRelease` -> `app\build\outputs\apk\release\ThorReader-<versionName>.apk`
  (named by Gradle itself, `applicationVariants` in app/build.gradle.kts; debug:
  `app\build\outputs\apk\debug\ThorReader-<versionName>-debug.apk`).
  The owner uploads it to GitHub Releases manually.
- Since v0.2.0 debug builds are signed with the release key too (when keystore.properties
  exists), so debug and release install over each other. A debug APK built BEFORE v0.2.0 (old
  debug key) still needs one uninstall first.

## Visual style

**Aurora** (redesign started 2026-12-21; L0 "tokens and focus", L1 "icons", L2
"cover colours", L3 "aurora and glass", L4 "library", L5 "book card and Inspect", L6 "series and collections", L7 "reader", L8 "pop-ups and keyboard", L9 "Settings" and L10 "Online and downloads" done). The chrome (library, book
card, settings, pop-ups) is always dark; only the page follows its theme (Paper, Sepia, Night).
All tokens live in `ui/Style.kt`; raw ARGB values are in `AuroraArgb` (pure, unit-tested in
`AuroraTokensTest`), wrapped as Compose colours by the objects below. No grey or green is written
by hand in `ui/` any more: use a token.

**The pill (unchanged):** `HouseStyle` + `HouseBadge` - 11 sp white text on black at 60 %
(#99000000), full pill, 10 x 3 dp padding, 6 dp from the edges. Used for the overflow hint, page
numbers over comics, progress, the mode badge, toasts. Books' running header and page numbers stay
plain text in the book's font.

| Today (before Aurora) | Aurora token |
|---|---|
| `HouseStyle.TextSize / TextWeight / TextColor / Background / Shape / PaddingH / PaddingV / EdgeGap` | unchanged (the pill) |
| `HouseStyle.PanelBackground #E0141414` | gone: `Modifier.glassPanel` |
| `HouseStyle.PanelShape 14 dp` | `Radius.Panel` 20 dp (centred) / `Radius.Popup` 16 dp (anchored) on glass panels; `PanelShape` stays for framed blocks |
| `HouseStyle.Hairline #33FFFFFF` | `Glass.Hairline #1AFFFFFF` (edges) / `Surface.Divider #14FFFFFF` (separators); `HouseStyle.Hairline` still used outside the glass (screen lots) |
| `HouseStyle.ItemTextSize 13 sp`, `ItemMinHeight 40 dp` | `TypeScale.Body` 14 sp, 44 dp items (screen lots) |
| `HouseStyle.Focus #33FFFFFF` | now `Surface.Focused`, drawn by `auroraFocus` |
| `HouseStyle.Subtle #B3FFFFFF`, `Common.SubtleText #AAAAAA` | now `Ink.Secondary #B8FFFFFF` |
| `HouseStyle.Warning #FF8A80` | `Ink.Warning` (same) |
| `Common.PanelColor #F0181818` | now `Glass.Opaque #E6161616` (mode badge only) |
| `focusClick`: 2 dp accent border | `auroraFocus` (below) |
| Hard-coded greys `#1A1A1A`, `#1E1E1E`, `#262626`, `#2E2E2E`, `#333333`, `#3A3A3A`, `#777777`, `#888888`... | `Ink.*` / `Surface.*` |
| Green "done" (`CompletedGreen`), green / red / amber series status | white (`Ink.Primary`, `ChipColors.On`); status in `Ink.Secondary` |

**Colours**

| Token | Value | Use |
|---|---|---|
| `Ink.Base` | #FF000000 | Screen background (OLED: black = pixels off) |
| `Ink.Primary` | #FFFFFFFF | Titles, active text and icons |
| `Ink.Secondary` | #B8FFFFFF (72 %) | Subtitles, author, values, help |
| `Ink.Tertiary` | #99FFFFFF (60 %) | Gamepad hints, overlines, counters, section titles |
| `Ink.OnFocus` | #E0FFFFFF (88 %) | Quiet small text while its row has the focus |
| `Ink.Disabled` | #61FFFFFF (38 %) | Inactive things |
| `Ink.Icon` | #B3FFFFFF (70 %) | Icons at rest |
| `Ink.Warning` | #FFFF8A80 | Warnings, delete, failures: on black or on the pill |
| `Ink.WarningOnRow` / `WarningOnFocus` | `Ink.Warning` lightened | The same as small text on glass or a row / on a row with the focus (4.5:1) |
| `Surface.Row` | #0DFFFFFF (5 %) | Rows, tiles, keys, quiet buttons and fields at rest (quiet buttons, chips and fields add a 1 dp `Glass.Hairline`) |
| `Surface.RowOnBase` | `Surface.Row` laid on black | Things that slide over or overlap others (missing-volume cards) |
| `Surface.Selected` | #2BFFFFFF (17 %) | Chosen segment or tab |
| `Surface.Focused` | #1FFFFFFF (12 %) | Focused row or tile (with the ring) |
| `Surface.Pressed` | #33FFFFFF (20 %) | Touch press (120 ms), replaces the ripple |
| `Surface.Divider` | #14FFFFFF (8 %) | 1 dp separators |
| `Surface.Track` | #29FFFFFF (16 %) | Progress / slider tracks, cover placeholders while loading |
| `Heat.Low / Mid / High` | #24FFFFFF / #3AFFFFFF / #4FFFFFFF | The journal's calendar: some reading / 15 min / 1 h. White only; a number has 4.5:1 on each (`High` is as light as that allows). With the focus, `Mid` and `High` get only the ring |
| `Switch.TrackOn / ThumbOn` | #D9FFFFFF / #FF000000 | Switch on: **monochrome, never the accent** |
| `Switch.TrackOff / ThumbOff` | #2EFFFFFF / #B3FFFFFF | Switch off |
| `ChipColors.On / OnText` | #F2F2F2 / #000000 | Chosen chip (the spec's `Chip.On`; `Chip` is the composable). |
| `Accent` | the cover's ("From cover") or the fixed setting | **One solid accent per screen: the primary button** (`Chip(primary = true)`, Read, Return to reading, Done). Elsewhere only thin: focus halo, progress, the current volume's edge |
| `Glass.*` | TintTop #12FFFFFF, TintBottom #08FFFFFF, Veil #59000000, Hairline #1AFFFFFF, Highlight #38FFFFFF, Opaque #E6161616, Warm #EB1E1A15 | Frosted glass (`glassPanel`, below); `Glass.Opaque` is also `PanelColor`; `Glass.PopupVeil` (black 40 %) is behind a centred pop-up |

Contrast: text <= 14 sp at least 4.5:1, larger text and icons 3:1, on the lightest possible
background (luminance 0.06); `AuroraTokensTest` and `AmbientMotionTest` check it. Small text in the
accent uses `AccentText` (lightened until it has 4.5:1 on `AuroraArgb.LIGHTEST_ROW`).

**Type** (`TypeScale`, system font): TitleL 28/32 Bold, Title 22/26 Bold, TitleS 17/22 Bold,
Body 14/20, Description 14/21 (`Ink.Secondary`), Label 13/18 Medium, LabelS 12/16 Medium,
Caption 11/14, Overline 11/14 Medium caps +0.12 em (`Ink.Tertiary`), Button 14/18 Bold, Number
(`tnum`), Badge = the pill.

**Radius**: Cover 6 (4 under 64 dp), Field 12, Key 10, Row 14, Tile 16, Popup 16, Panel 20,
Sheet 24, Pill 50 %. **Space**: XS 4, S 8, M 12, L 16, XL 20, XXL 24, XXXL 32 dp.

**Motion** (ms): Press 120, Focus 150, PopupIn 220 / PopupOut 160, Sheet 280, Content 200,
Palette 600, FocusDebounce 150, AmbientRun 20 000 (rise 1 000, fall 3 000, AmbientStop 300). Curves: Standard
(FastOutSlowIn), PopupIn / Sheet `CubicBezier(0.2, 0, 0, 1)`, PopupOut `CubicBezier(0.4, 0, 1, 1)`,
Content LinearOutSlowIn.

**Focus** (`Modifier.auroraFocus(focused, shape, ring, fill, pressed, scale)`; `focusClick` calls
it, so every screen changed at once):
- A 2 dp **white** ring, never the accent alone. `FocusRing.Outside`: 3 dp outside the shape, the
  gap filled with black at 55 %, and a 4 dp accent halo at 45 % from 5 to 9 dp (a stroke, no blur).
  `FocusRing.Inside` (the default of `focusClick`): 1 to 3 dp inside the edge, between two 1 dp
  black-55 % lines, so no `clip` or list can cut it and it shows on a white cover.
  `FocusRing.InsideLight`: for a light shape (chosen chips, a pale accent), the ring on the edge, then
  2 dp of solid black. `FocusBands.ringOn(fill)` picks it where white has under 2:1 on the fill;
  anything filled with `Accent` takes `AccentRing`.
  `FocusRing.None`: something else draws it (the front cover of a series stack).
- `fill`: `Surface.Focused` behind the content (rows, tiles; `focusClick` fills by default).
- `pressed`: `Surface.Pressed`, faded in 120 ms. `focusClick` has no ripple any more. `pressOver`
  draws it over the content (grid covers, which would hide it).
- Text fields: the ring goes around the field's box. `TypingField` takes the space around the text
  as `contentPadding`, never as padding in its `modifier`.
- Small menus in their own window (a book's menu, "+"): `MenuPopup` + `MenuPopupFocus`
  (`PopupFocus.kt`), not a bare `Popup`. A new window has its own input mode, which can start as
  touch even when the gamepad opened it; these pass the opener's mode on, so the ring shows at once
  (and not after a tap). The ring behind hides while such a menu is open. See **Pop-ups** below.
- `scale`: 1.04 in 150 ms; the modifier must come first in the chain then (before any `clip`).
  Not on full-width rows.
- The ring shows only in the gamepad's input mode (`LocalInputModeManager`); after a touch it hides.
  `Modifier.focusIndication(shown, ...)` is the same drawing without that check, for highlights the
  app moves itself (the keyboard's d-pad key).
- Outlines and strokes are made once per size in `drawWithCache`; the press and grow animations are
  read in the draw / layer phase, so nothing recomposes or allocates per frame.
- `Outside` and `scale` need room: 9 dp + the grow. The library has them since L4 (covers, round
  buttons, chips); full-width rows and the tabs in their pill keep `Inside`. Other screens get them with
  their own lot; until then they use `Inside`.
- `focusShown(focused)`: whether the ring shows, for a text or a size that changes with it. Small quiet
  text on a focused row takes `Ink.OnFocus` (88 %): `Ink.Tertiary` and `Ink.Secondary` are under 4.5:1 there.

**Colours from the cover** (L2):
- `engine/CoverPalette.kt` (pure, `CoverPaletteTest`): 24 x 36 pixels -> OKLab, median cut into 8,
  3 k-means rounds -> `bg1`, `bg2`, `bg3` (lightness 0.30 / 0.38 / 0.28), `accent`, `accent2`, `mono`,
  `fallback`. The accent has at least 4.5:1 on black and 3:1 on `bg2`, whatever the cover (checked on
  about 10 000 made-up ones). Black and white cover: charcoal, accent #F2F2F2. No usable accent:
  Orange. No cover: `CoverPalette.NEUTRAL`. Changing the maths: raise `PALETTE_VERSION`.
- `ui/PaletteCache.kt`: `ThorApp.palettes`. 300 in memory (key: cover path + last change, or the
  address for a catalog's cover) and, for library books, `filesDir/palettes/<book id>-<last
  change>.pal` (26 bytes: version, flags, 5 colours, checksum). A missing or damaged file is worked out
  again. On `Dispatchers.Default`, two at a time; on import, when a lookup brings a cover, else the
  first time the book is shown. Log: `Palette: '<title>' in <n> ms (colour|mono|fallback)`.
- `ui/Ambient.kt`: `ThorApp.ambient`, the palette of the current book. `show(book)` at once (Inspect,
  opening a book); with `focus = true` after `Motion.FocusDebounce`, each new request dropping the one
  before, and ignored while a book is open or inspected. `Modifier.ambientFocus(book)` on every
  library / collection / Online item. Log: `Ambient: palette '<title>' (...)`.
- Setting `accent_from_cover`: on unless `accent_color` was already saved (it is only saved when a
  colour is picked), so an upgrade keeps a chosen colour and rewrites nothing. The Room database is
  unchanged. `Accent` (read while composing) changes at
  once; solid fills use `Modifier.accentFill()`, which reads `AccentShown` while drawing and so fades
  in 600 ms with no recomposition.

**Aurora background** (L3; `AmbientBackground`, behind the whole library):
- `ui/AmbientMotion.kt` (pure, `AmbientMotionTest`): `AmbientMath` is the picture (three radial
  spots on black, a dark veil: 30 % top, 36 % middle, 80 % bottom - a little darker than the design's
  20 / 30, for the contrast), as shares of the box it is drawn in. That box is already turned for the
  mode, so the light (`bg2`) is top right for the reader. `AmbientMotion` is the clock: `run`, `stop`
  (300 ms), `freeze`, `startFade`, `step(seconds)`. The phase is kept between runs.
- `ui/Ambient.kt`: `drive()` asks for frames (`withFrameNanos`, 30 updates a second at most) only while
  the motion is `active`, then returns: **no frame at rest, no timer**. `runId` starts it again.
  `trigger(reason)`: another palette, the library shown (after the closing animation), the app shown.
  `ThorApp.ambientHold()` lists what stops it (book, book animation, Inspect, screen saver, typing, any
  glass pop-up); `ambientStill()` what keeps it from starting (setting `ambient_motion`, system
  animations off, low battery). Nothing starts again by itself after a stop. App hidden or screen off:
  frozen at once. While reading there is no background, so a new palette applies with no frame.
- Only backgrounds in a started window count (`attach` / `detach`, from `LifecycleStartEffect`). A stopped
  window's frame clock is paused: when it was the one in `drive()`, `fade` stayed at 0 and every colour froze.
- `phase`, `fade` and `accentShown` change with every frame: **read them only while drawing**.
- `AmbientPainter` draws it: dithered platform gradients of radius 1, made once per palette and moved
  by the canvas (nothing allocated per frame); a fade lays the new picture over the old one.
- Log: `Ambient: run start (<reason>)`, `run end after <n> s`, `stopped (<reason>)`.
- `drift` (0..1): how much of the drift shows. Gentle / Still glides it for as long as a fade (`settle`), even under
  Settings, then no more frames.
- Later: "Fluid", a third choice of Background.

**Glass** (`ui/GlassPanel.kt`, `Modifier.glassPanel(kind, shape)` in place of clip + background +
border; no blur): what is under, a tint lit from the top right (7 % to 3 %, 14 % in the design: too
light for grey text), a 5 % grain, a thin edge and a brighter one at the top right.
- `Frosted` (library pop-ups, Settings): draws the background again at the same place on screen, so it
  hides everything in between. Works in a menu's own window and in the turned modes.
- `Opaque` (typing preview), `Warm` (reading menu over Paper / Sepia), `AmbientOpaque` (reading menu
  over Night, comics, PDF: the book's aurora, frozen, at 35 %). `readerGlass` picks between the last two.
- An open glass pop-up stops the drift (`GlassPopups`). New pop-ups: use it, not a plain background.

**Library** (L4; the screen is `ui/Library.kt`):
- `ui/LibraryModel.kt` (pure, `LibraryModelTest`): `LibraryQuery` -> `ShelfContent.of` = filter, search,
  sort, group and stack, on `Dispatchers.Default`; the old content stays until the new is ready. A
  `ShelfItem` (a book or a stacked series) has its texts and progress ready: nothing is worked out while
  scrolling. A series shows its current volume's line and progress (`SeriesNow`, as for the card and the collection; `LibraryQuery.about`: what is known of the series, from memory or disk).
  `LibraryFrame`: the measures for the space given (`wide` from 640 dp, margins, grid columns, cover flow
  height). `FocusScroll`, `FlowProbe`: scrolling to the focus, and the book in the middle.
- `ui/LibraryBar.kt`: tabs, round buttons, sort chip and menu, search field, status (one at a time:
  import, downloads, info lookup, "128 books"), `BelowAnchor` (menu under its button), `libraryHints`
  (only what works where the gamepad is: `LibraryFocus.on`).
  Wide: one line of buttons, then the sort chip. Compact: tabs + Settings, then sort chip + 4 buttons,
  then (portrait) the status. On the Online shelf the second line has its quick filters (`OnlineChips`).
- `ui/LibraryGrid.kt`: `BookGrid`, `CoverThumbs` (grid covers are scaled to the cell), and what the three
  views share: `Modifier.shelfItem` (A, X, hold, focus), `coverPlace` (for the open / close animation),
  `ItemMenu`, `ModeDisc`, `KeepRingInView` (a focused item is scrolled in with room for its ring).
- `ui/CoverFlowShelf.kt`: `BookFlow` and the title block. `FlowCurrent` = the book with the focus, else,
  after a swipe, the one in the middle.
- `ui/LibraryFocus.kt`: **where the gamepad is**. When the control with the focus is removed (a pop-up
  closes, a group opens), Compose clears the focus and Android gives it to the first control of the
  screen; that was "B in a collection goes back to Recently read". Each control has a name
  (`Modifier.libraryPlace`); `LibraryFocus` ignores focus changes while a pop-up covers the library and
  puts it back after. `ShelfArrival` / `GroupArrival` / `ArriveOn` put it in the books when the library
  opens (the book just closed, else the last read; the list: the first row), when LB / RB change shelf,
  and when the focused item goes away (the item that now has its book, else its neighbour). A change
  behind a pop-up is only remembered (`near`) until it closes; `drop()` forgets a request. New pop-up over the library: add it to `popupOver`.
- The library crops covers, so the open / close animation crops too (`BookAnimMath.cropWidth / cropHeight`),
  opening out to the whole picture on the way. Inspect looks its landing place up again when it closes.
- `ui/Aurora.kt`: `TapTarget` (40 dp to the finger whatever it shows), `RoundIconButton`, `PrimaryButton`,
  `GlassButton`, `ProgressLine`, `FinishedDisc`. `ThorApp.gamepadUsed` lets the help line show.
- Closing a book always goes back to mode 3, so in practice the library is only seen on the top screen.
  The narrow layouts work from the size alone, and small menus are turned with it (L8).

**Book card** (L5; the bottom screen while the library is on the top one):
- `ui/CardModel.kt` is pure: `CardContent` (texts), `Frieze` (the series' row; one place per run of
  missing volumes), `LiveCard` (which book: the focus, 150 ms at rest, like the background), `CardLight`
  (black after 45 s), `BottomUse` (who has the bottom screen), `CardBackdrop` (the blurred cover).
  `ui/LiveCard.kt` draws it: `LiveCardPanel` (at rest) and `InspectInfo` (Inspect) share `BookCard`.
- `PreviewPresentation` holds the card and all of Inspect, so the launcher never shows between them.
  `MainActivity.showBottom` keeps one window; the old one goes once the new one has drawn (300 ms at most).
- The window can't take the focus (`FLAG_NOT_FOCUSABLE`): the gamepad stays on the top screen.
- Text and pictures are ready before the card changes: never the cover of another book. The blur is done
  once per book on the CPU (48 x 72), not live. The card of a book looks nothing up (`MangaSeries.known`); its "Next" row and the online card ask their catalog only, see L10.
- The app can open under a pop-up (Settings, after a restore): the focus waits, but `ShelfArrival` gives the card its book
  already, or the bottom screen would be left to the launcher.
- The 45 s are counted by the card itself, so not when it isn't shown. Black = nothing composed.
- Another app becomes active on the bottom screen while the library or a Top screen book shows
  (`onTopResumedActivityChanged`): the card stays away (`CardYield`, pure). Android doesn't say which app, so
  touching the launcher there counts too. A round "i" button in the library's bar brings the card back; so
  do leaving the app and turning the setting on again, but not the lid or the screen going off.
- Not seen: an app already there before Thor Reader+ starts, or opened after a touch on the keyboard or on
  the reader's bottom page (Android's focus is on that screen already, so nothing changes).
- Settings, Edit info, Review matches and Add author / series turn the card's buttons off
  (`LiveCard.locked`): opening a book would lose what was typed. A touch while the card fades to black
  only lights it (`WakeTouch`).
- In the Book modes the same card is drawn by `PhysicalScreen`, turned; see the note on mode 3 above.
- Not checked on the Thor yet: system bars and touch with a window that has no focus, the app detection.

**Reader menu** (L7; nothing new shows on the page while reading):
- `ui/ReaderMenuModel.kt` is pure (`ReaderMenuTest`): `ReaderPanes` (which pane is open, and B),
  `ReaderTile.shown` (which tiles), `PagePlace` (page numbers), `ScrubMath` (slider, chapter marks,
  buttons), `ChapterSteps`, `readerGlass` and `readerVeil` (black 40 % under the warm glass, else 50 %).
  `ui/ReaderMenu.kt` draws the menu; the slider, the number pad and the chips are in `ui/Navigation.kt`; the chapters are in the panel ("Marks").
- **One pane at a time**, under the tiles; the bookmark colour picker, under its own row, counts as one.
  `ThorApp.menuBack` closes it and gives the focus back to its opener; it answers false when none was open, and
  B then closes the menu. The gamepad's focus goes into a pane when it opens (not after a tap).
- **One solid accent**: "Return to reading", or "Go" while the number pad is open (then the other is glass).
- **Page numbers**: always `Pagination.pageNumberOfView` / `pageCount`, through `placeOf`. Never
  `viewIndex + 1`: a view can show two pages (that was "Page 2 of 90" against "Page 3 of 176"). While
  laying out the numbers aren't known: a percentage, and `backPage` is null.
- **Slider**: in the menu it takes the focus. Left / right (`DPad.physical`, as the Thor is held) = 1 view,
  shoulders = 10; letting go jumps, and so does closing the menu with the button held. `handleKey` offers the shoulders to the menu first; anywhere but on
  the slider they turn the page as before. Its paths and brushes are made once per size; moving it doesn't
  recompose the cover or the settings.
- In the turned modes the d-pad only reaches rows that are composed, so `ChapterList` always keeps one more row in
  view after the focused one (`KeepRingInView`).
- A chosen tile (`Surface.Selected`) gets no focused fill, only the ring: with both, white text is under 4.5:1.
- The rows of "Reading" and "More" are the shared `SettingRows.kt` (see Settings).

**Pop-ups** (L8), two kinds:
- **Next to a button**: `MenuPopup` (`PopupFocus.kt`), 320 dp wide at most, placed by `belowAnchor` ("+", the
  sort) or `besideAnchor` (a book's menu: taller than the room under a cover, so beside it), 8 dp away and 12 dp
  from the edges. Rows are `MenuRow` / `PopupItem`, 44 dp. In the Book modes the window is turned with the library
  (`LocalScreenTurn`, `TurnedPosition`). `MenuPopupBack` makes B close a part of it first ("Remove?").
- **In the centre**: `PopupPanel` (`Popups.kt`): `Glass.PopupVeil` (black 40 %), glass, 640 dp wide at most, 12 dp
  from the edges. `OverlayPanel` = `PanelHeader` (title, round Close), content that scrolls (and fades at an
  edge with more: `scrollFade`), `PanelFooter` (quiet button left, the main one right, always on screen).
  Downloads, a catalog and a series use it too, with their own width; a catalog is a `SheetPanel` (L10).
  `SheetPanel` (Settings) shares the same host (`PanelHost`), so the same focus rules.
- **The gamepad in a panel** (`PanelFocus`, `PopupTest`): `panelStart()` marks where it starts: something A can't
  do harm with (never a match, "Move", "Cancel all" or a picture), else the Close button. `focusClick`
  remembers the last control used (`panelPlace`). Whenever the panel on top has no focus and the gamepad is in use,
  it goes back to that one, else to the start: 60 frames at most, then nothing. `PopupFocusAnchor` is only for a
  panel opened by a tap.
- `popupFocus` holds back the d-pad only. With `exit = Cancel` for everything, Compose also refused
  `requestFocus` from another panel: Edit info over a series never got the focus.
- **Double presses** (`TooSoon`, `rememberTooSoon`): for 400 ms after it appears, an answer that removes or decides
  something ignores A and taps: "Remove", "Turn on" (Remove finished), each book of "Choose the right match" and of
  Add author / series, and A on a keyboard that has just opened. Use it for any new question.
- **Late answers** (`MatchSearch`): a search is numbered, and its results carry their book's id, checked before saving.
- A chosen row (`Surface.Selected`) gets no focused fill, only the ring, like the reader menu's tiles.
- Closing Edit info, Series info or Add author / series (B, Close, a tap outside) still drops what was typed
  without asking, and "Original" / "Default" still removes your own picture at once, as before Aurora.

**Settings** (L9; a seventh tab, About, since 0.3.1-plus.4):
- `ui/SettingsSheet.kt`: the sheet and its tabs. `SettingsFrame` (pure): a column of tabs from 640 dp, else a row that
  scrolls sideways; one line for title, tabs and Close when the screen is low (Bottom screen mode). There, while a
  field is typed in, the sheet keeps above the keyboard (62 % in Bottom mode) and the field scrolls into view (`Field(setting = true)`).
- `ui/SettingRows.kt`: the rows, shared with the reader menu. `OnOffRow` (the whole row is the button), `ChoiceRow`
  (`SegmentPlan`: beside the label up to 4 if they fit, else on lines under it), `FoldHeader`, `HelpText`.
- `ui/MetaScreens.kt` (`SettingsTabContent` and the sections), `TrackingUi.kt` (Reading lists), `ListManage.kt` (Hidden
  items), `Bookmark.kt` (both colour pickers).
- `ui/SettingsParts.kt`: what happens when a press changes the sheet.
  - `AskFirst` / `Question`: asks in the row's place. Use it for anything that forgets something. It scrolls into view.
  - `rememberStep(step)` + `StepColumn`: when `step` changes, the gamepad goes to `start` (harmless), and `SettleGuard`
    ignores A and taps for 400 ms (`TooSoon`), as whole presses, from every finger. It asks for nothing if `start`
    has the focus already (Compose doesn't report it again), and stops once the d-pad moves (`ThorApp.padMoves`). Give it whatever makes rows appear, go or move.
  - `BackLevel`: what B closes before Settings (`ThorApp.backInSettings`).
- Two things are still saved or sent by opening a tab, as before: Library tests a saved ComicVine key that was never
  tested; Reading lists looks again for unlinked series.
- Tests: `SettingsTest`.

**Series and collections** (L6; replaces `engine/MangaCollection`, `engine/BookCollection` and `OnlineMissing`):
- `ui/SeriesModel.kt` is pure (`SeriesPageTest`). `SeriesStock`: what the library has of a series, by number, and which
  one it is at. The card's row (`Frieze`) and the collection (`SeriesPage`) are both made from it, with the same
  `SeriesRuns` (runs of missing numbers) and `SeriesCount`: change the rules there, never in one of them.
- `SeriesPage.parts`: volumes, then chapters, as in the library. `cells` adds the folds. A `Gap`'s key is its **last**
  number: volumes arrive from the first on, so the row (and the gamepad on it) stays. `gets`: what its button downloads.
- `SeriesNow` is the only place that says which volume a series is at: chapters at their place between the volumes when
  the list is known, one file for each number (being read, else finished, else first by title).
- What a download never takes twice: `held` (there in another form: a chapter of an owned volume), a missing volume's
  chapters when the catalog has the volume, and a second file with the same number **and title** (`GetState.of`). All
  stay in the unfolded lines. "Download all" (`downloads`) also leaves out what is before the first owned, unless it is
  shown. **In doubt a file is kept**: `Offer.isSure` is false when files with other titles share the number
  (`OnlineLogic.shared`) or the title says "Part 2", "Extra"... `shared` lets one case through: "Chapter 5" next to
  "Chapter 5: Name" in the list (two groups, one chapter), with no other title, season or number in the name.
- `OnlineLogic.missing`: a book that is the known download of another title doesn't hide a file with its number. That
  one is a `twin`: in the run that follows, or a row of its own ("Same number, another title"); only its row's button
  gets it, not "Download all". Automatic downloads keep the stricter `ownedChecker`.
- What a catalog has goes in the page once the chapter list has been looked up, or after `LOOK_UP_MS`. In the header
  the late buttons come on the left of the main one, so that it doesn't move.
- `ui/MangaCollectionUi.kt`: `CollectionScreen` (over the library) and `InspectCollectionTop` share `SeriesHeader` and
  `SeriesGrid`. The covers are the library's `GridCell` (`lifts = false`: the open animation starts from the tile).
  In the collection a tap inspects and A reads (`GridCell(press =)`); "⋯" is for the finger, X for the gamepad.
  In Inspect the grid is for touch only, as before: the d-pad turns the 3D book.
- `ui/OnlineSeries.kt`: `rememberCatalogSeries` (what a catalog has, worked out off the screen's thread) and
  `rememberKnownSeries` (its chapter map or list; null until the disk has been read, so the first volume shown is right).
- `SeriesPlace`: where the gamepad goes when what it was on goes away. `SettleGuard` (Settings) covers the panel: presses
  do nothing for 400 ms after it opens, after a header button comes or changes (`SeriesButtons`) and after rows or their buttons do. A Download button stays, dimmed,
  while its files come in, so the focus doesn't jump to a cover.
- `InspectState.back`: the collection to go back to; `ThorApp.collectionAt`: the volume it starts on then.
- `SeriesInfoPanel` is drawn after the collection, as it can open from it.

**Online and downloads** (L10):
- `ui/OnlineModel.kt` is pure (`OnlineModelTest`): `OnlineContent` (the shelf's list for one `OnlineQuery`), `OnlineTexts`,
  `Coming` (how far a file is), `OnlinePick` and `OnlineMain` (what the card downloads, and its main button).
- `ui/OnlineShelf.kt`: `rememberOnlineShelf` is called by the library, as the bar shows its counts too. `PlacesArrival`
  puts the gamepad in it. What is done with an item is in one place (`open`, `OnlineMenu`): a book is never downloaded by
  the press that lands on it. `Troubles`: offline, or a row per catalog in error; the row stays while it tries again.
- `OnlineIndex.offline` follows Android's network callback: nothing is asked to know it. `errors` stay until a try works.
  `chaptersKnown` / `complete`: the lists of the last 24 series asked for, one hour, in memory only. `batches`: a series'
  files on their way (the ring on its cover).
- `ui/OnlineCard.kt`: the bottom screen's card (`LiveCard.followOnline`, same `CardLayout` as a book's). The cover is the
  one the shelf has loaded. Moving the focus asks for nothing: the series' list is requested after 800 ms at rest,
  only while the card shows, not when it is in memory, and the request is dropped when the focus leaves.
  "Download all" = `SeriesPage.downloads(false)`, as in the collection. A series that isn't in the library goes through
  `SeriesPage.fresh`, the same rules with nothing owned.
- A library book's card looks its manga series up after 1.2 s at rest (`LookUpSeries`, through `MangaSeries.map`): without
  the number of volumes, its row can't show the ones after the library's last.
- The online card looks nothing up on Wikipedia, AniList or Wikidata: `rememberKnownSeries(lookUp = false)` = memory and disk
  (`MangaSeries.known`, `BookSeries.known`). Books owned and no list (`OnlinePick.sure` false; always so for comics, which
  have none) = "Open in library", no number, and the catalog isn't asked either: without the list, chapters of owned
  volumes would count as missing. The collection still looks it up.
- `OnlineAsk`: the question before the card's "Download all (N)", N > 1. Its files are those of when it opened; it closes
  when the item, the button (N too), `card.locked` or `cardDark` changes. The collection's button has no question.
- **"Next" row** (`ui/NextRow.kt`; `ui/NextModel.kt` is pure, `NextUpTest`): at the bottom of a library book's card, what
  the catalog has after that book. `NextUp.of` takes it from `SeriesPage.parts`, so it is a part of what the collection
  offers; the ranges are the numbers of the files themselves (`SeriesPage.Get.spot`), not `Gap.range`. One sort at a time.
  Volumes owned, only chapters on offer and no chapter list: `unsure`, no number, "Open series"; other words once the
  list was looked up in vain (`MangaSeries.looked`: memory or disk) or when looking up online is off.
  From a volume, chapters start after the last one listed for the volumes so far: one that isn't on the list (10.5) is
  laid after all the volumes. A volume owned from there on that the list doesn't have (just out): `unsure` too. `before`
  and `earlier` don't count here: they start from the library's first chapter. From a chapter, all higher chapters, also those in a missing volume's row.
- Its place (44 dp) is kept from the saved lists (`OnlineIndex.seriesFor`) when the card is made (`ShownCard.next`), so
  nothing moves when the catalog answers; no series there = the card as before. Same 800 ms, one-hour memory and
  `Unreached` as the online card. `NextAsk` is its question (`rememberAnswer` is shared with the online card's).
- `seriesFor` only knows series, and a Calibre list is book by book: no "Next" row there, and nothing in the collection.
- "Open series" (`ThorApp.openCollection`, `ShelfItem.collection`): in a single book's menu, not in the collection's.
- `OnlineIndex.Unreached`: a catalog that didn't answer isn't asked again by the card until "Try again", Refresh, the
  network or a list that came. A `Refused` (HTTP 404...) only counts for that series.
- `LiveCard.listed` / `note` (`CardKeepsUp`): the card's item is always one of the shelf's list, else a short text.
- `ui/CatalogBrowser.kt`: a stack of `BrowsePage`s that keep their rows, scroll and place, so going up asks for nothing.
  Its downloads are in `OnlineIndex.progress` too: closing and opening it again still shows them.
- `engine/SeriesFeed.kt` (`SeriesFeedTest`): the order inside a series, known by its address only. Read in the servers'
  source: Suwayomi (2.1 and later) sorts by its setting `opdsChapterSortOrder`, newest first by default, and takes
  `sort=number_asc`, kept in its "next" links; it is the source's order, so the app sorts by number too. Calibre and
  Calibre-Web sort by series index, in any order when it is the same; it is in each book's description ("SERIES: Name
  [2]"), and if one book has none their order is kept. Komga and Kavita sort a series themselves. `CatalogBrowser` reads
  all parts of a series (40 at a time, then "Load more") before it shows it. A custom series column of Calibre isn't
  recognised. Extras ("Extra 1", "Side Story 2") go after the chapters; this is only here, not in `MangaUnits`.
  `SeriesFeed.read` stops at a "next" link already read. While it reads, the gamepad waits on a "Loading…" button that
  does nothing (Back and Close can both close the catalog). `BrowsePage.cut`: a series that stopped halfway; its row at
  the top has the only "Try again", the button at the end stays "Load more". "Download all" and the collection still use `OnlineLogic.inReadingOrder`.
- `ui/DownloadsPanel.kt`: `Downloads.rowLine` says only what is known; `Job.estimated` = a size guessed page by page.
  `retry` keeps the row (waiting) rather than add a new one at the top. `Downloads.JobList` (`DownloadsTest`): the rows
  without the app. A file's own row is given to `Catalogs.download` (`waiting`): cancelled meanwhile, it doesn't start.
- `opds/CoverCache.kt`: covers by address with the width they were loaded for; a small one never serves a larger place.
  `await`: until something else has loaded one of these addresses; the Online shelf uses it (`Catalogs.lateCover`)
  after the server refused a cover. No request while waiting, one at most when a smaller picture came.
  `coverLater`: that wait, plus one more try (`Catalogs.coverAgain`, 3 at a time) each time `OnlineIndex.returns`
  changes: the app is on screen again, or the catalog's window closed. Offline, that try waits for the network.
  The card on the bottom screen loads no picture of an online item, it only has the one its place on the shelf gave
  it. A place that starts takes it back (`LiveCard.coverOf`), so the card can't show a cover the shelf hasn't got.
- Presses held back: `SettleGuard` on the sheet, the panel and the shelf's "Download" (the list moved), `rememberTooSoon` on each button that changes in place.

**Keyboard** (redone in 0.3.1-plus.25, versionCode 30; spec `notes-equipe/design/clavier.md`). Nothing animated.
- `ui/KeyboardModel.kt` is pure (`KeyboardTest`): `KeyboardLayout` (AZERTY, QWERTZ, QWERTY, ñ, ç, kana), `Accents`, `KeyboardFrame` and
  `KeyPlan` (where each key is, in dp), `KeyTouches` (each finger: press, hold, slide, repeat). It has no timer: the screen waits until
  `deadline`, then calls `tick`. `ui/Romaji.kt` (pure) writes kana.
- `ui/Typing.kt`: `TypingSession` (text, cursor, shift, page, highlight, Clear / Undo) and `TypingField`. `ui/KeyboardUi.kt` only draws;
  the bubble, the accent bar and the list of layouts are inside it, not Android popups, so they turn with the Book modes.
- The highlight is a row counted from the bottom and a place across the width, so it stays put when the keys change.
- Romaji not finished yet ("ky") is in the text, underlined, but not given to `onChange`. `settle()` closes it ("n" gives ん).
- Layout: `Settings.keyboardLayout` (null = by the language of the app; in backups). ThorApp gives it as `KeyboardSetup`.
- Bottom mode: 62 % of the screen (`KeyboardFrame.SHARE`), no digit row but on `?123`; what is typed in stays above it.
  Holding a key of the first row gives its accents first, then its digit.
- Technical fields (address, user name, token) pass `latin = true` to `Field` / `TypingField`: in Japanese they start in ABC.
- A disabled key under the d-pad gets a grey edge, not the white fill. The strip's text box is a whole number of lines high.
- `Surface.Key` is the fill of a key. The strip shows 200 letters each side of the cursor (a long description on one line is wider than
  Compose can measure). Only OK has the accent, or an edge when the accent is pale. `padShown`: the highlight and the button names hide
  while a finger types; the first d-pad press or A only shows them.
- After a touch, Android itself takes the first d-pad press to leave touch mode: it doesn't reach the app.
- Tried on an Android 13 emulator with a second screen, in the four modes; not yet on a Thor (two thumbs, haptics).

**Icons** (`ui/ThorIcons.kt`, 37 of them; no icon library, no emoji or sign as an icon):
- 24 x 24 grid, 1.9 rounded strokes; "duotone" parts filled at 28 %. Layers: `s` stroke, `d` stroke +
  light fill, `f` fill. Each `ImageVector` is built once, at first use. `ThorIconsTest` checks that
  every path stays on the grid.
- Show them with `ThorIcon(icon, description, size, tint)`. Sizes: 24 tiles, 22 bars, 20 rows, 18
  icon-only chips, 16 in text chips (no taller than the label), 12 inside the 11 sp pill.
- Tint: `Ink.Icon` at rest, `Ink.Primary` when active or focused, else the colour of the text beside it.
- `description` (English) when the icon stands alone; null next to a text that says the same.
- `Modifier.mirrored`: `Back` pointing right (keyboard). `Modifier.folded(open)`: `ChevronDown` turned
  right while closed. Never auto-mirrored: right-to-left books turn their pages, not the app's arrows.
- `Chip(icon =, trailing =)` puts one beside the label. An icon alone is a `RoundIconButton` (40 dp or more).
- `BatteryIcon(level)` (`Battery.kt`): the outline icon plus a fill drawn from the level.
- `ui/Aurora.kt`: `PadGlyph` (a drawn gamepad button) and `ControllerHints` (the help line, only while
  the gamepad is in use, from its first button). In the library since L4.
- Still text: the keyboard's key signs (delete, shift, enter), the "›" in a catalog's path, the swap sign
  on spreads.

**Exceptions** (hard-coded colours that stay): the page themes (`Settings.kt` `PageTheme`), the
generated covers (`PlaceholderCover` hues), the placeholder spine `#3A3A40` in the cover flow, and translucent black scrims / shadows
over covers and pages (`#99000000` and friends).

## Milestones

1. **DONE**: dual-screen setup (gyro removed in milestone 2).
2. **Manual modes + real reading + comics/manga** (everything in "How the app works" above).
3. **Bookshelf**: a visual shelf showing each book as a spine. Spines are generated from the
   cover (dominant colours, title and author set vertically, series number), and thickness
   scales with page count. Users drag spines to arrange them freely (order saved), or switch to
   grouping by series, author, genre, format, or recently read, each group on its own shelf
   with a label. Search. Edit metadata. Shown on the top screen with tap and d-pad/A-button
   selection; the bottom screen shows the selected book's cover and details plus
   sort/group/add controls.
4. **Animations**: tapping a spine makes the book slide out of the shelf, float toward the
   viewer (gentle bob, soft glow, a few dust particles, slight tilt — magical, like a book
   enchanted off a library shelf), turn to show its cover, then open and unfold into the reader
   layout for the current mode. Plus the realistic OpenGL page-curl animation for turning
   pages, crossing between screens in book modes.
5. **Polish**: table of contents, bookmarks, search in book, brightness slider, auto-dim after
   idle, subtle pixel shifting on static content for OLED burn-in protection.

## Build / install / launch

```
.\gradlew assembleDebug
adb install -r app\build\outputs\apk\debug\ThorReader-0.2.0-debug.apk
adb shell am start -n dev.thorreader.app/.MainActivity
```

## Implementation notes

### Build environment (set up 2026-11-23)
- Installed per-user (no admin): Temurin JDK 17 at `%LOCALAPPDATA%\Android\jdk17`, Android SDK
  at `%LOCALAPPDATA%\Android\Sdk` (platform-tools, platforms;android-34, build-tools;34.0.0).
  User env vars: `JAVA_HOME`, `ANDROID_HOME`, PATH += jdk17\bin and platform-tools (adb).
  `local.properties` also points at the SDK.
- Versions: Gradle 8.7 (wrapper), AGP 8.5.2, Kotlin 2.0.20 (+ compose compiler plugin),
  Compose BOM 2024.09.03, activity-compose 1.9.2.

### Milestone 1 findings
- On-device: gravity auto-detection unreliable -> replaced by manual modes in milestone 2.
- Book-mode rotation: BOOK (top = left) rotates content +90 deg (clockwise); BOOK REVERSED -90.

### Milestone 2 code map (`app/src/main/java/dev/thorreader/app/`)
- `ThorApp.kt` — Application singleton: settings, Room DB, importer, the open `ReaderSession`,
  menu/toast state, screen metrics, mode switching, **all hardware-button handling**
  (`handleKey`: Select cycles modes, Start opens menu, d-pad mapped to physical directions per
  mode, L/R shoulders = page to the left/right, Page Up/Down).
- `RightStick.kt` sends d-pad presses and releases to the active reader window. Check Z and RZ on the Thor.
- `ui/ReaderPinch.kt` takes two fingers before page and list gestures. `ui/Reader.kt` previews text size and applies it once on release.
- `ui/ScrollZoom.kt` and `ui/ScrollReader.kt` keep the line under the fingers and sharpen pictures on release.
  `Settings` and `BackupBook` keep the width factor per book. Zero means Whole page.
- `Settings.kt` — `Screen`, `ReadingMode` (5 modes + content rotation), `PageTheme` (colour
  matrix: white->paper, black->ink), persisted `Settings`.
- `HostActivity.kt` — shared activity base: SAF pickers (persisted permissions), back handling,
  key dispatch, `launchOnDisplay` (checks `isActivityStartAllowedOnDisplay`).
- `MainActivity.kt` — `MainActivity` hosts the top screen and manages bottom windows.
  In mode 4 it starts `BottomActivity` on display 4 in a separate task. On return the reader
  uses the existing MainActivity or starts one if the top screen was released.
  `alreadyOpen()`: started by the icon's intent over our own MainActivity in the same task, it finishes at once and the
  first one shows. Android stacks a second one when the first was started with another intent: by `BottomActivity`
  when a mode 4 book closes, or by `adb shell am start -n` (seen on Android 13; its installer's "Open" and the
  sign-in return didn't do it there). Not `launchMode`: `singleTask` would close a file picker left open over the app.
- `BottomScreenPresentation.kt` — bottom screen in modes 1/2 and the mode-4 fallback.
- (`OrientationSensor.kt` deleted in step 20: no sensors are used.)
- `data/Database.kt` — Room `Book` entity (metadata, cover path, rtl, position) + DAO.
- `io/Files.kt` — `SafFile` (reads user files in place via fd), MuPDF/junrar stream adapters,
  `NaturalOrder`. `io/ImageArchives.kt` — CBZ random access; CBR/CB7 scan (import) and unpack
  to `cacheDir/comics/book<id>` on open (keeps 3).
- `importer/` — `BookFormat`, `TextToHtml` (TXT -> HTML for MuPDF), metadata parsers (EPUB OPF
  incl. calibre:series/belongs-to-collection, FB2, ComicInfo.xml, filename fallback), `Importer`
  (files or folder tree scan, covers saved to `filesDir/covers`).
- `engine/Layout.kt` — `LayoutConfig` (slot sizes per mode/direction), units/views,
  `paginateFixed` (spread split/whole), anchors (position independent of layout).
- `engine/PageTrim.kt` (empty borders), `engine/PageColors.kt` (contrast, warm filter) — pure, unit-tested
- `engine/Engines.kt` — `MuPdfFixedEngine` (PDF/XPS), `ImageArchiveEngine` (comics),
  `ReflowEngine` (EPUB/MOBI/FB2/TXT): MuPDF lays each chapter out on a 40000pt-tall page; we cut
  it into screen pages between lines/images (structured text), so each page can have a different
  height (top 1920 vs bottom 1240 in book modes). User CSS removes page margins and caps image
  height at one page.
- `engine/ReaderSession.kt` — engine on its own thread, re-paginates when mode/direction/font/
  margins change (keeps position), 200 MB bitmap LRU, prefetch current, +1, -1, +2, -2, +3.
- `ui/` — `PhysicalScreen` (what each screen shows per mode, rotation), `Reader` (page slots:
  one gesture handler for tap halves, press-and-hold menu ring, swipe, overflow scroll,
  double-tap/pinch zoom for fixed pages), `ReaderMenu`, `Library` (incl. manga toggle),
  `Common` (RotatedBox, mode icons, mode toast, `Chip` / `IconChip`), `ThorIcons` (the icon set,
  `ThorIcon`), `Aurora` (shared Aurora components: `PadGlyph`, `ControllerHints`), `Ambient` (the
  current book's colours, the moving background; its maths in `AmbientMotion`), `GlassPanel`, `PaletteCache` (covers' palettes, from `engine/CoverPalette.kt`),
  `CardModel` / `LiveCard` (the bottom screen's book card and Inspect's details), `OnlineModel` / `OnlineShelf` /
  `OnlineCard` (the catalogs' items and their card), `NextModel` / `NextRow` (what comes after the card's book), `CatalogBrowser`, `DownloadsPanel`.
- `opds/ServerUpdate.kt` reads book info from catalogs. `opds/ServerSend.kt` and `engine/CalibreEdit.kt` send edits back to Calibre.
  The library uses `ui/ServerModel.kt` and `ui/ServerUi.kt` for updates, `ui/SendModel.kt` and `ui/SendUi.kt` for sending.
  `backup/DownloadRows.kt` keeps the link to the catalog. See "Book info from the servers".
- `update/` — updates of the app itself (see "Updates from the app").
- `journal/` — reading journal (`files/journal.json`, day -> book; `ui/JournalUi.kt`). No timer: time is
  counted between touches / buttons while a book is open (more than 5 minutes of silence counts
  nothing); pages when the saved place moves forward 1-2 views after 2 s. Backups carry it and a
  restore merges both, keeping the larger value.
  `JournalStats.kt` (pure, `JournalStatsTest`): what the tab shows, all from those days, nothing more is saved. `read` (a day
  of reading: 1 min, a page or a finished book), `heat`, `Streak`, `MonthGrid`, `YearReview`. Days are epoch days (local dates), so
  changes of clocks don't matter; `until(today)` leaves out days after today and damaged ones (`LocalDate` would throw).
  Listening is reading time, screens on or off: `Listener.count` (every 10 s while it plays) -> `ThorApp.heard` -> the same clock.
  With the screens off, a pause stops the clock. A book that was only opened (`JournalEntry.read`) has no line in its day.
  In the calendar the focus alone chooses a day, and brings the line over the grid into view (`BringIntoViewRequester`). The first day of the
  week is the console's; the texts are in English.
- `engine/LinePaginator.kt` — pure page breaking from line/image boxes (unit-tested).
- `io/ImageHeader.kt` — image sizes from file headers.
- Unit tests: `app/src/test/.../LayoutTest.kt` (screen placement per mode/direction, spread
  splitting, position across modes, natural sort, filename parsing). Run `.\gradlew testDebugUnitTest`.

### Milestone 2 bug-fix round 1 (after first Thor test, 2026-11-23)
Causes confirmed in code before fixing:
1. **Lines cut mid-line**: line boxes (full font ascent+descent) overlap slightly; the old
   slicer merged any boxes overlapping >1pt, so whole paragraphs became one block, and blocks
   longer than the page got a forced cut at an exact height. Fix: `engine/LinePaginator.kt`
   keeps every line its own row (only boxes overlapping >50% - side-by-side image/text, table
   cells - are grouped), pages are built from whole rows, cuts fall between lines, and a row
   taller than a page OVERFLOWS (scrolls) instead of being cut. MuPDF's own pagination wasn't
   usable because book modes need alternating page heights (1920/1240) in one flow.
2. **Overflow safety net**: `Rendered.overflow`; reflow overflow pages render at full height,
   fixed pages much taller than their area (> 1.6x the area's aspect) fill the width. UI scrolls
   them independently (`ui/Reader.kt` PageSlot, `OverflowHints`). Logged as `OVERFLOW`.
3. **ChildCancelledException error screen**: `ReaderSession` caught `CancellationException` as a
   failure. Now rethrown everywhere; errors only shown if no page exists yet; font/margin
   changes debounced 400 ms; layout work is per-chapter tasks that stop when cancelled.
4. **Slow opening**: per-chapter progressive layout (anchor chapter first, then outward; views
   re-published every ~0.6 s, rendered pages reused via stable keys = layoutId + unit), disk
   cache `filesDir/layouts/b<id>-<size>-<hash>.bin` keyed by text layout (width, font, image cap,
   LAYOUT_VERSION). Mode switches with the same page width (1 <-> 2) only re-slice (ms).
   **Each chapter now starts on a new view** (so chapters are independent; in book modes a
   chapter may end with a blank page). Comics: `io/ImageHeader.kt` reads JPEG/PNG/GIF/BMP/WebP
   sizes from headers; page sizes cached in `filesDir/pagesizes/`.
5. **Mode 4 -> 3 closed the book**: no mode-switch code path closes a book; the only callers are
   Back, "Close book", opening another book, removing it, and the error screen. So a Back event
   reached the app during the screen handover (exact Thor trigger unknown). Fix: `closeBook(reason)`
   is now the only way to close and logs its reason; Back is ignored for 2 s after a mode change
   and while an activity is finishing (logged as "Back ... ignored").
6. **Wrong screen sizes in mode 4**: `getRealMetrics()` on Android 12+ reports the calling
   context's window area. Now uses `Display.getMode().physicalWidth/Height` looked up by display
   id, density via `createDisplayContext`.
7. **Manga not detected without ComicInfo**: series-wide direction (`series_direction` table,
   Room DB v2 with migration 1->2), applied on import; library toggle.
8/9. Press-and-hold menu with filling ring + hold-time setting; big top buttons in menu.

### Milestone 2 round 2 (step 6, 2026-11-24)
- **Bug 4, "Unpacking comic" never cleared** — cause confirmed in code: engine-thread progress was
  posted with a plain `Handler`, while the "clear" ran in a coroutine resumed by
  `Dispatchers.Main`, which uses *asynchronous* messages that Android may run ahead of queued
  normal posts; late "Unpacking… N%" posts then landed after the clear. Fix: every status change
  in `ReaderSession` bumps a token and progress posts only apply while their token is current;
  every phase ends in `finally { showStatus(null) }` (finished, failed, cancelled, book closed).
  Same audit fixed: a cancelled layout leaving "Laying out N%" behind, and the importer's
  5-second auto-clear wiping a newer import's status (`Importer.finalStatus`, `guarded`).
- Per-book mode: `Book.mode` column (Room DB v3, migration 2->3), `Settings.lastBookMode`,
  `ThorApp.setMode` saves to the open book, `openBook` switches to the book's mode, `closeBook`
  always returns to Mode 3 (`returnToLibrary`), `Settings.mode` is not persisted (starts at 3).
- Running header/page number: `LayoutConfig.headerPx` (30 dp band top and bottom, part of the
  layout id), `Pagination.pageNumber` (whole-book numbering once complete), `ChapterTitle.format`,
  `PageOverlays` in `ui/Reader.kt`. Setting `Settings.showHeader`.
- Edge feedback: `ReaderSession.step/atEdge/sideBlocked`, `edgePulse` / `edgePull`, `EdgeShadow`
  composable (quadratic curve + gradient), `ThorApp.tick()` (VIBRATE permission).
- House style: `ui/Style.kt` (`HouseStyle`, `HouseBadge`, `HouseProgressBadge`, `BookCover` with
  generated placeholder; since Aurora L0 also the tokens `AuroraArgb`, `Ink`, `Surface`, `Switch`,
  `ChipColors`, `Glass`, `Radius`, `Space`, `TypeScale`, `Motion`, and the focus look
  `auroraFocus` / `focusIndication` / `FocusRing` / `FocusBands`, used by `focusClick`; see
  "Visual style"). `Common.Chip(label, selected, primary)`: chosen = monochrome, primary = accent. Library popup: `ui/Library.kt` (`BookPopup`, `BesideAnchor`,
  focusable `PopupItem` rows for d-pad + A).
- Tests: `HeaderTest` (chapter header formats, header band, page numbers).

### Milestone 2 round 3 (step 8, 2026-11-24)
- Books' header/page number moved from Compose pills into the rendered page:
  `ReflowEngine.render` -> `drawPlain` (MuPDF `Text` + `fillText`, grey 0.45 before the theme
  colour matrix). Body font = most-used font on the first page with ≥ 100 characters
  (`ensureBodyFont`); falls back to built-in Times-Roman if the (often subsetted) font lacks a
  glyph. Header band: `headerBandPx` = 1.8 × header text size, min 20 dp.
- `SliceUnit.header` (first unit of each view only) vs `SliceUnit.label` (chapter name, menu).
  Page number passed to `BookEngine.render(pageNumber)` and part of the render cache key.
- `engine/RunningHeader.kt` (pure rules, unit-tested), `engine/EpubSections.kt` (spine paths,
  `HtmlHeading.find` = first h1-h3 with ≤ 400 visible characters before it; "Chapter 3" + a
  following sub-heading are joined). TOC entry positions (#fragments) resolved after each
  chapter's layout and stored in the layout cache (LAYOUT_VERSION 3).
- Reflow code moved to `engine/ReflowEngine.kt`. "End" label removed.
- Tests: HeaderTest now covers the Dune case (part-only TOC -> numbered), deepest TOC entry,
  section headings, no-TOC numbering, HTML heading extraction.

### Known limitations / to verify on device
- Mode 4 relies on Android allowing our activity on display 4. If refused, logcat says
  "using fallback" and the top screen stays black instead of being released.
- Night theme is a colour transform, so pictures inside EPUBs appear inverted in Night.
- CBR: RAR4 and RAR5 (junrar 8.1.2). A password-protected archive is not imported and says why; encrypted/DRM books show an error.
- First open of a reflowable book still lays out the whole book once in the background (page
  count shows "still laying out" until done); afterwards it comes from the disk cache. Whether
  MuPDF really lays out EPUB chapters lazily is to be confirmed from the "Layout ... ms" and
  "First page ready ... ms" log lines.
- Tests: `.\gradlew testDebugUnitTest` (LayoutTest + PaginationTest: no line ever cut with
  equal/unequal heights, overflow, side-by-side rows, image headers).
- Hardware key codes assumed: Select = BUTTON_SELECT, Start = BUTTON_START, shoulders L1/R1/L2/R2.
  Every key press is logged (`adb logcat -s ThorReader`) to check the Thor's real codes.

### v0.2.0 code map (step 11)
- `convert/` (new): `Epub.kt` (`ConvBook`, `EpubWriter` -> EPUB 2 with NCX TOC, `HeadingSplitter`
  splits generated HTML into chapters at h1/h2), `Mobi.kt` (`MobiFile`: PDB records, PalmDOC and
  HUFF/CDIC decompression, trailing entries, EXTH, DRM flag, INDX/TAGX/CNCX index reading, KF8
  skeleton+fragment reassembly, FDST flows -> CSS, kindle:embed pictures, NCX chapter names;
  MOBI 6 fallback with recindex pictures), `OfficeDocs.kt` (`DocxConverter`, `OdtConverter`),
  `Rtf.kt` (`RtfConverter`), `BookSource.kt` (native-vs-converter decision, converted EPUB cache
  `filesDir/converted/<sha1(uri)>-<size>.epub`, `siblingFiles` -> MuPDF `TreeArchive`,
  `MarkdownToHtml` via commonmark-java).
- `io/ImageArchives.kt`: `TarImageArchive` (CBT), `SingleImageArchive`, `SafFolderImageArchive`; `readRar` + `LockedArchiveException` (locked CBR, `LockedRarTest`).
- `importer/Importer.kt`: folder scan groups pictures per folder (`BookFormat.IMAGES`), DRM books
  are not added (status "This book is DRM-protected, so it can't be added").
- `engine/Layout.kt`: `LayoutConfig.slotFontPt`, `slotScale`, `textWidthPt`, `textHeightPt`;
  `SliceUnit.scale`. `ReflowEngine` renders each slice at `pxPerPt * scale`, centred column.
- `engine/ReaderSession.kt`: `checkCompleted` (turns/jumps only, incl. trying to go past the end),
  `rememberPageCount` -> `Book.layoutPages`. DRM error shown as is.
- `Settings.kt`: `fontPtBottom`, `sameFont`, `fontFor(screen)`, `applyBookText`; `Shelf`,
  `LibraryView`, `SortOrder` (+ prefs); `TutorialStep` + `tutorialDone` bitmask.
- `ThorApp.kt`: per-book text (`applyBookText`/`saveBookText`), `setCompleted`, tutorial
  (`tutorialShows`, `tutorialDone`, `tutorialTapped`, `restartTutorial`), `libraryBack` (Back/B
  in the library), Start + Menu keys open the reader menu (logged "Start/Menu key ...").
- `ui/Library.kt` (rewritten top), `ui/LibraryLogic.kt` (sorting, categories, author splitting,
  types, row line; unit-tested), `ui/Style.kt` (`focusClick` = d-pad/A clickable,
  `TutorialBadge`, `tutorialTapCatcher`), `ui/ReaderMenu.kt` (text size rows, Show tutorial again).
- Room DB v4 (`MIGRATION_3_4`). Tests: `V020Test` (per-screen sizes incl. no line lost/repeated/
  cut for 9/10, 14/8, 6/24 pt; PalmDOC, trailing entries, a hand-made MOBI, DRM flag, RTF,
  EPUB writer, library logic).
- Not verifiable on the PC (no device attached while building): which formats MuPDF opens
  natively (see the "MuPDF native support" log line), KF8 files from the wild, AVIF decoding.

### Bookmark code map (step 12)
(The storage and the session functions changed in 0.3.1-plus.21: see "Marks".)
- `engine/Layout.kt`: `bookmarkAnchorOf`, `unitHolds`, `leftUnitIndex` (unit-tested in `BookmarkTest`).
- `engine/ReaderSession.kt`: `bookmark`, `bookmarkHere`, `bookmarkPage`, `setBookmark(unitIndex)`,
  `setBookmarkOnLaterPage`, `clearBookmark`, `goToBookmark` (all logged with a reason);
  `saveCurrentPage` -> `Book.lastPage`.
- `ThorApp.kt`: `onHostStart/onHostStop` (called from `HostActivity`, so MainActivity and
  BottomActivity), screen on/off receiver, `onLeave`/`onReturn` (logged "Leaving: ..." / "Back: ...").
  `menuBack` + d-pad pass-through while the menu is open.
- `ui/Bookmark.kt`: `BookmarkRibbon` (AnimatedVisibility slide), `inRibbonZone`, `ColorSwatch`,
  `BookmarkColorPicker`, `HueSlider`. `ui/Reader.kt`: ribbon swipe handled first in the page
  gesture. `ui/ReaderMenu.kt`: `BookmarkControls`. `LibraryLogic.detailLine` -> `PageLine`.

### Metadata fixes and online lookup (step 13, still v0.2.0)

Causes of the reported problems (checked in code):
- Spider-Man missing from Type/Series: it was completed, and the Library list (which the views
  use) excluded completed books. Fixed by the step-12 follow-up (Library shows every book); the
  views therefore include completed books with their star. Series with one book were already
  listed; now confirmed by a test.
- Blue Period under Comics: no ComicInfo.xml, so nothing said "manga". Now: online lookup.
- "Unknown" authors: comics without ComicInfo.xml have no author in the file. Now: online lookup.
- Harry Potter's genre = a description: the PDF "Subject" field was used as a genre.

Rules:
- **Type** (exactly one): Manga if right-to-left, ComicInfo Manga=Yes/YesAndRightToLeft, or the
  online lookup says manga (AniList format MANGA/ONE_SHOT or country JP/KR/CN); Comics = other
  comic archives (CBZ/CBR/CB7/CBT/IMAGE/IMAGES); Books = everything else. A hand-set type wins
  (`Book.typeOverride`).
- Online manga from Japan switches on right-to-left (automatic flag `mangaRtl`, for the book and
  its series) unless a direction was set (`rtlOverride` stays untouched). Korean/Chinese: LTR.
- **Genres**: short tags only (max 3 words, no sentence punctuation), normalised to a canonical
  list by keyword (`metadata/Genres.kt`: "Fiction / Fantasy / General" -> Fantasy). Long text
  goes to `Book.description` (shown in Edit info and the reader menu). Several genres allowed.
- **Series view**: every series, one-book series too, volumes/issues sorted by number.
- **Filename parsing**: "Series v01 (2020) (Digital) (group)", "Series 001", "Series v1 001",
  "Series Vol. 3", "Series #12"; bracketed tags stripped; year kept; volume + issue.

Online lookup (`metadata/`), metadata only, never book content, never touches the files:
- Background queue after import, "Refresh info" in the library popup, setting "Look up book info
  online" (default on). One worker; per-host minimum interval (AniList 2.5 s, ComicVine 1.5 s,
  Open Library 1 s), 429/5xx back-off (Retry-After or doubling, max 10 min), responses cached on
  disk for 30 days (`cacheDir/lookup`), offline -> state "retry", retried when the network
  returns and at the next start.
- Sources: comics/manga with a ComicInfo series + writer use that (no lookup needed for those
  fields); otherwise AniList (manga; also tried for unflagged comic archives, but those need a
  stricter score); ComicVine (comics, only with the user's key: volume search -> issue -> issue
  details for writer, artist, story arc; publisher; description); Open Library (books: ISBN from
  the EPUB, else title + author; authors, subjects -> genres, first publish year, description).
- Matching: score = title similarity (+ volume/issue, year, publisher, author). Applied at
  >= 0.75 (0.9 for AniList on comics not flagged as manga); otherwise "Needs review".
- Hand-edited fields (`Book.editedFields`) are never overwritten. Logged per lookup: source,
  query, best match, score, applied or not. API keys never logged.
- ComicVine key: Settings screen (gear in the library), stored encrypted with an Android Keystore
  AES key; "Get a free key" (opens comicvine.gamespot.com/api), "Test key". One-time house-style
  hint when a comic is imported without a key.
- Edit info (library popup): title, authors, series, number, type, genres, description;
  "Search online" shows the top 5 candidates (cover, title, year, author) - picking one fills
  the form, Save stores it as hand-edited. "Needs review" chip in the library views.
- First launch after this update (`meta_version` < 2): every book's file metadata is re-read
  with the new rules, then all books are looked up online.
- Room DB v6 (`MIGRATION_5_6`): description, isManga, country, publisher, year, isbn,
  storyArc, typeOverride, editedFields, lookupState, needsReview, lookupAt.

### Library layout polish (step 14, still v0.2.0)
- **Row**: line 1 title (+ gold star), line 2 author (grey #B8B8B8, SemiBold, 15 sp - between
  the 17 sp title and the 13 sp third line), line 3 "277 / 1794 Pages · Published: 1965 · EPUB"
  (current page in the bookmark colour; completed "1794 / 1794 Pages" in green; "Not started /
  1794 Pages · ..."). No "Published" part when the year is unknown. The library background is
  always dark (page themes only affect reading), so contrast is checked against #1A1A1A.
- **Published year** (`Book.year`): the first published / release year. The online first-published
  year (Open Library first_publish_year, AniList start year, ComicVine cover year) replaces
  the year from the file (ComicInfo Year, EPUB dc:date, PDF creation date), unless edited in
  Edit info ("Published" field, edited-field "year"). `meta_version` 3 re-scans once more so
  existing books get their year (lookups come from the 30-day cache).
- **Sort row** below the view chips: Recently read · Recently added · Title · Author · Progress ·
  Published (+ "Completed" date in the Completed shelf). Active one shows ↑/↓; tapping it again
  flips the direction; another option starts with its default (newest first for dates, A→Z for
  text, highest first for progress). Remembered per shelf (`sort_*`, `sort_*_asc`). Applies to
  the All list, category lists (Title/Author sort by name; others order categories by their
  best book) and inside categories (inside a series, "Title" means volume/issue order).
  Books never opened / without a year always go last.
- **Empty library**: only "Add your books to get started" and two big buttons (Add files / Add
  folder) in the centre; the "Add your books here" badge points at them.
- **Top bar with books**: centre = "Library | Completed" switch with counts + round search
  button that expands into a search field in place (× clears and closes); right = round "+"
  (popup: Add files / Add folder) and round gear (Settings: online lookup, ComicVine key, Show
  tutorial again); left = small status badges (importing, looking up). Old Add/⚙/sort chips removed.

### Select button (after step 14, still v0.2.0)
- The Select button no longer changes the mode by default. Reader menu, under the mode
  buttons: "Select button changes mode" On/Off (`Settings.selectCyclesMode`, pref
  `select_cycles_mode`, default off). When off, ThorApp.handleKey leaves Select alone.
  README no longer mentions Select. (Older notes above that say "Select cycles modes" describe
  the earlier default.)

### Library declutter (step 16, still v0.2.0)
- ONE row under "Library | Completed" + search, in the exact style of the step-14 sort row
  (same chip size, font, weight, colours, spacing, radius, highlight, ↑/↓):
  Recently read · Recently added · Progress · Title · Author · Series · Genre · Type
  [· Needs review (N) at the end, only when N > 0]. The separate view-chip row is gone, and so
  is the row's old "Sort" label (the row now also groups). Scrolls sideways (LazyRow) and keeps
  the active chip in view; d-pad navigable.
- Flat chips sort the whole list; tapping the active one flips ↑/↓ (defaults: newest first,
  highest progress first, A→Z). Grouped chips show names with counts ("Frank Herbert · 1");
  tapping the active one flips the names A→Z / Z→A (Type: Books, Manga, Comics / reversed).
  Inside a group, books follow the last flat sort chosen; inside a series always volume order.
- "Published" and "Completed date" are no longer sort options (the year still shows on rows).
- One row state for both shelves, remembered: `lib_chip`, `flat_sort`, `flat_asc`, `group_asc`
  (default Recently read, newest first). Replaces `lib_view` and the per-shelf `sort_*` prefs.

### Swap pages between screens (step 17, still v0.2.0)
- Fixed-layout books (comics, manga, PDF/XPS, picture folders) in book modes 1/2 only: show the
  small (bottom) screen's page on the big (top) screen and vice versa. View-only: position,
  page numbers and bookmarks are untouched (`ReaderSession.swappedView` = the view index that is
  swapped; any page turn, re-layout or mode change ends it).
- Triggers: swipe UP (in reading orientation) on the small screen's page -> swap; swipe up on
  the big screen while swapped -> back. Only when not zoomed and the page isn't a scrolling
  (overflow) page; the ribbon swipe is checked first; dragging cancels the hold ring; mostly
  vertical (|dy| > 1.2 |dx|, > 60 dp). Thor Y button (KEYCODE_BUTTON_Y, logged) toggles.
  Menu toggle "Swipe up to swap screens (comics)" (`Settings.swipeSwap`, default on).
- Not allowed for split double-page spreads ("Spread can't be swapped" pill) or when one side
  is blank. Right-to-left books work the same (it swaps screens, not reading order).
- Animation: each screen's page slides out toward the hinge while the other slides in from it
  (300 ms, FastOutSlowIn), so they appear to pass each other across the hinge; each page is
  rendered for its new screen's size. House pill "Page 7 ⇄" on the big screen, fades after 1.5 s.

### Shoulder buttons for manga (step 18, still v0.2.0)
- Before: L1/L2 = page on the physical left, R1/R2 = page on the physical right, so in
  right-to-left books R1 went BACK. LTR books: R1 = next page and L1 = previous in all four modes
  (unchanged; every press is now logged so this can be checked on the Thor).
- Reader menu toggle "Swap L1/R1 for manga" (only for right-to-left books), default ON, saved
  per series (pref string set `shoulder_swap_off` of series keys / "book:<id>" for books without
  a series - only the OFF choices are stored). When ON (RTL books): Mode 1 R1 = next, L1 =
  previous; Mode 2 L1 = next, R1 = previous; Modes 3/4 R1 = next, L1 = previous. When OFF: the
  physical direction as before. L2/R2 behave like L1/R1. Only the shoulders change (d-pad, taps,
  swipes still follow the screen); holding a shoulder repeats the same action.
- Pure mapping in `ShoulderButtons.kt` (unit-tested). Log line per press:
  "Shoulder R1 (code 103): mode 1, right-to-left, swap ON -> next page".
- Addition: in Mode 1 (Book), fixed-layout books only, d-pad RIGHT toggles the swap instead of
  turning the page (Y still toggles too). Mode 2 keeps d-pad right as a page turn (Y swaps).
  Other modes and reflowable books unchanged. Logged: "D-pad RIGHT (code 22): mode 1,
  fixed-layout -> swap screens" / "... -> page turn (...)". Menu label follows the mode:
  "Swap screens: swipe up or d-pad right" (Mode 1), "Swap screens: swipe up or Y" (Mode 2);
  the On/Off switch is for the swipe only, the buttons always work.

### Library list management (step 19, still v0.2.0)
- **Hide entries** (Author, Series, Genre lists; never Type): stored per list in prefs string sets
  `hidden_authors` / `hidden_series` / `hidden_genres` (display names, matched ignoring case and
  spaces). Only that grouped list drops the name; books stay everywhere else. Ways to ask:
  swipe left on the right half of a row (row slides to reveal an eye-with-a-line icon + "Hide?"
  pill; swipe back / tap elsewhere cancels), hold a row ~0.5 s (long press), or X on a focused
  row (A confirms, B cancels; key code logged). Confirm -> the row collapses, then a "Hidden ·
  Undo" pill for 4 s.
- **Settings**: collapsible "Hidden items (N)" (collapsed by default) grouped Authors / Series /
  Genres, each with "Unhide"; "Unhide all" asks to confirm.
- **Add author / Add series** (those two lists only): faint "+ Add author/series" line at the end
  of the list, or tap the empty space below it. Overlay flow: 1) pick books (search, multi-select),
  2) per picked book that already has one: series "Move '<book>' from series 'X' to the new
  series?" Move / Cancel; author "'<book>' is by 'X'. Move it to the new author, or add the new
  author alongside?" Move / Add / Cancel (Cancel leaves that book out), 3) type the name
  (suggestions from existing names), for series also a number per book (pre-filled). A name
  matching an existing one (ignoring case) merges into it, and the result says so. Saved as
  hand edits ("authors" / "series" / "number" in `editedFields`), so lookups never undo them.
  Several authors are joined with " & ". Genre: hide only. Type: nothing.
- Pure rules in `LibraryLogic` (`categories(... hidden)`, `matchExisting`, `withAuthor`,
  `withSeries`), unit-tested in `ListManageTest`.

### Hardening pass (step 20, still v0.2.0) - no new features
Found in the audit (code-confirmed) and the fixes:
1. "Laying out 100%" stays for seconds: after the last chapter, the whole book's page list is
   rebuilt (buildViews over every chapter, re-running running-header choice per page), then
   published; only then is the badge cleared. And during layout the full list was rebuilt every
   0.6 s (quadratic work). Fix: per-chapter view cache (each chapter's pages built once per
   slicing config), TOC entries prepared once per layout, progress = laid-out chapters only and
   the badge clears the moment the final pages are published; the disk-cache save runs after,
   silently. Badge moved to the top-left of each page screen (tiny, in the corner margin; moved
   right of a bookmark ribbon). Comic unpack: pruning old unpacked comics moved off the
   critical path.
2. Power: "Looking up book info…" / progress badges had an endless spinner (continuous redraw)
   -> static icon. FLAG_KEEP_SCREEN_ON was always on -> only while reading, and released 10
   minutes after the last touch/button. Menu clock: once a minute, on the minute, only while
   the menu shows. Windows ask for 60 Hz (preferredRefreshRate / preferredDisplayModeId)
   instead of 120 Hz. Old gyro code deleted. Shared background executor: 2 threads, background
   priority, for import / lookups / re-scan; a pause gate stops background work while pages are
   being turned (1.5 s), the app is in the background or the screen is off; background chapter
   layout waits on the same gate and runs at background priority on the engine thread.
   Prefetch current ±2 views (was +3), render cache 120 MB (was 200 MB).
3. Disk: one cache budget (setting, default 500 MB) over unpacked comics, lookup cache,
   layouts, page sizes and converted EPUBs (re-created when needed; covers never counted),
   least-recently-used first; "Clear cache" in Settings.
4. Security: CBR/CB7 unpack sanitises the extension used in file names (path traversal) and
   caps entries (10 000), per-file (256 MB) and total (4 GB) size; every in-memory archive
   read is capped (comic pages 128 MB, XML / metadata 8 MB) against decompression bombs; XML
   is parsed with DOCTYPE/entities stripped and DOCDECL off (no XXE); network = HTTPS only
   (network security config, no cleartext), response size caps (JSON 4 MB, images 10 MB);
   allowBackup=false + data extraction rules exclude everything (the key never leaves the
   device); revoked file permissions give a friendly message; libraries updated (junrar 8.1.2,
   XZ 1.12, commonmark 0.33; MuPDF 1.28.5 and Commons Compress 1.28.0 already latest).
   Release builds: R8 minify + resource shrinking, and Log.v/d/i removed (warnings/errors only).
   Permissions: INTERNET, ACCESS_NETWORK_STATE (retry when back online), VIBRATE (edge tick).
5. **Biggest find**: `EpubSections.heading` cached "no heading" as null, and Kotlin's
   `getOrPut` treats a stored null as missing, so for every page of a heading-less chapter the
   whole chapter HTML was re-read from the EPUB zip and re-scanned. That was the 2-3 s before
   Dune's first page (even with the layout from the disk cache) and the long "100%".

Measured on the Thor (AYN Thor, Android 13), Dune (EPUB, Mode 1), before -> after:
| | before | after |
|---|---|---|
| Release APK | 33.1 MB | 13.8 MB |
| Cold start to library (release, am start -W) | ~195 ms | ~170 ms |
| Dune first page, layout from disk cache (debug log) | 2,890 ms (release 2,274) | 95 ms |
| Dune full layout from disk cache | 3,311 ms | 520 ms |
| Dune with NO layout cache: first page / badge gone | - / long "100%" | 363 ms / 22 ms after the last chapter |
| Memory while reading (release, TOTAL PSS) | 310 MB | 216 MB |
| Idle 60 s on a page: CPU / frames drawn | ~0.02 s / 0 | 0.00 s / 0 |
Idle CPU was already ~0 before; the fixes remove the cases that weren't idle (spinner badges,
screen kept on forever, 120 Hz). Debug log lines added: "Badge: ...", "Built pages for
chapters a..b in N ms", "Display N: asking for 60 Hz".

### Step 21 fixes (shipped as v0.2.0, versionCode 3): RTL manga, small screen blacks out on forward turns
Hypothesis (checked on the Thor below): comic pages were decoded at up to 2x the screen size
(inSampleSize only halves), ~12 MB per manga page, 2 per view; Step 20 cut the render cache to
120 MB, so current ±2 views (~118 MB) no longer fit. The LRU evicts the oldest entries; prefetch
renders each view's slot 0 before slot 1, and in RTL Mode 1 slot 0 is the BOTTOM screen, so the
next view's bottom page was the one thrown out -> decoded on demand -> black meanwhile.
Backward worked because the previous view was rendered more recently.
Fix:
- Comic/picture pages are scaled to exactly the size they are shown at (fit the slot), ~8 MB
  max per page: ±2 views fit easily in the same 120 MB cache.
- Prefetch by VIEW with the display's own slot mapping (`screenPages` used by the UI,
  `prefetchRequests` / `prefetchOrder` by the prefetch, all in Layout.kt, tested in
  PrefetchTest): current, next, previous, then ±2. Normal priority: it shares the one render
  thread with the page being waited for; it stays bounded by the cache and the ±2 views.
- A page turn also ends a screen swap (`show()`); the swap belongs to the view on screen.
- Checked on the Thor (debug build, Blue Period Vol. 2, right-to-left, book mode): 14 turns
  (8 forward, 3 back, 3 forward) were all "slot0 hit, slot1 hit"; both screens showed the new
  view within 1 ms of each other, 24-46 ms after the key press. Spread swap with Y on page 5:
  whole spread fitted on the big screen; Y again split it. Auto split 5 of 192 pages (ratio
  1.40 vs typical 0.70).
- Atomic turns: the screens draw `shownIndex`, not `viewIndex`. A turn commits (both screens
  switch together) only when every page of the new view is rendered; until then the old pages
  stay up, and a house "Loading…" badge appears only after 300 ms.
- Per-turn log: "Turn forward to view N (from M): slot0 hit, slot1 MISS ..." (a miss on a
  normal one-step turn is logged as a warning) and "Screen TOP/BOTTOM shows view N, X ms after
  the turn".
- Version: NOT a new version name. Kept versionName 0.2.0 and raised versionCode to 3, so anyone with
  the first 0.2.0 (versionCode 2) gets a clean update. APK ThorReader-0.2.0.apk; the v0.2.0 git tag
  is moved to this commit (tag only; main is never force-pushed).

### Step 21 addition (also v0.2.0, code 3): swapping a double-page spread, better spread detection
- Swap on a split spread (swipe up, Y, or d-pad right in Mode 1) no longer says "Spread can't
  be swapped": the big (top) screen shows the WHOLE spread fitted to it (aspect kept, black
  around, double-tap / pinch zoom work), the small screen shows the same spread dimmed with a
  house pill "⇄ Swipe up to split"; swiping up on either screen (or Y / d-pad right) splits it
  again. Same slide animation (~300 ms). Turning the page ends it. Modes 1/2, LTR and RTL.
  Code: `screenPages(... swapped)` returns FixedUnit(page, WHOLE) at each screen's own slot for
  a swapped split spread; `isSplitSpread(view)`; toggleSwap pre-renders the whole spread at
  both slot sizes first.
- Spread detection (`spreadDecision` in Layout.kt, unit-tested): Auto = width/height >= 1.2
  AND >= 1.5 x the book's typical (median) page ratio, so a single page with wide margins or
  landscape pages in a landscape book aren't split; Always = every page wider than tall
  (>= 1.05); Never = no splitting. Per-book reader-menu option "Split wide pages: Auto /
  Always / Never" (pref `split_wide`, "bookId:MODE" entries; part of LayoutConfig so changing
  it re-paginates). Every page's ratio and decision is logged once per book and mode (debug).

### Last 0.2 changes (still versionName 0.2.0, versionCode 3)
- Reader menu: battery next to the clock - "17:36 │ 84%": thin divider, `BatteryIcon`
  (fill = charge, lightning bolt while charging), percentage smaller/lighter than the time;
  warning colour below 20% when not charging. `ui/Battery.kt`: the level comes from the sticky
  ACTION_BATTERY_CHANGED intent when the menu opens, and the receiver is registered only while
  the menu is on screen (unregistered when it closes); no polling. The menu panel is the same
  dark house panel in Paper, Sepia and Night, and the clock isn't mirrored in RTL books, so the
  battery isn't either. Checked on the Thor (16%, charging over USB: bolt, normal colour).
- APK names come from Gradle (`applicationVariants` in app/build.gradle.kts): assembleRelease
  -> `ThorReader-0.2.0.apk`, assembleDebug -> `ThorReader-0.2.0-debug.apk`. No copy step.
- The GitHub release tag is `0.2` (remote tags: `0.1`, `0.2`); it is moved to the final commit
  (tag only).
- Typing on the bottom screen. Every text field (library search, Edit info, Add author/series
  name and number, Settings ComicVine key) is a `TypingField` (`ui/Typing.kt`): it never opens
  the system keyboard on the top screen. Tapping it starts a `TypingSession` (`ThorApp.typing`);
  the field shows the text live with a still caret, so the list filters as you type.
  - Approach A (system keyboard on display 4) was tried first on the Thor and fails: Android
    logs "Ignoring showSoftInput() as view=EditText ... is not served" for a window on the
    bottom screen (the IME only serves the focused top-screen app). So approach B is used.
  - Approach B: the built-in keyboard (`BottomKeyboard`, see "Keyboard" in the look notes).
    Mode 3: shown in `TypingPresentation` on the bottom screen, which exists only while typing
    and is dismissed afterwards (bottom screen free again). Modes 1/2: shown on the bottom
    screen's existing page. Mode 4 (one screen): covers the lower 62 %. Also in a book: search, notes.
  - Buttons (`ThorApp.handleTypingKey`): d-pad moves the highlight (turned in modes 1/2, book open or
    not; the library is always in mode 3 today, so only a book shows it), A types it (held: accents), Y = accent of the last letter, X = space, B = backspace (on an
    empty field: done), L1/R1 = cursor, L2 = capitals, R2 = symbols, Select = other layout, Start = OK,
    Back = done. Physical/Bluetooth keyboards type straight in (Enter = done).
  - Typing ends on Done/Start/Enter, B on an empty field, Back, a tap outside the field and the
    keyboard (touch flag, `Modifier.typingArea()`; no coordinates, so it works rotated), closing
    search, or the app going to the background. Tests: TypingTest.
- Grouped lists cut off (fixed). Measured on the Thor (uiautomator bounds): the flat list was
  252-1043 px (791 px) but the Author list only 252-647 px (395 px = half), clipping the 4th row.
  Cause: in `CategoryList` the LazyColumn had `weight(1f, fill = false)` and the invisible
  "tap empty space to add" Box under it had `weight(1f)`, so the two split the height 50/50.
  Fix: one shared list, `FillList` (`ui/FillList.kt`: LazyColumn + fillMaxSize + 24 dp bottom
  padding), used by the flat sorts, Author/Series/Genre/Type, the books inside a group,
  Completed and the Add author/series picker (which was capped at 380 dp inside a second
  scroller; its panel now takes the full height on the "Pick books" step). The empty-space tap
  is now a tap handler on the list's parent that only fires below the last row. Settings
  (with Hidden items) is a full-height scrolling panel and was never clipped. After: Author and
  Genre lists 252-1043 px (791 px, same as the flat list), last entry fully reachable, d-pad
  focus scrolls into view. Regression test: LayoutRulesTest (fails on the old code).
  Also: the series-number fields now really get the number pad.

### Step 22 (v0.3.0, versionCode 4): page-turn animations
Settings (reader menu): "Page turn" Curl / Flip / Slide / Fade / None (default Curl, global;
"This book" row = Same as all / a style, per-book override, pref `turn_style_book`), speed
Fast / Normal / Slow (220 / 350 / 600 ms, ease-in-out cubic), Settings: "Simpler animation on
low battery" (default On: below 15 % and not charging -> Fade).

Design (all code in `engine/PageTurn.kt` = pure geometry/timing, unit-tested, and
`ui/PageTurnOverlay.kt` = drawing):
- ONE shared clock: `ReaderSession.turn` (from view, to view, direction, style, duration) and
  `turnT` (0..1, a snapshot state). A single driver coroutine on the main thread's frame clock
  (Choreographer, `withFrameNanos`) advances `turnT`; both windows (MainActivity on display 0,
  Presentation on display 4) read the same value in their draw phase, so they move in the same
  frame. Nothing runs when no turn is active: the overlay is only composed while `turn != null`.
- Atomic commits stay (Step 21): an animation starts only when the target view's pages are
  already rendered (prefetch). If a turn had to wait for pages it commits WITHOUT animation
  ("Loading…" after 300 ms, as before). `shownIndex` switches at the start of the turn; the
  overlay is opaque over each page area, so the live (new) page underneath appears exactly
  when the overlay is removed - no flash.
- Each page area is a REGION. A turn is either one region (a single page / a wide spread
  turns as one sheet) or two regions on either side of a HINGE (book modes 1/2: the two
  screens; modes 3/4: the two halves of a spread, folding at the centre).
  Two regions: the sheet starts on side S (forward = the next-page side: right in LTR, left in
  RTL; backward = the other side). Region on S = SOURCE (phase 1, t 0..0.5): its old page curls
  from the outer edge to the hinge, revealing its new page. Other region = DESTINATION (phase 2,
  t 0.5..1): its new page unrolls from the hinge onto the old page. Axis at the hinge on both
  sides at t = 0.5, angle forced straight there, one easing over the whole t -> continuous
  speed across the hinge. One region: forward = old page curls off from the next-page edge
  over the new page; backward = the same played in reverse with the new page as the sheet.
- Textures: per region, the old and new page are recorded as a `Picture` (rendered bitmap +
  theme colours + bookmark ribbon + comic page-number pill; books' running header and number
  are already in the bitmap) - so they move with their page. Curl needs bitmaps: the picture is
  rasterised on the GPU into a HARDWARE bitmap (books full size = crisp; PDF/comics at half
  size); recycled when the turn ends (max 4 per screen, ~bounded). Slide/Fade/Flip draw the
  pictures directly (no bitmap at all).
- CURL = a GPU cylinder-deformation fragment shader (AGSL `RuntimeShader`, Android 13+, which
  Android's renderer compiles to OpenGL ES 3.2 on the Thor's Adreno 740). Per pixel it inverts
  the cylinder mapping: back of the folded flap (faint mirrored, lightened copy = 85 % paper
  tone; comics: plain paper tone, dark grey in Night), the bent part with a lighting gradient,
  the flat page, and the page underneath with a soft shadow at the cylinder edge and under the
  flap. Night: back and shadows stay dark. Chosen over a separate GLSurfaceView: no extra
  surface / EGL context per screen, no touch interop problems over the page, nothing alive
  when idle. Radius = 0.28 inch converted with each screen's real dpi, so the bend has the same
  physical size on both screens (the two screens have different pixel densities).
- FLIP: the sheet rotates about the hinge (Camera rotateY, slight perspective, darkening near
  90°); two regions: phase 1 0->90° on the source, phase 2 90->0° on the destination.
  SLIDE: old moves out, new moves in, soft shadow on the leading edge. FADE: crossfade.
- Input: a horizontal drag starts an interactive turn if the target view is already rendered:
  the curl corner tracks the finger (axis = perpendicular bisector of corner->finger, corrected
  for the cylinder so the corner lands under the finger), top/bottom thirds lift that corner,
  middle curls straight. Release: complete if t >= 0.35 or a fast flick (> 1000 px/s) in the
  turn direction, else spring back. Taps, d-pad, shoulders, menu ±1/±10: full animation.
  Held buttons (repeat) and one-view jumps from scrubber / go to page / chapters / bookmark: a
  fast Slide (120 ms); bigger jumps: no animation. A new turn mid-animation finishes the
  current one instantly, then starts (no queue). Edge-of-book shadow unchanged.
- Safety: the menu opening, a mode change, the app stopping / lid closing / screen off all
  finish the turn instantly (the position is already saved by goTo). Shader creation failure
  or a hardware-bitmap failure -> Slide for the session, logged. Too slow: a turn whose p95
  frame interval > 34 ms (two frames at 60 Hz) counts as slow; 3 slow curl turns in a row ->
  Slide, logged with the numbers.
- Frame rate stays at the Step 20 60 Hz hint: switching the display to 120 Hz for each turn
  costs a mode switch (a dropped frame) on each screen plus power; measured frame times decide.
- Logs: "Turn anim <style> view a->b: N frames, p50 x ms, p95 y ms" (debug) and fallbacks.
- Tests (PageTurnTest): curl projection (flat part unchanged, fold lands on the axis at height
  2r, corner tracks the finger), hinge handoff timing / continuity, RTL mirroring of sides and
  roles, completion threshold and flick.
Checked on the Thor (debug build, Mode 1):
- Dune (EPUB, Paper), turn slowed to 4-10 s with the debug-only `debug.thorreader.turnms`
  property for screenshots: at ~30 % the right page (bottom screen) lifts from its outer edge
  and folds back toward the hinge, the flap shows the faint mirrored page (its number "5"
  readable mirrored), the next page "7" underneath, soft shadows; at ~60 % the new left page
  "6" lands on the top screen from the hinge outward with the old page's last strip at the
  outer edge. Backward turns the same, mirrored. Flip: the page swings up toward the reader
  around the hinge, darkening, and lands on the other screen.
- Blue Period (CBZ manga, right-to-left), finger drag: the page follows the finger from the
  left page's outer edge; released at 51 % -> completes. Plain paper back, only as wide as the
  printed page (comic textures keep the margins transparent; first try painted the back over
  the black side bars - fixed).
- Frame times, 10 normal-speed curl turns (350 ms): animation clock frame interval p50 16.7 ms,
  p95 16.8 ms (one 33 ms frame in the very first turn); gfxinfo over both windows: 492 frames,
  render time p50 5 ms, p90 6 ms, p95 21 ms, 13 janky (2.6 %) = about one per turn: the first
  frame, which creates the GPU textures before anything moves.
- Idle after a turn: 0 frames rendered and 10 ms of CPU in 15 s (gfxinfo, /proc stat).
- Rapid input (6 presses 80 ms apart): each turn "finished early (new turn)", every page
  pre-rendered ("hit"), no crash. Menu (Start) mid-turn: "finished early (menu opened)". Screen
  off right after a turn: position saved, automatic bookmark on, removed on screen on.
- Not tested on the device: Modes 3/4 (one-screen spreads folding at the centre), the low-
  battery Fade (the Thor was charging), and the slow-device fallback (never triggered).
- Debug tool: `adb shell setprop debug.thorreader.turnms 4000` (debug builds only, read when a
  book opens) slows normal turns down for screen recordings; `setprop ... 0` turns it off.

#### Step 22 tweaks (still v0.3.0, not published yet)
- Corner curl for buttons and taps (`TurnCause.BUTTON`: d-pad, shoulders, Page Up/Down and tap
  zones): the Curl lifts the BOTTOM outer corner (setting "Button turn corner: Bottom / Top",
  pref `turn_corner_bottom`, default Bottom). The fold pivots on that corner's edge (so nothing
  lifts before t = 0), starts at ~26° (`CORNER_THETA` 0.45 rad), stays diagonal through most
  of phase 1 (tilt × (1 − (t/0.5)²)) and is exactly straight at the hinge on both screens; on
  the landing screen the same tilt mirrored (× sin(π·u)) so the leading corner touches down
  first, straight again when flat (`cornerTheta`, `cornerPivotY`, tested). Mirrored for RTL and
  backward turns by the region frame. Swipes unchanged (finger-driven); held buttons still a
  fast slide. Bug found on the Thor: the source screen curled straight because every button
  turn was treated as a "released drag" - fixed (only interactive turns use the release tilt).
- Back of the page: comics / PDF use the page's own paper colour = median colour of a 2 %
  strip along the four edges of the rendered page bitmap (near-black pixels ignored), cached per
  bitmap (WeakHashMap), near-white #F4F1EA if sampling fails; in Night dimmed to 88 %. Books keep
  the theme paper (faint mirrored text; Night dark). Shaded along the bend as before. Shadows
  softer: 0.2 (Night books 0.45).
- Checked on the Thor (Night theme, Mode 1, turns slowed to 6 s, recordings of both screens):
  Spider-Man forward with Page Down - bottom screen: the bottom outer corner peels up
  diagonally showing the next page, back in the comic's cream paper tone; top screen: the new
  page lands corner-first diagonally next to the hinge. Dune: same corner lift; the flap shows
  faint dark mirrored text, no bright flash. All turns frame interval p50 16.7 / p95 16.8 ms.

### Book open / close animation (still v0.3.0, not published yet)
Setting "Open & close animation" (Settings, default On; pref `book_anim`). Off = instant (as
before). Low battery (same rule as page turns) or a failure = a quick 250 ms fade.

Design (`engine/BookAnim.kt` = pure geometry/timing, tested; `ui/BookAnimOverlay.kt` = drawing):
- ONE virtual space for both screens: the top screen at (0,0)-(Wt,Ht), the bottom screen right
  under it, centred: (ox, Ht)-(ox+Wb, Ht+Hb), ox = (Wt-Wb)/2. The cover is positioned in that
  space; each screen draws it shifted by its own offset and clipped to itself, so a cover that
  moves (or swings) across the hinge is one continuous motion. One clock (`ThorApp.bookAnimT`,
  main-thread frame clock), read in the draw phase of both windows.
- The switch happens at t = 0 (the book starts opening / closing in parallel). What the screens
  showed before is kept as a PixelCopy snapshot of each window (library on open; the pages on
  close), so nothing pops. Snapshots and the cover bitmap are recycled when the animation ends.
- Timeline in "open state" s (open: s = t; close: s = 1 - t), 800 ms:
  0-0.15 lift (scale 1.08, soft shadow) while the library dims (to 85 % over 0-0.3); 0.15-0.5 the
  cover moves to its place (and turns ±90° in Modes 1/2 to match the sideways book); 0.5-1 the
  cover swings open around its spine (Camera 3D rotation, perspective, darker toward 90°; past
  90° the inside of the cover, fading out) while the backdrop fades to reveal the live pages
  (s 0.55-0.85).
- Where the cover goes: Mode 3: the right half of the top screen, spine on the centre line
  (RTL: left half), rotateY. Mode 4: the same on the bottom screen - the cover slides down off
  the top screen and in from the bottom screen's top edge. Modes 1/2: the top screen's page area,
  rotated like the content (+90 / -90), spine on the hinge (top screen's bottom edge); it swings
  around the hinge (rotateX) and crosses onto the bottom screen. RTL in Modes 1/2: the cover
  first moves to the bottom screen and swings up onto the top one.
- Never reveal blank pages: the open holds at s = 0.5 (cover closed in place, a static soft
  shadow, NO frames) until the first view is rendered (`ReaderSession.firstViewShown`, set by
  the prefetch when the current view's pages are all rendered, or an error); "Opening…" house
  badge after 300 ms.
- Windows stay alive while the animation needs them: Mode 4 open keeps MainActivity (top) until
  done, then finishes it as before; closing from Mode 4 keeps BottomActivity until done;
  closing from Modes 1/2 keeps the bottom Presentation until done. Then released as now.
- Tap anywhere or A / B / Back: skip to the end (open: to the hold point if pages aren't ready).
- Close: user closes only (menu "Close book", Back); the menu is closed first, then snapshots.
  The cover lands back on its row (row bounds recorded by the library; fallback: shrink/fade).
- Checked on the Thor (debug build, Night theme; debug-only props `debug.thorreader.bookms`
  = duration and `debug.thorreader.bookfreeze` = stop at a point until a tap, for screenshots):
  Mode 1 (Dune): library dims, the cover lifts out of its row (row left empty), grows and turns
  90°, swings around the hinge with its free edge toward the reader; at 80 % the inside of the
  cover lies on the bottom screen over the right page while the left page is revealed.
  Mode 2: same, turned the other way. Mode 3: cover on the right half swings around the centre
  line, revealing the spread. Mode 4: the cover leaves the top screen's bottom edge and enters
  the bottom screen's top edge in the same frame (MainActivity kept until done, then the top
  screen released as before). Blue Period (RTL, Mode 1): the cover goes to the bottom screen and
  swings up. Close in all modes: pages give way to the cover, it turns back and lands in its
  row (Mode 4: MainActivity relaunched within ~30 ms, BottomActivity kept until done).
  Real speed: every open / close 0.81 s, 46-49 frames (~58 fps), no hold needed (layouts
  cached); idle afterwards 0 frames and 0 CPU in 10 s. Recordings of all four modes made.
- Not checked on the device: the low-battery fade (charging) and the "Opening…" hold with a
  slow first page (layouts were cached). Known: the library row's page/progress line updates
  as soon as the library reappears (under the dimmed backdrop), not strictly after landing.

### Step 24: refinements (still v0.3.0, not published yet; a bookshelf tab is postponed to v0.4)
1. Theme colour: one accent token. `Accent` becomes a getter reading `Settings.accentColor`
   (pref `accent_color`, default orange 0xFFE0A050), so every use follows the setting at once;
   `OnAccent` = black or white text, whichever contrasts more with the accent (WCAG luminance).
   Picker like the bookmark one: 8 presets (orange, red, gold, green, teal, blue, purple, pink)
   + Custom hue slider + live preview (chip, toggle, button). Bookmark colour, the green
   "completed" count, the gold star and the warning colour stay fixed.
2. Settings order: Theme colour, Reading, Controls, Animations, Bookmark, Library, Hidden items,
   Book info, About. Book info is collapsed to "Book info · key saved ✓" when a ComicVine key is
   saved and tested OK (pref `comicvine_key_ok`), expanded otherwise.
3. Animations (Settings): Page turn (style + speed + button turn corner), Open & close book
   (on/off + speed 500/800/1200 ms), Screen swap (comics) (on/off + speed 180/300/500 ms; off =
   instant), Edge shadow at first/last page (on/off), Simpler animation on low battery. Speed
   = a segmented "Fast · Normal · Slow" row with the ms under the selected one.
4. Reader menu, in this order: Return / Close; cover, title, author, progress, time + battery;
   bookmark + colour; the four modes as one row of equal compact icon buttons (Book / Reversed /
   Top / Bottom); navigation (slider; −10 −1 Go to page, Chapters +1 +10); Reading (text size,
   same-size and per-screen sizes in book modes, margins, page theme); collapsible "More"
   (reading direction + Swap L1/R1 for RTL books, split wide pages, swap screens, header & page
   number, page turn style, hold-to-menu time, Select button changes mode, show tutorial again).
   Settings shared with Settings use the same composables (`ui/SettingRows.kt`): same names,
   controls and relative order.
5. Inspect book (library row's mode-button popup → "Inspect book"): the cover lifts out of its
   row and becomes a 3D book on the top screen (library hidden; a round X where the gear is).
   - Model: a box drawn with Android Canvas: each visible face is a texture mapped onto its
     projected quad with Matrix.setPolyToPoly (exact perspective for a flat face); back faces
     culled (a box is convex, so no sorting). Faces: front = cover; back = the file's own back
     cover (EPUB manifest image whose id/href/properties say "back"; comics: ComicInfo page
     Type="BackCover", or an image named like "back"), else generated (cover colours, title,
     author, description); spine = generated (cover colours, title + author vertical); top /
     bottom / fore-edge = paper tone with fine page lines. Warm studio light: per-face
     brightness from a fixed warm key light + fill, a soft floor shadow, background a warm
     radial gradient (darker in Night).
   - Size: cover proportions from the cover image; thickness = (source page count × 0.1 mm +
     1 mm covers) relative to an assumed height (180 mm books / manga, 260 mm comics), so a
     22-page comic is thin and Dune thick. Source page count = `Book.pageCount` (comics: images,
     PDF: pages, EPUB: MuPDF pages at the reference size), never the reader's layout count.
   - Input: one-finger drag = trackball rotation with inertia; pinch = zoom; double-tap = front
     view. D-pad rotates 15°, A = front view, B / X = close. Idle spin after 3 s, stops on touch
     and after 20 s. Frames only while dragging, coasting, animating or idle-spinning.
   - Bottom screen: taken over like the keyboard (Presentation, Mode 3) with title, author,
     series + number, type, genres, year, pages, progress and the full description (scrolls),
     plus "Read" (opens with the normal open animation, starting from the 3D book's front).
   - Close: the book turns to the front and shrinks back into its row; bottom screen released.
- Found on the Thor: EPUB page counts come from MuPDF's small reference page (196 × 227 pt),
  so Dune's "1794 source pages" made a brick. Books now convert: printed pages = reference
  pages / 3.4 (a paperback text block is ~3.4× the reference area) -> Dune ≈ 527 pages,
  thickness 0.30 of its height; the details say "≈ 527 printed pages". Comics / PDFs unchanged.
- Existing ComicVine keys (saved before step 24) are tested once, quietly, when Settings opens;
  if OK, Book info folds to "Book info · key saved ✓".
- Checked on the Thor: Settings in the new order (screenshots); blue theme colour applied at
  once everywhere (library switch, chips, menu, Read button), black text chosen on blue, green
  count / gold star unchanged; back to orange. Reader menu in Mode 1 fits without scrolling
  (More folded); More uses the same rows as Settings. Inspect Dune: front view, spine with
  title + author, generated back cover with the description and a barcode, page block with
  lines, warm light and floor shadow, fling coasts, double-tap = front, idle spin, X shrinks it
  back. Spider-Man: 22 pages = thin; its own back cover found (last page, same shape, edge
  density 0.077 < 0.09: the 1976 back-cover ad); d-pad 12 × 15° = back view; Read opens it with
  the open animation from the 3D book (held 400 ms on the cover while the CBR unpacked); B
  closes. Bottom screen details + Read, released on close. Pinch zoom can't be simulated with
  adb (single touch only) - not verified on the device.

### Open & close style: Hinge / Classic (still v0.3.0)
(There was no earlier "slow choreographed open" in the code to replace; this adds Hinge as a new
style next to the existing motion, now called Classic.)
- Settings → Animations → Open & close book → Style: Hinge (default) / Classic; Fast / Normal /
  Slow apply to both (Hinge 0.9 / 1.3 / 1.8 s, Classic 0.5 / 0.8 / 1.2 s). Settings only.
- Hinge (Modes 1 and 2; Modes 3 / 4 always use Classic): glide upright to the top screen's
  centre (0-22 %), turn sideways there for the mode (22-44 %, at 65 % of the final size), travel
  down growing so the spine lands on the hinge (44-78 %), and swing open from 71.2 % (80 % into
  the travel) to the end - the swing pivots on the cover's current spine edge, so travel and
  opening overlap as one motion. Reveal 77-90 %. Opening waits for the first pages at 71.2 %
  (cover closed). Closing is the exact reverse. RTL: the cover ends on the bottom screen with
  its spine on the hinge and swings up (as in Classic). Inspect → Read uses the chosen style from
  the 3D book. Skip (tap / A / B) at any point. `BookAnimMath.hingeBoxAt`, `swingDegFor`,
  `revealFor`, `spineOf`; tests in BookAnimTest.
- Checked on the Thor (frozen frames, Mode 1 and Mode 2): upright at the centre at 22 %, turned
  and travelling with the spine toward the hinge at 60 %, swinging open on the hinge at 80 %;
  Mode 2 turns the other way; closing at 30 % = cover shut, lifting off the hinge. Recordings:
  Hinge Normal / Slow and Classic Normal, open + close, Modes 1 and 2. Frame rates measured
  that evening are NOT representative: the Thor was at 1 % battery and throttling (even a page
  curl, 60 fps earlier the same day, showed p95 117 ms).

### Library grid view and the top-right pill (still v0.3.0)
(Look and layout changed by Aurora L4: see "Visual style", Library.)
- Top right: one pill (house style) with three buttons split by hairlines: view toggle | + | gear,
  each 52 x 48 dp, theme-colour highlight while pressed, d-pad left/right moves inside it. The
  toggle shows the current view and switches to the next (since Aurora L1; before, it showed the
  view you'd switch TO). Inspect
  covers it with its round X, as before. `LibraryPill` in LibraryGrid.kt.
- Grid view (`BookGrid`, shared `FillGrid` in FillList.kt): covers only, own aspect ratio, 8 dp
  rounded corners, soft shadow, placeholder cover when none; 7 columns on the top screen
  (`gridColumns`, cells >= 104 dp, gaps = the list's 8 dp token); fills the height, lazy, smooth.
  Tap / A = Inspect from that cover; hold ~0.5 s / X = the book's popup (same as the list's mode
  button). Every sort, groups (names list, then a grid inside), Completed and search results.
  Remembered (`library_grid`). Thumbnails decoded at cell size on a background thread, 16 MB
  memory cache, only for covers on screen; nothing runs while idle. Tests: GridTest.
- Checked on the Thor: list view with the pill (grid icon), grid view (7 columns, 5 covers, list
  icon in the pill), tapping a cover into Inspect (pill replaced by the X).

## v0.3 PAUSED HERE (2026-11-24)
Everything below is committed and pushed on main (last commit: "v0.3.0: library grid view and the
top-right pill"). versionName 0.3.0, versionCode 4, not published, no 0.3.0 tag. The Thor was at
1 % battery during the last tests, so nothing has been judged for smoothness yet.

Built and checked once on the Thor, still needing a proper test pass (on a charged Thor):
1. Curl tweaks (step 22): corner curl from buttons and taps (Bottom / Top corner), the sheet crossing
   the hinge in Modes 1 / 2, comic page backs in the page's own paper colour (dimmed in Night).
2. Open & close style Hinge / Classic: watch the recordings (Hinge Normal / Slow, Classic Normal,
   Modes 1 and 2), check the motion feels continuous with no stops, RTL books, skip at any point,
   Inspect -> Read, Modes 3 / 4 falling back to Classic, frame rates at full battery.
3. Step 24: theme colour (presets and any hue), Settings order, Animations section, reader menu
   declutter, Inspect book (3D spin, zoom, inertia, back cover, thickness, bottom-screen details).
4. Grid view: not yet tried on the Thor - hold a cover / X for the popup, d-pad left/right inside
   the pill, grids inside Author / Series / Genre / Type groups, Completed, search results, the
   cover lifting out of the grid into Inspect (confirm in a recording), the grey cover seen for a
   split second in Inspect of Blue Period Vol. 2 (should load), scrolling with a bigger library.
   The Thor was left in grid view.

Left before 0.3 is finished: fix whatever the test pass finds, then build the final signed
ThorReader-0.3.0.apk and publish (tag only when asked).

### v0.3.0 fixes: Inspect tap to read; the book popup always fits (main)
- Inspect: one tap ON the 3D book opens it at once (no double-tap wait), with the chosen open
  animation starting from where the front cover is right now. A tap = moved less than the
  touch slop and lifted within 300 ms; anything else is a spin as before. Double-tap reset is
  gone: reset is a small round ↺ button next to Read on the bottom screen, and Y. Buttons:
  A = Read, B = close, Y = reset, d-pad turns. Hint: "Tap the book to read · Drag to spin ·
  Pinch to zoom · Y resets the view · B closes".
- Book popup (row mode button and grid long-press): never taller than the screen (max height =
  screen minus margins); its items scroll (touch and d-pad - the focused item is scrolled into
  view); "Remove from library" (and its confirmation) is pinned below the scrolling part. The
  "Manga (right-to-left)" toggle is gone from the popup (manga detection stays automatic, the
  direction stays in the reader menu's More). Placement: beside the anchor, shifted up / kept
  inside the screen with a margin, so the last row and the last grid row open fully on screen.
- Checked on the Thor (main debug build): popup on the last list row opens left of the
  button, shifted up, fully on screen; its middle scrolls ("Mark as completed" scrolled into
  view) with "Remove from library" and its confirmation pinned; same on the last grid cover. A
  throwaway test book was added, inspected (tap on the backdrop: nothing; drag: spin; one tap
  on the book: "Read from Inspect" -> hinge open at once), closed and removed again; the
  library order and list view were left as they were. The popup background was made almost
  opaque (bright covers showed through behind the items in the grid).

### v0.3.0 fix: no low-resolution page after a turn lands (main)
- Bug: after a page turn, the new page looked pixelated for a moment, then switched to full
  quality (books and comics, book and single-screen modes). Cause: the curl drew the page being
  turned to from a texture made when the turn started - for comics / PDF at half size, sampled
  without smoothing - so the last frames before landing were blocky; the at-rest page view then
  replaced it.
- Now: the NEW (landing) page is a full-quality texture for the whole curl
  (`PageTurnMath.textureScales`: old page 0.5 for comics / PDF, new page always 1); only the old
  page, moving away, stays lighter, now with linear filtering. The turn's textures are built as
  soon as the turn is composed (`TurnRegion.prepareCurl` in `buildRegions`), never at landing;
  pre-rendered pages are handed to the GPU early (`Bitmap.prepareToDraw` in the prefetch).
- Landing (`ReaderSession.land`): the page views take over only when every screen showing the
  turn has its full-quality landing page ready (the overlay reports `landingTextureReady`) and the
  view's pages are rendered; both screens switch in one state change (same frame, step 21). If not
  ready, the final animation frame (already the full-quality page) is held, at most 1.5 s. A new
  turn during the hold still finishes it instantly. Textures are released when the overlay leaves
  (after the commit), as before (step 20).
- Pixel-exact hand-over: the page view and the turn pictures place the page with the same
  `PageTurnMath.fitRect` (whole pixels) and both use bilinear filtering.
- Log per turn: "Turn landing view N (curl): TOP full-res ready, BOTTOM full-res ready at
  animation end; committed X ms, shown Y ms after animation end" (a warning if a screen was NOT
  ready). Tests: LandingTest (116 tests in total).
- Checked on the Thor (debug build, slowed turns, screen captures every ~80 ms around landing,
  compared pixel by pixel with the page at rest): Spider-Man Mode 1 top screen and Dune Mode 1
  both screens - the last animation frames differ from the at-rest page only by shader rounding
  (max 2 of 255 in under 1 % of pixels), identical right after the commit; no low-resolution
  frame. Per-turn logs at normal speed (normal, rapid repeated and back turns): Dune with Curl,
  Flip, Slide and separate font sizes (8 / 10 pt), Chainsaw Man right-to-left - every landing
  ready on both screens, commit within 1 ms, shown on the next frame. Not covered: holding a
  physical button for the fast slide (adb can't send real key repeats) - try it by hand.
- Note: a button / tap curl now takes ~40-100 ms to show its first frame (was ~20-30 ms) because
  the full-quality textures are built up front.

### v0.3.0 fix: curl no longer switches itself off (main)
- Bug (from the fix above): after a few curl turns the app used Slide instead, for the rest of
  the session, although the setting said Curl. Cause: the "curl too slow on this device" check
  (3 curl turns in a row with frame interval p95 > 34 ms) counted the first frame of each turn,
  which now builds the full-quality textures (20-100 ms). Comics hit it within 3 turns
  (Chainsaw Man: p95 65 / 37 / 36 ms, every later frame 16.7 ms).
- Now: a button / tap turn's first `SETUP_FRAMES` (2) frame intervals are left out of the check
  (`PageTurnMath.curlTurnSlow`); really slow frames while the page moves still count. The turn
  log adds "setup A+B ms, p95 after setup X ms". Tests: 117 in total.
- Checked on the Thor (debug): Chainsaw Man, Spider-Man and Dune, normal, rapid and back turns
  after a fresh start - every turn a curl, setup 20-100 ms, p95 after setup 16.8-16.9 ms, curl
  never switched off.

### v0.3.0: efficiency, gaming and security audit (main)
Measured on the Thor (CPU time from /proc/<pid>/stat, frames from gfxinfo, game pacing from
SurfaceFlinger present times of RetroArch's layer, GPU busy from kgsl):
- At rest every screen costs nothing: library, reading, Inspect (after its 20 s idle spin, which
  runs at 60 fps / ~9 % of one core and stops by itself), collection, Settings - 0 frames drawn,
  0-0.07 % CPU. A page turn ≈ 0.12-0.17 s CPU in total (animation + rendering the next pages).
- Gaming (RetroArch + mGBA, Golden Sun): Mode 3 (reading on top, game on the bottom) and Mode 4
  (reading on the bottom, game on top). Thor Reader holds a window only on its own screen. The
  game ran 58.1-58.2 fps with the same late-frame count (12 per ~1215 frames, a sampling
  artifact) and p99 16.7 ms whether Thor Reader was stopped, idle, or turning pages (3-4 % CPU
  while turning); GPU busy 1-8 %. No measurable effect in either mode.
- Release build (R8, no debug logging, not debuggable) uses less memory: library 79 MB (debug
  117), reading 195 MB (debug 243). The Thor now runs the release build.
Changes:
- Memory: `ThorApp.onTrimMemory` - when Android asks (a game needs memory, or we're hidden) the
  page cache keeps only the most recent pages (on screen), cover thumbnails halve, catalog
  covers go. Checked: page cache 93 → 18 MB, turns still 60 fps with full-quality landing.
- Images from outside (`io/SafeImages`): sizes read first, absurd dimensions refused (image
  bombs), decoded no bigger than needed - online lookup covers / thumbnails, catalog covers,
  library thumbnails, the full cover, covers in book files at import; small library covers are
  now decoded at ≤ 400 px instead of full size (lighter, faster).
- OPDS: the DOCTYPE is stripped before parsing (Android's DOM parser may ignore the "no DTD"
  flags): no entity-expansion bombs / external entities from a catalog.
- The sync sign-in key is now stored encrypted (Android Keystore, like the ComicVine key and
  catalog passwords); an older plain copy is moved over once.
- Already in place (re-checked): only the launcher activity is exported (no intent data
  handled); permissions INTERNET, network state, vibrate only; HTTPS only, system CAs; backups /
  device transfer excluded; archive paths can't leave their folder (zip slip), read / unpack /
  entry-count caps (zip bombs), DOCTYPEs stripped from book XML (XXE); no WebView / JavaScript;
  the only web page opened is the fixed ComicVine key page; debug-only test hooks off in release.
- Burn-in re-checked on the newest screens: the manga collection in Inspect (list on top, 3D
  book below) dims then goes fully black on both screens (0 / 255).
- Tests: NetworkInputHardeningTest (entity bomb / XXE stripped, image bombs refused) - 162 total.

### v0.3.0: Read from Inspect, seamless (main; the published 0.3 was replaced with this)
- Found in the promo video: opening a book from Inspect jumped. (1) In a series' collection the
  3D book is on the bottom screen, but the open animation started from the book's thumbnail
  in the series list on the top screen. (2) One frame of the launcher showed on the bottom
  screen between Inspect letting go and the reader taking it. (3) The cover started flat and
  upright, so it snapped straight from the tilted 3D book first.
- Fixes: `readFromInspect` passes where the front cover really is - on the bottom screen it's
  moved into the animation's space of both screens (`BookAnimMath.bottomToVirtual`), and as a
  turned box of its real size (`BookAnimMath.boxFromQuad` from the front face's projected
  corners: centre, width / height between the edges' middles, tilt; `BookAnim.fromBox`; null
  when the front faces away -> upright as before). The cover now rises from the bottom screen
  across the hinge, straightening as it goes.
- Hand-over: "Read" sets `InspectState.handingOff` (Inspect draws no book; its bottom window
  draws the animation's bottom part) instead of ending Inspect at once; `openBook` ends it when
  the reader takes over, and `MainActivity.showBottom` keeps the Inspect window (since Aurora L5
  `PreviewPresentation`) until the reader's has drawn its first frame (`BottomWindow.afterFirstFrame`,
  a frame-commit callback; 300 ms at most; safety: Inspect ends after 4 s if the book never
  opens). Mode 4 dismisses Inspect when BottomActivity is launched.
- Checked on the Thor (frame by frame, both screens): Dune from its series list (bottom 3D book,
  cover turned 17 deg -> rises to the top, no flash, 77-79 frames), Spider-Man (3D book on top,
  no flash), Harry Potter opening in Mode 4. Tests: BookAnimTest (bottom -> shared space, tilted
  cover box) - 177 in total.
### v0.3.0: CrossPoint sync check (main; 0.3 re-published again with this)
- Compared ProgressSync / KoSync with CrossPoint's current firmware (crosspoint-reader,
  lib/KOReaderSync + src/sync/SyncEngine.cpp). Same: partial MD5 (offsets 0, 1024 << 2i) and
  file-name MD5 ids, MD5 password key, x-auth headers, any 2xx = OK, 204/404 = no progress,
  default server https://sync.crosspointreader.com (up; answers 401 without sign-in), percentage
  by cumulative spine bytes (Epub::calculateProgress), XPointers with full ancestry and
  "text()[n].offset" (we land on the element's start).
- Gap fixed: the X4 ("smart sync") also asks the server under the other match method's id. We
  now do too (`newer` of the two by timestamp), remember it per book ("alt_<id>"), and then
  send our position under both ids, so an X4 matching by file name and the Thor by contents
  (or the reverse) still meet.
- Not used: CrossPoint's optional "position" object (rich progress, its own server only) and
  Basic auth (needs the plain password, which we never keep).
- Not tested live (the user chose to skip: no device connected / account); 177 unit tests pass.
- A CrossPoint user's report: Thor progress reached the CrossPoint sync site, but showed
  "Untitled book", no author. The X4 sends a "metadata" object with each PUT (filename, title,
  authors as one string; series / series_index only to CrossPoint's server). We now send it too
  (`KoSync.metadata`, blanks left out), on by default; Settings -> Online -> "Send book title and
  author" (pref send_info) turns it off. README privacy table updated. Books already on the
  site get their title with the next position sent (a page turn). Test: bookInfoSentLikeCrossPoint
  (178 in total).

- The published 0.3 release (with the old build) was deleted and re-published with this build
  as 0.3 (same version 0.3.0 / versionCode 4; the tag moved to this commit).
### v0.3.0: release audit ("please optimize this") and the mode badge (main)
- Audit on the Thor (release build, 64 % battery): idle cost is 0 % CPU and 0 frames in Grid,
  List, Inspect (spin settled) and reading; Cover flow 0.05 %. Memory 79 MB (library) to 214 MB
  (reading). One page turn a second for a minute: 9.5 % of one core, temperatures flat (hottest
  sensor 46-48 C before, during and after). In the background (launcher in front): 0 %.
- Frontends and helper apps on this Thor: Cocoon, Odin launcher / dual-screen assistant / game
  assistant, Shizuku, Thor Volume Control, Thor Pathfinder, RetroArch. The app has no services,
  receivers, overlays, accessibility or storage permission; only its launcher entry is exported;
  it releases the bottom screen (Cocoon's companion screen comes back) and never takes the
  volume keys. Nothing to conflict with.
- Network: HTTPS only, system CAs only, no backups / device transfer. Two fixes from the code
  review of everything since the last audit:
  - EpubRepair: a crafted EPUB ("zip bomb") with the "-?" pattern could make the repaired copy
    grow to 4 GB. The copy is now capped at 16x the file (at least 128 MB); on failure the
    partial copy is deleted and the book is read as it is from then on.
  - BookSeries.detect: at most 25 new Wikidata title lookups per app start, 1 s apart (kind to
    Wikidata, light on network / battery for a big library; the rest on later starts).
- Burn-in protection re-checked in the new Cover flow view (debug timer 8 s): dim, black, a
  touch wakes it, then dim and black again.
- Mode badge ("Mode 1 · Book"): now in the top-left corner as the Thor is held in each mode (the
  screen content is already turned for the mode), as a nearly solid pill with a hairline (it
  sits over the first line for 1.6 s). New Settings -> General -> Screen -> "Mode badge when
  reading starts" (On by default, pref `mode_badge`). Checked on the Thor in Modes 1 and 3, and
  Off.
- Noted (long-standing, unchanged): switching modes keeps the first line on screen, so a round
  trip (Mode 1 -> 3 -> 1) can land one spread earlier.
- Release: CHANGELOG.md added (0.3 notes, also the GitHub release notes); README updated (new in
  0.3; privacy section and network table now list Wikipedia, Wikidata, sync and OPDS). Tests:
  EpubRepairTest copy cap (175 in total).
### v0.3.0: cover flow library view (main)
(Look and layout changed by Aurora L4: see "Visual style", Library.)
- A third library view: the pill's view button now steps List -> Grid -> Cover flow (its icon is
  the view it switches to; Cover flow's is three turned books). Pref `library_layout`
  (LIST / GRID / FLOW); older installs keep their view from `library_grid`.
- Cover flow (`ui/CoverFlowShelf.kt`): one row of books standing turned 34 deg (FlowGeometry),
  each showing its spine and its front cover at an angle, like books on a table. Spines are
  Inspect's (title · author in the cover's dominant colour, or the user's spine picture; cached
  in `FlowSpines`, trimmed on low memory), as thick as the book (`Book3D.thicknessRatio`, kept
  between 6 and 22 % of the height). Right-to-left manga turn the other way (spine on the
  right). Soft shadow under each book; ★ and the mode icon on the cover as in the grid.
- Tap / A = Inspect (the 3D book lifts from the angled cover and lands back there), hold / X =
  the book's popup, d-pad along the row (the focused book lifts, accent outline); a series is
  one book with a "Name · N" tab that opens its collection; inside a Series group the books
  show one by one; closing a book scrolls the row to it.
- Two things found on the way: the flat faces are wider than their slots, so they are laid out
  unbounded (Compose had squeezed them into the slot: cropped covers, gaps at the joint); slots
  are sized with the renderer's perspective (camera 8 = 576 px, checked against the drawn
  covers: Dune's 332 px cover turned 34 deg is drawn ~210 px wide). Measuring the turned layers
  doesn't work: Android reports their bounds without perspective.
- Tests: CoverFlowTest (174 in total). Checked on the Thor: the row (Recently read and Title
  sorts), tap -> Inspect (series list on top for Harry Potter; Spider-Man lifts from its slot
  and lands back), long press popup, d-pad, the pill's three icons.
### v0.3.0: EPUB conversion damage repaired (main)
- Some EPUBs come from a bad conversion that left a "?" where a break character inside a
  hyphenated word was: Dune has 1,634 ("fief-?complete", "drip-?drip-?drip"). The "?" is in the
  file itself (MuPDF draws what is there). `convert/EpubRepair`: a "?" right after a hyphen with
  a letter on both sides is dropped (real question marks never sit there).
- Checked once per file (uri + size) when an EPUB opens: a damaged book gets a repaired copy in
  files/converted (`<key>-<size>.fixed.epub`, mimetype first and stored, everything but the
  chapters copied byte for byte, the usual size limits), a clean one a `.clean` marker; later
  opens cost nothing. The user's file is never changed. The copy has its own layout cache
  (`-fixed1`); removing the book deletes both; the cache budget may trim them (re-made on open).
- Tests: EpubRepairTest (171 in total). Checked on the Thor: Dune repaired in 0.4 s (1,634
  fixes), "quasi-fief", "fief-complete", "bird-bright" correct, same reading position; the
  second open skipped the check and used the saved layout (12 ms).
### v0.3.0: book series collections (main)
(The collection's screens and `BookCollection` were replaced in Aurora L6, see "Series and collections".)
- Book series like the manga ones, for books (not manga / comics): `engine/BookSeriesList`,
  `engine/BookCollection`, `manga/BookSeries` (only with "Look up book info online").
- Series lists from Wikidata: the series name is searched (wbsearchentities), then SPARQL for
  books with "part of the series" (P179) + "series ordinal" (P1545). Rules: whole numbers only
  (no "0.5" prequels); one book per number (the one with most Wikipedia links, so a translation's
  item doesn't win); the best search match with 2+ numbered books; labels in "en,mul,en-gb"
  (Wikidata moved some English names to "mul": Harry Potter came back as "Q8337" without it).
  Cached in files/book_series a month ("nothing found": a week). Checked live: Dune 1-6, Harry
  Potter 1-7, The Expanse 1-9, Mistborn 1-7, Discworld 1-41, Hunger Games 1-5, ASOIAF 1-7.
- Series detection for books with no series metadata: the title is searched on Wikidata and the
  book's own series + number read (title must match; an author surname must match when both are
  known), saved with `setSeriesIfBlank` (never over a series the book or the user gave it).
  Only the title is sent; each title is asked once (again after a month if nothing was found).
- The collection: owned books by number (the library's number, else the title found on the list:
  "Dune (Dune Chronicles 1)" -> 1), missing ones one per row with their titles ("Dune Messiah ·
  Book 2 · not in your library"), unknown numbers as ranges; info line "Books 1–6 / In your
  library: 1 of 6 books". 2+ books of a series -> one library tile / row ("Book series").
- Inspect on a series book whose list is known: the collection on the top screen, the 3D book
  on the bottom (as for manga). A lone book with an unknown series keeps its description.
- Tests: BookSeriesTest (169 in total). Checked on the Thor: Harry Potter and the Philosopher's
  Stone detected as Harry Potter #1 (7-book list); Inspect on Dune and Harry Potter (list on
  top, 3D book below); the Blue Period manga collection unchanged.
### v0.3.0: manga series collections (main)
(The collection's screens and `MangaCollection` were replaced in Aurora L6, see "Series and collections".)
- Volumes vs chapters (`engine/MangaUnits`, from the file name, computed when needed - no DB
  change, existing books covered): "v01", "Vol. 1", "Volume 3", "第3巻" → volume; "Ch. 1 Title",
  "c047", "Chapter 47", "Vol.02 Ch.012.5", "第47話", a bare 3+-digit number → chapter. Only for
  manga (`MangaShelf.unitOf`: Manga type, or a comic file whose series is already manga in the
  library - a chapter just imported). The importer now also takes the series from these names
  when the general parser can't ("Blue Period - c047" → series Blue Period, #47).
- Chapter maps (`manga/MangaSeries`, only with "Look up book info online"; only the series name
  is sent; cached a week, three months when finished): Wikipedia's "Graphic novel list" volume
  tables (`MangaSeriesMap.fromWikitext`: "*1. …", "* 001. …", `{{Numbered list|start=N|…}}`,
  "# …" continuing, `<li value>`; chapters after the last volume = not in a volume yet; "List of
  … chapters" pages followed and merged) + AniList status (RELEASING → Ongoing, FINISHED →
  Completed with its chapter count). How many volumes (`totalVolumes`): AniList's count, else MangaUpdates'
  (`SeriesFacts`, pure: exact name only, same start year, first line "N Volumes" of its free-text status); the end shown is
  `lastVolume`, the higher of the list and the count. AniList's names also find the Wikipedia page of a French name.
  A site failing (429): what the others say is shown with what it said before (`orElse`), not kept on disk. Wikipedia refuses
  for ~12 s after ~10 requests in a row: pages are asked for together (`pages`), one more try after `Retry-After`. Cache files without `v` 2 are old. Checked on real pages: Blue Period (20 vols, v1 = 1–4,
  86–92 loose), Chainsaw Man (v1 = 1–7 … 232), Jujutsu Kaisen (… 271), Frieren, One Piece.
- The collection (`engine/MangaCollection`): chapter 1 to the end; an owned volume stands in for
  its chapters ("Vol. 1 · Ch. 1–4"), owned chapters ("Ch. 47 · in Vol. 11"), gaps ("Vol. 3–10 ·
  Ch. 9–46 · not in your library · 38 chapters"), the rest ("… · more to come" when ongoing);
  without a map: by numbers. Info line "Chapters 1–" + green "Ongoing" (· newest Ch. N) or red
  "N Completed" (amber "On hiatus").
- Library: a manga series with 2+ books is one stacked tile "Name · N" (grid) / stacked row
  (list), at its first book's place in the sort; closing a book lands on the tile. Tap → the
  collection screen: cover flow (default when volumes and chapters are mixed; middle cover large,
  neighbours turned away, gaps as empty cards; Inspect / Read / ⋯ under it) or list (⋯ = the
  book's own menu: opens in, edit info, remove).
- Inspect on a manga volume / chapter: the top screen shows the series' collection (the book on
  show highlighted, Read, ↺, ✕) and the 3D book is on the bottom screen; tapping another of the
  series' books switches the 3D book (the bottom window stays, no blink).
- Fixed on the way: AniList's top hit for "Blue Period" is "A Bitter Fruit" (it lists "Blue
  Period" as a synonym) - the online lookup (`Sources.AniList`) and the status lookup now rank a
  real-title match above a synonym match (a test chapter had been renamed "A Bitter Fruit #47").
- Tests: MangaUnitsTest, MangaSeriesMapTest, MangaCollectionTest, MangaShelfTest, MetadataTest
  (160 in total). Checked on the Thor with Blue Period v01 / v02 and a test "Blue Period -
  c047.cbz" (2 placeholder pages): tile "Blue Period · 3", cover flow, list with the gaps,
  "Chapters 1–Ongoing · newest Ch. 92", Inspect (list on top, 3D on the bottom, switching
  books), ⋯ → Remove. The test chapter and its file were removed afterwards.

### v0.3.0: OPDS catalogs; the Sync tab is now "Online" (main)
- Settings → Online: Reading progress (the sync) and Catalogs (OPDS). Saved catalogs (Open /
  Remove), one-tap free ones (Project Gutenberg, Internet Archive), "+ Add a catalog" (name,
  address, optional username / password, checked before it is saved), with hints for Calibre,
  Calibre-Web, Kavita and Komga. The library's + menu has "Get books from a catalog" (opens the
  only catalog, else Settings → Online).
- `engine/Opds`: OPDS 1 (Atom XML, javax.xml without DTDs) and OPDS 2 (JSON: navigation,
  publications, groups) → folders and books; best format EPUB > PDF > CBZ > CBR > FB2 > Kindle
  formats; buying / borrowing / samples, DRM (Adobe, LCP), audiobooks and web pages are never
  offered; rel="next" pages; search via OpenSearch {searchTerms} or OPDS 2 {?query}; lenient
  address resolving (servers send unescaped [ ] | and accents).
- `opds/Catalogs`: HTTPS only; the sign-in (HTTP Basic) only to the catalog's own host;
  redirects followed by hand (and the Internet Archive's JSON-wrapped redirects); passwords
  encrypted with an Android Keystore AES key. Downloads go to Download/Thor Reader (MediaStore,
  visible, can be copied to the X4) and through the normal importer; a reply that isn't a book
  (a JSON / HTML page, under 1 KB) is refused and deleted. "In library ✓" only while that file
  is still in the library. Covers cached in memory (12 MB).
- `ui/CatalogBrowser`: over the library; folders ›, books with cover, author, description and
  "Download EPUB/PDF…" (progress %), Load more, search; Back / B up a folder, then closes.
- Tests: OpdsTest (144 in total). Checked on the Thor: the Online tab; Internet Archive added,
  browsed (root → "eBooks Open Access & Public Domain"), a 12 MB PDF downloaded through its
  wrapped + two real redirects, imported (320 pages), "In library ✓"; an item the Archive can't
  serve gives the clear message; Back / B; + menu. Afterwards the test book, its file and the
  catalog were removed. Project Gutenberg answered HTTP 503 from this network (PC and Thor) -
  their side; Standard Ebooks needs a paid login, so it is not a free preset.
- Not possible yet: catalogs on plain http:// (e.g. Calibre at home without https) - the app is
  HTTPS-only by its network rules.

### v0.3.0: Settings in tabs; one-tap sync servers (main)
- Settings has four tabs, pinned under the title (a segmented pill like Library | Completed;
  `OverlayPanel` got a fixed `header` and resets its scroll per tab; the tab is remembered while
  the app runs): General (Theme colour, Controls, Screen, Bookmark, About), Animations (Page
  turns, Books and screens, Battery), Library (Grid, Hidden items, Book info, Storage), Sync.
  The ComicVine hint's "Settings" opens the Library tab.
- Other e-reader syncs: Kindle (Whispersync), Kobo's cloud and Apple Books have no open API
  (only reverse-engineered private services with the store password), so they are not added.
  KOReader's open sync protocol is what CrossPoint and KOReader (on Kobo, Kindle, PocketBook,
  Boox, Android) and self-hosted servers use; Sync now offers one-tap servers - CrossPoint,
  KOReader - or "Your own" address (`ProgressSync.SERVERS`).
- Checked on the Thor: every tab, the server choice.

### v0.3.0: reading progress sync with CrossPoint (Xteink X4) / KOReader (main)
- Settings → Sync: server (default https://sync.crosspointreader.com, the X4's; KOReader's is
  sync.koreader.rocks), username, password → Sign in / Create account; then "Sync reading
  progress" On/Off, "Match books by" File contents (default) / File name, last status, Sign out.
  Only the MD5 of the password is stored (the protocol's x-auth-key); HTTPS only.
- Protocol (KOReader sync, as CrossPoint and KOReader use it; researched from CrossPoint's
  lib/KOReaderSync and KOReader's kosync plugin): `Accept: application/vnd.koreader.v1+json`,
  x-auth-user / x-auth-key; GET /users/auth, POST /users/create, GET /syncs/progress/<doc>,
  PUT /syncs/progress {document, progress, percentage, device "Thor Reader", device_id}.
- Document id (`engine/KoSync.partialMd5`): KOReader's partial MD5 (1 KB samples at 0, 1024,
  4096 … 1024·4^i), or MD5 of the file name. Cached per book.
- Positions: EPUB - XPointer "/body/DocFragment[N]/body/<path>/text().0" to the paragraph at
  the reading position (a tolerant tag scanner, `KoSync.scan`, maps elements to visible-text
  fractions), and the book-wide percentage by section bytes (CrossPoint's fallback lands in the
  same place). Incoming: DocFragment = spine item, the element path (CrossPoint's
  "text()[n].k", KOReader's "text().0", "img.0"...) resolved to its paragraph, else the
  percentage. PDF / comics: the page number. Converted formats (MOBI, FB2, DOCX...) are not
  synced (their chapters don't line up with the original file the other device reads).
- Seamless (`sync/ProgressSync`): when a book opens (once it is fully laid out) and when the
  app comes back to an open book, the server is asked; another device's position that is newer
  than the last page turned here is jumped to like a jump ("Synced from CrossPoint" pill, and
  "↩ Back to page N" undoes it). A position read here is sent 8 s after the last turn, and at
  once when the book closes or the app is left. A synced position is not sent back.
- Tests: KoSyncTest (137 in total). Checked: the mapping over every section of the real Dune
  EPUB (750-1500 paragraph positions per text section; a position comes back at or just before
  itself, within one paragraph); the Settings section on the Thor; the CrossPoint server
  answers the protocol (401 code 2001 without credentials). NOT checked end to end: signing in
  and syncing with a real X4 needs your account (not created or entered by me).

### v0.3.0: burn-in protection for the AMOLED screens (main)
- Before: reading kept the screen on for 10 min after the last input, then Android's own screen
  timeout decided; the library never held the screen on but also never blanked it. With a long
  (or "never") system timeout a still page or the library could stay lit for hours.
- Screen saver (`ThorApp.screenSaver`): after Settings → Screen → "Black screens after no input"
  (5 / 10 / 20 min, default 10, no "off") both screens go black (pixels off, 1.5 s fade) -
  whatever Android's timeout is, in the library, reading, Inspect and while typing. The first
  touch or button only wakes them (the whole gesture / the key's release is swallowed, so no
  page turns or opens); volume keys pass through. Covered windows: both screens'
  `PhysicalScreen`, the keyboard and Inspect-details Presentations (`BurnInGuard`).
- Pixel shift (`engine/BurnIn`): everything drifts around a 3 x 3 loop of positions 2 px apart
  (at most 2 px off), one step every 3 min, so the page-number pill, header, library controls
  etc. never sit on the same pixels for hours. Applied at layout only (no recomposition); the
  page view and the turn overlay shift together. The book open / close animation draws unshifted.
- The idle bottom screen's "Choose a book on the top screen" hint fades to black after 8 s
  (since Aurora L5 it is the book card, black after 45 s).
- Not ours to protect: in Mode 3 the bottom screen shows the Thor's own launcher (another app),
  and Android's status / navigation bars when swiped in.
- Reading stays still and smooth (follow-up): the pixel shift only takes a step at a moment of
  change - when a page turn / swipe / jump starts (`ReaderSession.show` / `beginDrag` →
  `ThorApp.pageChanging`), or with a touch / button outside the reader - never under a page
  being read; a step merely falls due every 3 min. The screen saver first dims (60 % black, the
  page still readable) and goes black only 20 s later; a touch or button during the dim brings
  the page back without turning it. The idle timer no longer restarts a coroutine on every input
  event (one loop; each input only stores its time). Checked on the Thor: Dune left untouched for
  3.5 min - both screens bit-identical before and after; the due shift step happened at the next
  turn ("Pixel shift step 1 -> (2, 0) px (page turn)"), that turn p95 16.8 ms; dim 154 → 62 of
  255, a tap undimmed without turning, then dim → black (0/255 both screens).
- Debug builds: `adb shell setprop debug.thorreader.saverms 8000` (read at app start; the dim
  lasts 3 s then) for testing. Tests: BurnInTest (130 in total). Checked on the Thor (debug, 8 s): library, Inspect
  (both screens incl. its details) and reading Dune in Mode 1 all went to 0/255 on both
  screens; a tap or button only woke them (Inspect stayed open, no page turned). The pixel shift
  was not watched on the device (3-minute steps).

### v0.3.0: your own pictures for the front cover, spine and back cover (main)
- Edit info: "Pictures: Front cover · Spine · Back cover" under the file details, right of the
  cover and above Title. Each opens the system picker for one image (internal storage, SD card,
  Downloads...; `HostActions.pickImage`, OpenDocument "image/*"). A set one shows ✓ and a
  "↺ Original" (front) / "↺ Default" (spine, back) chip to go back. Applied at once, separate
  from Save / Cancel.
- `io/CustomCovers`: the picture is copied into files/covers/custom as
  "<book id>-<part>-<time>.jpg" (upright via ImageDecoder, longest side at most 2000 px), so the
  book file and its original cover are never touched; reset deletes the copy. A Compose state
  map, so covers on screen update at once. Removed with the book.
- Front: `CustomCovers.frontPath(book)` everywhere the cover is shown - library list and grid,
  Edit info, the open / close animation and Inspect (whose generated spine / back then take its
  colour). Spine and back: Inspect only (spine: a landscape picture is stood up, then cropped
  from the middle to the spine; back: before the book's own back cover and the generated one).
  The pages of the book itself are unchanged.
- Checked on the Thor (Dune): picked a test image as front cover and spine through the system
  picker - Edit info and the grid updated at once, Inspect showed both; ↺ Original / ↺ Default
  brought the original cover and the generated spine back. Back cover not tried by hand (same
  picking code; Inspect decodes it like the book's own back cover).

### v0.3.0: closing a book lands its cover in its new library place (main)
- Before: the close animation flew the cover back to where it was when the book was opened, but
  the library re-sorts (Recently read puts the book first), so it landed on another book's spot.
- Now: closing drops the book's old `coverBounds` entry and sets `ThorApp.landingBookId`; the
  close painter reads `coverBounds` live every frame (and draws the empty slot there), so the
  cover lands where the re-sorted library lays it out. The list / grid (`ShowLandingBook`)
  scrolls that place into view if needed, for any sort (Title, Progress, groups...). The old
  place is only a fallback (the book isn't in the list shown, e.g. another shelf).
- Checked on the Thor (debug, close slowed to 3 s, grid, Recently read): Chainsaw Man (2nd)
  closed into the first slot - the slot is empty at the start of the close, the cover lands
  in it. Not checked: a library long enough to scroll (only 6 books on the Thor).

### v0.3.0: Night keeps the front cover's colours; Inspect spine / back in the cover's colour (main)
- Night: a book's very first page (start of its first section), when it is a picture rather
  than text, is drawn as is - just the picture, its white margins left as the black Night page -
  instead of through the Night colour transform (`NightCover`, detection in
  `CoverColors.pictureCells`: mostly non-white or clearly coloured, covering at least a fifth of
  the page; text, title pages and small ornaments stay themed). Same drawing in the page view
  and the turn pictures (`CoverColors.mapPart`), so turns hand over without a jump. Books only
  (comics / PDF are never themed). Paper and Sepia unchanged.
- Inspect: the spine and the generated back cover use the front cover's dominant colour
  (`CoverColors.dominantColor`: colours grouped 8 levels per channel, the biggest group wins,
  coloured groups favoured over greys) instead of a muddy average, shaded only lightly. A book's
  own back cover (from the file) is still used as is.
- Tests: CoverColorsTest (126 in total). Checked on the Thor: Dune's cover in Night in its own
  colours on black; Inspect spine in the cover's dark brown, rgb(41, 23, 17), the colour of 37 %
  of the cover (the old average was rgb(94, 55, 37)).

### v0.3.0 fix: Flip swipes from a corner start as readily as from the middle (main)
- Bug: in Flip (book modes, big screen) a swipe starting near the top or bottom of the page's
  outer edge needed a long stroke before the page moved; from the middle it was immediate.
  Cause: every style used the curl's drag geometry - a touch in the top / bottom third grabs
  that corner, the fold tilts, and the turn's progress is read where the fold crosses the
  page's middle, which barely moves at first.
- Now (`PageTurnMath.dragFold`): only the curl peels the grabbed corner. Flip / Slide / Fade
  use a straight grab at the touch point, so every start along the edge responds like the
  middle (finger drift sideways ignored). The curl is unchanged. Tests: DragStartTest (119).
- Checked by finger on the Thor (Flip, book mode, big screen): corner swipes now feel like the
  middle one. (adb's simulated strokes can't test this: each step is a separate command, so the
  reader menu's press-and-hold fires instead.)

### v0.3.0: page theme back at the top of the reader menu (main)
- Paper / Sepia / Night are three round swatches at the end of the bookmark row
  (`PageThemeSwatches` in ReaderMenu.kt), styled like the bookmark colour swatch: each shows its
  paper colour with "Aa" in its text colour, the current one with the white ring. Books only
  (comics / PDF keep their own colours). The "Page theme" row left the Reading section; Settings
  keeps its own row.
- In books "Go to bookmark (page N)" moves to the line under the bookmark row (no room next to
  the swatches); comics keep it in the row.
- Checked on the Thor (debug, Dune Mode 1): swatches at the row's end, tapping Sepia switches
  the page at once and moves the ring; "Go to bookmark" below with a bookmark elsewhere.

### Full review and polish (2026-12-01): released as 0.3.1
- Five read-only reviews (engine, import/files, library UI, app shell/reader UI, network),
  ~60 findings, each re-checked in the code before fixing. Summary of the fixes by area is the
  CHANGELOG "Next" section; the notable mechanisms:
- Shell (ThorApp / HostActivity / MainActivity): `bookAnimStarting` set synchronously so a
  double tap / double B opens or closes once; `skipBookAnim` while "Opening…" (held) cancels the
  open (`closeBook("cancelled while opening")`). `HostActivity.running(cls, except)` (live set,
  ignoring finishing ones) stops Mode 4 stacking a second BottomActivity / MainActivity.
  `bottomFallback` reset on leaving Mode 4. DisplayListener -> `refreshScreens` +
  `displaysChanged` in the reconcile keys (a Presentation lost with its display comes back).
  Saver: dim stage undims and lets the input through; `screenSaverChanged()` restarts the count
  when the time changes (label "Dim, then black screens, after no input"). configChanges adds
  locale|layoutDirection|fontScale|fontWeightAdjustment|colorMode. Secrets masked while typing;
  clock 12/24 h; `Settings.restoreDefaultText()` on close; badge label "Mode badge when the mode
  changes" (it shows on every mode change).
- Engine: publish() finishes a turn before swapping layouts and remaps the scrub target;
  markBusy on drag; firstViewShown once the first view's renders were tried; engine set/closed on
  the engine thread (no leak when closed while opening); `Pagination.startsAtBookStart` for the
  partial-layout edge; close() drops an unconfirmed scrub; `syncJumpAnchor` instead of a flag;
  last view = 100 %; tall overflow pages scaled to fit; `bookOpenErrorMessage` plain texts
  (`PasswordProtectedException` in MuPdf). Skipped: blank pages during relayout, engine thread
  priority (not safe without device testing).
- Import: `ImportIndex` dedupes by URI, provider document id, and name + size; Mobi HUFF/CDIC
  depth and size caps; 7z 256 MB memory limit; per-key unpack lock, BackCovers only uses a
  finished unpack; BOM-aware text decode; EpubRepair skips non-UTF-8 chapters; per-book try/catch
  in the import loop; DOCX text boxes / mc:Fallback; creator roles (EPUB2 opf:role, EPUB3
  refines); SafeXml handles UTF-16 and quoted DOCTYPEs and rejects a leftover <!ENTITY; unique
  temp files; converted caches touched on open; RTF bad \u and \bin. `CustomCovers.file` no
  longer stats the disk (main thread).
- Library UI: pill on the empty library; `BookCover` via `CoverThumbs` (+ `BookPlaceholder`);
  per-view LazyListState; stable collection row keys + start position re-run until dragged;
  Inspect collection waits for the library list; collection Back defers to Edit info /
  Settings; rememberUpdatedState in swipe rows; spine cache keyed by front path; Inspect coast
  stops on close; empty / all-hidden states; ellipsis on long titles.
- Network: sync sends nothing for a session until a server check finished, comparing with the
  time moved before the session (`movedBefore`, `checked`, recheck at most once a minute);
  cancel on sync off / sign out; no redirects; https-only messages. OPDS fallback ids
  (`Opds.withIds`, `key`, `appendUnique`), "Load more" generation guard, one GET per download,
  user:pass@ moved into the encrypted fields. Lookups: 420 backs off, answers checked before
  caching, per-book back-off in the queue, ComicVine ties / wrong-year capped below auto-apply,
  `MangaSeriesMap.titleMatches` (all significant words) and `mergeVolumes`; manga / book series
  failures not cached; warm() paced and awaitAllowed; "Search online" hidden when lookups are off.
- Tests: EngineFixesTest, ImportFixesTest, NetworkFixesTest - 198 in total, all pass.
- Checked on the Thor (release build): library, Inspect, double tap opens once (one
  MainActivity), page forward / back returns to the same page, double B closes once, 0 CPU ticks
  in 20 s idle afterwards. Not checked on the device: Mode 4 relaunch, display off/on, imports,
  catalogs, sync.

### Reading lists / tracking (2026-12-01, not tested on the Thor yet)
- Package `tracking/`: `TrackLogic` (pure rules + JSON parsing, `TrackLogicTest`), `TrackApi`
  (AniList GraphQL, MyAnimeList v2 REST, Hardcover GraphQL), `Tracking` (accounts, links,
  `bookClosed` hook), `AuthActivity` (redirect `thorreaderplus://auth`). UI: `ui/TrackingUi.kt`,
  in Settings -> Online after Reading progress.
- Hooks: `ReaderSession.close()`, `ThorApp.setCompleted(true)`, `ThorApp.onLeave` (lid closed);
  same book + same progress is sent once.
- Manga: unit from `MangaShelf.unitOf` (volume or chapter; else `seriesNumber` as a volume).
  Finished (>= 97 % or completed) = that number read; otherwise the previous ones. Only raises
  the site's count; COMPLETED only when the site knows the total and the last one was finished;
  an entry already COMPLETED is not touched. Western comics are not sent.
- Linking (`TrackLogic.bestMatch`): searched under the name, then without edition / arc words
  (Arc, -hen, Part, Kanzenban, Deluxe...) and brackets, then the title before " - " / ":". Scored on
  every title / synonym: same words once spelling, accents, punctuation and those words are set
  aside = 1; otherwise `Match.similarity`. Linked at >= 0.9 and 0.1 ahead of the next work; the
  numbers must be the same (Ghost in the Shell 2 never links to 1). Else "to link", where the
  picker opens with the suggestions best first. AniList's `idMal` gives the MyAnimeList id.
  Books: Hardcover, same rules, author breaks ties between same-title editions.
- Sign-in: AniList implicit grant (token for 1 year); MyAnimeList OAuth2 + PKCE plain, refresh
  token (access ~31 days, refreshed a day before). Hardcover: API token pasted by the user.
  MyAnimeList updates use PUT (HttpURLConnection has no PATCH).
- Client IDs: `thorreader.anilistClientId` / `thorreader.malClientId` in gradle.properties
  (BuildConfig); empty = a Client ID field in Settings. The owner has to create the two apps
  (redirect URL `thorreaderplus://auth`).
- To check on the Thor: the browser comes back to the app after sign-in; AniList / MAL / Hardcover
  updates with a real account (Hardcover's mutations were written from its docs, untested).

### Contributor pull requests #1-#19 merged after review (2026-12-07)
- All 19 open PRs from ZarteHM (two stacks: #1 -> #6 -> #7 -> #8 -> #11 -> #12 -> #13 -> #19 with
  #18 off #8; #2 -> #14 -> #15 -> #16 -> #17; plus #9, #10 off #4) combined on `integrate-prs`.
  Conflicts: `ThorApp.setCompleted` (kept #9's reset to the first page + the auto-download and
  reading-list hooks), `PopupFocus.kt` (#17's version, a superset), and #10's old base of #4
  (kept the newer code). #3 and #5 were already included as rebased copies inside #7.
- Three independent reviews (security, online logic, reading/UI): nothing malicious; ~30 bugs,
  fixed in three parallel passes. Main ones:
  - Reading lists: a sign-in answer is only accepted while one is pending (random state, 10 min,
    single use); a failed token check no longer erases the stored token.
  - Catalogs over http: Basic sign-in only to private IP literals (100.64/10 only while Tailscale
    is up), never to .local / .lan names; a lock makes one download per chapter.
  - Auto-download / remove: only series that came from a catalog (`src_` mark or Series info
    link); removal only on closing / finishing a book of that series, never on start, setting
    change or "Mark as completed"; confirmation before turning it on; done marks persisted
    (`auto_downloads` prefs), failures retried after 24 h; plan work off the main thread.
  - Watched folders: no timer (refresh on host start / book close, at most every 15 min, never
    with a book open); renamed files keep their row (`Importer.matchMoved`); user removals
    remembered (`removed_books`).
  - Endless scroll: keyed by page, restores the session's view after a re-layout, full-width text
    layout (`LayoutConfig.forScroll`), end of book detected, held keys scroll smoothly.
  - Book info: chapters stay chapters, own descriptions kept, manga source default back to AniList,
    per-volume Open Library only for one book on request; MangaUnits needs a series name, years
    are never numbers.
  - Spreads: landscape-only books stay whole (median of portrait pages), double scans still split.
- Tests: 289, all passing. Thor (release build installed over 0.3.1): library and Completed shelf
  as before, Filters on Y, LB / RB shelves, 1 CPU tick in 20 s idle. Not checked on the device:
  catalogs / Suwayomi, downloads, reading lists sign-in, endless scroll, watched folders.
- Not released: versionName stays 0.3.1 until a release is asked for.

### Updates from the app (2026-12-22, for 0.3.1-plus.4; tried on an Android 13 emulator with a local server; not on a Thor yet)
- Code: `update/UpdateLogic.kt` (pure: `AppVersion`, `Release`, `UpdateState`, choice of the release, delays,
  `UpdateServer` = allowed addresses), `UpdateHttp` (the two requests, redirects by hand), `ApkInstaller`
  (checks on the APK, install session, `UpdateReceiver`), `Updates` (`ThorApp.updates`: state and actions).
  Setting: `Settings.updateCheck` ("update_check", default on).
- Screens: `ui/UpdateModel.kt` (pure: `UpdatePanel` = the texts and the two buttons of every state, `UpdateBannerRules`,
  `PressGate`, `NoteBlock` = the notes' Markdown in blocks, with commonmark), `ui/UpdateUi.kt` (`UpdateNotice` over the
  books, `AboutTab`). The row is decided once when the library shows (composed, or the app comes back); after that it can
  only go away. `PressGate`: "Download" becomes "Install" under the finger, so a press counts only if it began 400 ms after
  the last change, and one that doesn't starts the wait again. Each block of notes takes the focus: that scrolls them.
- **Pop-up** (`AnnounceUpdate`, `UpdatePopup`; 2026-12-23): opens over the library, once per start of the app and per
  version (`Updates.news` / `told`), from the saved answer or when GitHub answers; it waits while anything else is open.
  "Download" / "Install" start that step and open About; "Later" is the row's (7 days); B, Close or a tap outside leave the
  row. `PressGate` there too: it can open under the finger. A version already seen in About isn't announced again.
- Gamepad, for any row over the books (`LibraryFocus.NOTICES`; also the free key hint): Compose takes the nearest control
  by its centre, so a row with its buttons at the right end is jumped over, both ways. `downToNotice` (chips), `upToChips`
  (the row) and `upToNotice` (all the books) say the way; without a row they do nothing.
- **GitHub**: all our releases are pre-releases, so `/releases/latest` misses them: the list is read. A release
  counts if its tag is `X.Y[.Z]-plus.N`, it isn't a draft, and it has ONE non-debug APK (or one named
  `ThorReaderPlus-<tag>.apk`) with GitHub's `digest`. Without a digest it is never offered.
- **When**: `onHostStart` and book closed, not while reading, 1 h after the last answer (24 h until 0.3.1-plus.13). No answer: silent, tried
  again at a later opening (15 min at least; up to 1 h when GitHub says "too many requests"). No timer.
- **State**: `UpdateState`; the settled ones (Idle, UpToDate, Available, Ready) are kept in prefs "updates" with
  the release and "Later" (7 days, one version); the others carry the settled one behind them (`base`).
  Android can end the app when the user allows it to install, so a restart comes back to Ready.
- **File**: `cacheDir/updates/<sha256>.apk`. Size, SHA-256, package, higher versionCode and same signers are
  checked after the download AND again just before installing; a file that fails is deleted. Others are
  deleted at the start. **Android 13 reads a file's certificates only with `GET_SIGNATURES` too** (14 and later don't
  need it): always try an update on API 33.
- **Install**: a `PackageInstaller` session, `USER_ACTION_REQUIRED` (Android always asks). The `PendingIntent` is
  mutable (Android fills in the result) and explicit, the receiver isn't exported. Android's window is started
  from the visible activity, without a new task, to open on its screen (display 0 or 4). Refused while
  books download or import (`installBlocked`). Once Android's window is closed, the session's progress says if it is
  installing (over 0.85): then "Install" stays off until the end; if not, after 5 s, the session is given up. It is also
  given up if a book was opened before Android asks. Meanwhile the reading place is saved without delay. Android ends the app on success; it can't reopen itself.
- **Every release must raise versionCode**, use the `-plus.N` tag, and be signed with the SAME key as before:
  otherwise the app refuses it. Release 0.3.1-plus.3 is signed with the PC's Android debug key (there was no
  `keystore.properties`): that key must be backed up, or no installed copy can ever be updated.
- **Debug and release** share the application id. Signed with the same key, a debug build updates to a release
  and keeps its library; built on a PC with another debug key, the update ends in `BAD_FILE`. A build with the
  same versionName as the last release is up to date.
- **Trying it** (debug builds only; `src/debug/.../UpdateEndpoint.kt`, the release has its own copy that only knows
  GitHub): serve a JSON in GitHub's form and an APK with a higher versionCode, then
  `adb shell am broadcast -n dev.thorreader.app.plus/dev.thorreader.app.update.UpdateTestReceiver --es url http://10.0.2.2:8000/releases.json`
  and force-stop the app. Local addresses only; no `--es url`: GitHub again. All checks on the file still apply.
- Tests: `UpdateTest`, `UpdateUiTest`, and `UpdateHttpTest` (in `src/testDebug`, a small server on this computer).

## Where we left off (2026-11-25)

### Branches
- main: Thor Reader v0.3.1 (versionCode 5), PUBLISHED 2026-12-01 as GitHub release 'Thor Reader 0.3.1' (tag 0.3.1,
  Pre-release, asset ThorReader-0.3.1.apk, SHA-256 9CD0B4EB73F1B174D5961060C634B3210FA65E01A402E628399C8CD88E6B1E4B,
  notes = the 0.3.1 section of CHANGELOG.md): the full-review fixes. 0.3 stays published as before.
- Before that: Thor Reader v0.3.0 (versionCode 4), PUBLISHED 2026-11-25 as GitHub release 'Thor Reader 0.3'
  (tag 0.3 moved to the CrossPoint book info fix, re-published; Pre-release like 0.1 / 0.2, asset ThorReader-0.3.0.apk, SHA-256
  51AB0C20BF59E894893B0B614B74FE8F39320BCC9D55372108731435AF25F209, notes = the 0.3 section of
  CHANGELOG.md). Published with the GitHub CLI (installed with winget, signed in as dylosama:
  "& 'C:\Program Files\GitHub CLI\gh.exe' release create <tag> <apk> --title ... --notes-file ..."). Last commit:
  "v0.3.0: send book title and author with sync".
- bookloader: Thor Reader 0.3.0-bookloader (import API, share screen) + Thor Bookloader 0.1.0
  (new :bookloader module). Pushed, not merged, not published. Its own PLAN.md has the step 25
  sections (25 to 25e).
- The Thor currently has main's Thor Reader 0.3.0 release installed, plus Thor Bookloader 0.1.0
  debug. Bookloader's "Import to Thor Reader" only works with the branch build of Thor Reader.

### Done in v0.3 (main)
- Page-turn animations (curl, flip, slide, fade), corner curl from buttons, comic page backs.
- Book open / close animation, styles Hinge (default) / Classic, speeds.
- Theme colour, Settings reorganised, Animations section, reader menu declutter.
- Inspect book (3D) - now with tap to read, ↺ / Y reset, A = Read.
- Library grid view and the view | + | gear pill.
- Book popup always fits the screen (scrolls, Remove pinned, no manga toggle).
- Low-battery simple animations.
- Fix: no low-resolution page after a turn lands (full-quality landing texture, synchronized
  hand-over, pixel-exact placement, per-turn landing log).
- Fix: curl no longer switches itself off (texture setup frames not counted as slow).
- Reader menu: Paper / Sepia / Night swatches next to the bookmark.
- Fix: Flip (and Slide / Fade) swipes from near a corner respond like from the middle.
- Night keeps a book's front cover in its own colours; Inspect spine / back in the cover's
  dominant colour.
- Closing a book lands its cover in its new library place (re-sorted, scrolled into view).
- Inspect: the spine's title · author is centred along the spine (was at the top). Checked on
  the Thor with Dune.
- Edit info: pick your own front cover, spine and back cover pictures (↺ to go back).
- Burn-in protection: black screens after no input (Settings → Screen), slow pixel shift.
- Reading progress sync with CrossPoint (Xteink X4) / KOReader (Settings → Online).
- OPDS catalogs: browse, search and download books into the library (Settings → Online, + menu).
- Manga series collections: volume / chapter detection, series tiles, cover flow + gap list,
  Ongoing / Completed, Inspect with the collection on top and the 3D book below.
- Book series collections: Wikidata series lists (Dune 1-6), series detection by title for books
  with none (Harry Potter #1), series tiles, missing books by title, Inspect with the list on top.
- EPUB conversion damage ("fief-?complete") repaired in a copy; checked once per book.
- Cover flow: a third library view (List -> Grid -> Cover flow), books turned to show spine and cover.
- Mode badge in the top-left corner, with an On / Off setting (General -> Screen).
- Grid view: each cover has a small tab at the bottom right with the icon of the mode it opens in
  (its own mode, else the last book mode), styled like the ★ tab. Checked on the Thor (Blue
  Period 1 shows Mode 4, the others Mode 1). Settings → Library → "Mode icons on grid covers"
  (On by default, pref `grid_mode_icons`) hides them; checked on the Thor.
- Settings tidied: order is now Theme colour (the Active chip / On / Off / Button preview row
  removed), Library (Mode icons on grid covers), Controls, Animations, Bookmark, Storage (the
  cache, was "Library"), Hidden items, Book info, About. Page theme and Header & page number left
  Settings (both stay in the reader menu: theme swatches by the bookmark, header under More);
  the unused `PageThemeRow` was removed. Checked on the Thor.

### Pre-release test run (2026-11-25, Thor at 66-67 %, debug build, logs + gfxinfo)
Passed (turn timings are the app's own log; open / close by `dumpsys gfxinfo` framestats):
1. Page turns: Mode 2 Flip / Curl / Slide / Fade all p95 16.8-16.9 ms after setup (pages on the
   right screens: top = right page); right-to-left manga in Mode 1 (R1 = next, swap ON); a
   finger curl from the bottom screen sweeps across the hinge onto the top screen, the comic
   page's back is the dimmed Night sheet, letting go where it started cancels; Modes 3 / 4 curl
   p95 16.9 ms. The first turn after opening a book spends 33-83 ms building its textures
   (counted as setup, by design).
2. Open / close: Hinge and Classic at Fast / Normal / Slow in Mode 2, Modes 3 and 4 (Mode 4:
   the top screen stays free; Back on the bottom screen closes into the grid on top; launching
   the app returns to the open book), skipping: tap / A during an open jump to the cover hold
   (by design), B / tap during a close finish it (12-15 frames instead of 49).
   FIXED here: the first frames of an open / close come 30-70 ms late (the reader / library
   being built) and the animation clock ran on through them, so the motion jumped ~4 frames at
   the start. `ThorApp` now moves the start time over a late first frame (gap > 25 ms in the
   first 6 frames): Hinge Normal draws 79 frames for 1.3 s, Classic 49 for 0.8 s.
3. Inspect: spin, Y and ↺ reset (both logged), back cover (seen in the promo recording), tap to
   read from the long-press popup (Inspect book -> tap the 3D book -> opens, 79 frames) as well
   as from the grid. Not testable by adb: pinch zoom (two fingers) - check by hand.
4. Grid: Series / Author / Type groups, Completed, search, d-pad along the pill (☰ -> +) and
   down into the grid, the long-press popup (Inspect, Opens in 1-4, Edit info, Refresh, Remove).
   FIXED here: inside a Series group a series was still one stacked tile ("Blue Period · 2", to
   tap again); now its books show one by one there (`stackSeries` off in Series groups).
   Not testable here: a bigger library scrolling (6 books on the Thor).
5. Low battery (simulated 10 %, discharging): open / close a 16-frame fade, turns Fade; normal
   again on reset. (`dumpsys battery unplug` alone still reports "charging": also set status 3.)
Observation (by design, unchanged): Night inverts reflowable text only; PDFs and comics keep
their own page colours (Harry Potter PDF shows white pages in Night).
Test hygiene: Mode 4 sends Back / B to the focused (top) display - target `input -d 4`.
### Next
1. Check pinch zoom in Inspect by hand (adb can't do two fingers).
2. Done: 0.3 released (see Branches above). Promo video promo\ThorReader-0.3.mp4 (git-ignored
   locally: 28.6 s, 'Made with Claude' title, List / Grid / Cover flow, Inspect with the Dune
   series, the open, flip + curl, sync / OPDS, GitHub link; Thor Bookloader song). README has 8
   screenshots in docs/screenshots (taken from the same recordings, in the drawn device frame).
3. v0.4: the Bookshelf (see "3. Bookshelf" in the plan at the top - a visual shelf with each
   book as a generated spine). NOTE: there is no step23.md in the folder; the bookshelf spec
   still has to be written (step23.md, or the next step file).
4. Bookloader branch: keep testing (MangaDex volumes, Gutenberg mirrors, Pepper&Carrot, the
   bottom-screen keyboard, music); decide later whether / how to merge it into main.
5. Future build, maybe (owner's idea, 2026-11-25; NOT approved to build yet): "Bookworms" tab.
   A round bookworm button left of the Library | Completed pill. First visit: pick a username.
   Then a card with three picks from your own library - Now Reading / Recommended Read / Next
   Read - posted to a simple feed of other users' cards (one card per user, newest first, like
   a poll). Feasibility worked out: the app part is ~1-2 days; it needs a small server the
   owner runs (e.g. a serverless worker + database: register name, save card, list cards,
   delete account). Safety plan: device key in the Keystore signs posts (no email / password),
   strict server checks (username a-z 0-9 _ 3-20, length caps, rate limits), only title /
   author / book id sent (no files, no cover uploads), off until the user opens the tab,
   report / block + a privacy note + delete account. Cons: a server to run forever,
   moderation, privacy of reading habits, the app's first shared user data. No background
   work: no effect on performance, thermals or screens when the tab isn't open.

### Exact commands (PowerShell, in C:\Users\Dylan\thor-reader)
Thor Reader (main):
    git switch main
    .\gradlew assembleDebug
    adb install -r app\build\outputs\apk\debug\ThorReader-0.3.0-debug.apk
    adb shell am start -n dev.thorreader.app/.MainActivity
    .\gradlew assembleRelease      -> app\build\outputs\apk\release\ThorReader-0.3.0.apk
    .\gradlew testDebugUnitTest    (177 tests)
Bookloader branch (both apps):
    git switch bookloader
    .\gradlew assembleDebug
    adb install -r app\build\outputs\apk\debug\ThorReader-0.3.0-bookloader-debug.apk
    adb install -r bookloader\build\outputs\apk\debug\ThorBookloader-0.1.0-debug.apk
    adb shell am start -n dev.thorreader.bookloader/.MainActivity
    (release: .\gradlew assembleRelease -> ThorReader-0.3.0-bookloader.apk and
     bookloader\build\outputs\apk\release\ThorBookloader-0.1.0.apk; tests: 121 + 18)
Install Thor Reader before Bookloader is no longer required (both declare the permission).
Never use gradle connectedAndroidTest on the Thor: it uninstalls the app and the library.

### Step files (instructions from the user; never committed)
Done: step3 (empty file), step10, step11, step12, step13, step14, step16, step17, step18,
step19, step20, step21 (all v0.1 / v0.2), step22 and step24 (v0.3, built; test list above).
Step 25 (Thor Bookloader): built on the bookloader branch, partly tested on the Thor.
Not in the folder: step1, 2, 4-9, 15 and 23 (the bookshelf spec still has to be written).

## Backup and restore (0.3.1-plus.6)

- `backup/`: `BackupData.kt` (whitelisted content and JSON), `BackupZip.kt` (the `.thorbackup` file, checked
  before anything changes), `BackupRules.kt` (which book is which, who wins), `BackupStore.kt` (gather, stage,
  apply at the next start, books still waiting in `files/restore/`). Screen: `ui/BackupUi.kt`.
- Applied synchronously in `ThorApp.onCreate`, before anything reads the preferences.
- Unit-tested: the file and the rules.

### Automatic backup (T38, 6.3)

- `backup/AutomaticBackup.kt` (when, where, what went wrong), `AutomaticRules.kt` (pure, `AutomaticBackupTest`: due, changed, which copies go),
  `BackupWriter.kt` (gather, write, read back: one at a time, shared with "Save a backup"). State in the preferences `backup` (`auto_*`), not in backups.
- No alarm: looked at 20 s after the app shows or a book closes (`ThorApp.canBackUp`), one success per local day, an hour between two failures.
- Only the exact addresses in `auto_copies` are ever deleted, after the new copy is read back and recorded; never by name. A damaged list deletes
  nothing. `auto_partial` is the file being written: a process killed meanwhile leaves it to the next run.
- The last copy counts as there only if its size is still the one written. A waiting list that can't be read stops the deletions.
- The access to a folder is given back only if it was taken for this, and no book is read through it.

## Panel by panel (T17)

- `engine/PanelDetector.kt` is pure (`PanelDetectorTest`): XY cuts along white or black gutters;
  fewer than 2 panels = the whole page. `engine/PanelMode.kt` holds the state (in `ReaderSession`).
- While panels are on the mode is Top screen (`ThorApp.togglePanels`, not saved on the book).
  `ui/PanelReader.kt` draws both screens; keys in `ThorApp.handlePanelKey`. In the
  Top screen mode the bottom screen is taken only while panels are on (`BottomUse.of`).
- Not offered for reflowable books or while scrolling. Not yet tried on real comics or a Thor.

## Read-aloud EPUBs (Media Overlays)

- `listen/`: `SmilTime`, `Overlays` (package and SMIL files), `TextMatch` and `ClipOrder` are pure (`ReadAloudTest`).
  `OverlayBook` reads the original EPUB: a stored audio file is played in place, a compressed one is unpacked to
  `cache/listen` first, never into memory. `ClipPlayer` is Android's MediaPlayer and the sharing of the sound.
  `AudioListener` does the rest, on top of `Listener` (see "Android's voice" below); `ListenService` keeps the app alive and shows the media controls.
- MuPDF draws EPUB pages as pictures and knows nothing of overlays: a sentence is found by matching the letters of the
  chapter's HTML with those on the pages (`ReflowEngine.marksOf`). `engine/ReadAloudPages.kt`: from lines to views.
- Screen: `ui/ListenBar.kt` (bar and marks), touches in `ui/Reader.kt` and `ui/ScrollReader.kt`, keys in
  `ThorApp.handleListenKey`. The place reached is in the preferences file `listen` (kept in backups as `listenPlace`), the speed in Settings.
- Sleep timer: `listen/SleepTimer` is pure (`SleepTimerTest`): the count, the fade, what is left of a chapter. It has no
  timer of its own: `AudioListener.tick` asks it each time, `startPlayer` / `stopPlaying` / `go` start and hold the count.
  Its end is a pause (the wake lock is released) with the message `TIMER`. A pause during the fade counts as the end, but starts
  again where the fade started, also with "End of chapter" (`startAgain`). The volume is `ClipPlayer.fade` times the system's own lowering. Nothing is saved; `Listener.stop` turns it off.
  On the dimmed bar the time left is drawn over it in the page's ink (`dimmedTime`), 4.5:1 at least: dimmed white is near 2:1.
- Known limits: the book's own highlight colour (`media:active-class`) is ignored; an MP3 of variable bit rate without
  an index may start a little off. Not yet tried on a Thor (audio with the lid closed).

## Android's voice (text books without audio)

- `listen/Listener` is what the bar, the pages, the keys and the media controls see: state, place, sleep timer, following the pages.
  `AudioListener` plays the clips of a read-aloud EPUB; `VoiceListener` makes Android's voice read. `ReaderSession.listen` starts as a
  `VoiceListener` and is replaced once the file turns out to have audio (`look`), so keep no reference to it across recompositions.
- **Sentences** (`listen/Sentences.kt`, pure, `VoiceTest`): `ChapterText.spoken` gives the text of a chapter with, for each character,
  how many letters come before it. A sentence is its letters (`from`, `until`), the same at every size: the place kept in the
  preferences `listen` is `voice:chapter:letter`, in the same three-part value as the audio's, so backups take it as it is.
- **Paragraphs**: MuPDF's lines don't tell them. They come from the chapter's HTML (`ChapterText.paragraphs`, letters matched as for
  the audio); without HTML (TXT, FB2, old MOBI...) from MuPDF's text blocks, which miss paragraphs with neither a gap nor a full stop.
  `BreakIterator` cuts inside a paragraph, with two repairs: "M. Dupont" and "“Really?” he said".
- **Saying** (`VoiceListener`): the sentence, and the next one in the engine's queue (`askNext`), never one of the next chapter, nor when the
  sleep timer may end before it. Answers of an earlier `round` are ignored. The next chapter is read ahead during the last sentence.
- `VoiceEngine` wraps `TextToSpeech`: the calls that ask the engine are off the main thread. `VoiceChoice` / `VoiceLanguage` are pure.
  An engine that dies tells nothing: `watchEngine` asks every 3 s while it reads (which also updates the minutes left); it is
  started again once, then "Can't read aloud".
- **Headphone buttons**: Android gives them to the app heard last, and the voice is heard from the engine's app. `SoundShare.claimButtons`
  plays 0.2 s of silence of our own when the voice starts; without it they do nothing.
- Back from Android's settings (`HostActivity.onTopResumedActivityChanged` -> `Listener.appBack`) the engine is started again: it may be another.
- **Engine and voice** (T39, 6.3; `ui/VoiceRows.kt`, `SpeechEngine.pick`): without a default engine Android only takes a system one and ignores
  those of a store, so the app always names the engine. Choices are in the preferences `listen` (`voice_engine`, `voice_of_<engine>_<language>`), not in
  backups. The list and the sample have their own connections to the engine. The bar's message opens the menu there (`takeVoiceRequest`).
- The manifest needs `TTS_SERVICE` in `<queries>`. `Voice language` is in the preferences `listen` (`voice_device_<id>`), not in backups.
- Known limits: another app's short sound doesn't lower the voice (Android can't change it while it speaks); books converted from
  a file without a language say `en`; FB2 and old MOBI don't give theirs, so the console's is used.
- Tried on an Android 16 emulator with Google's engine, in Book, Top, Bottom and endless scroll; not yet on a Thor.

## Search in a book

- `search/BookSearch` is pure: it searches the text of a chapter's HTML, without capitals or accents. `search/Finder`
  (`session.find`) goes through the book chapter by chapter, off the engine's thread, so nothing waits for the layout.
- `TextMatch.scan` reads the text both for the search and for the places on the pages: letters are counted alike.
- `search/TextFold` is the one place that ignores capitals and accents: here, the library, online and reading lists.
- `ui/FindPane` is a pane of the reader menu, like "Go to page". Its field is a `TypingField` with the app's keyboard; in Bottom mode the
  menu shrinks above it. When the search ends, the first place found has the focus. A list inside the menu uses `KeepRingInView(0, 0)`: with
  room asked for, the menu scrolled instead of the list.

## Book info: a match that was wrong

- `OpenLibrary.isbnScore`: an ISBN inside a file can be a placeholder. The book found must have a like title or author,
  else it is dropped and the title and author are searched for.
- "Refresh info" and a match chosen by hand start again from the file's own summary and genres (`withoutEarlierMatch`).
  What was typed in Edit info stays. A lookup in the background still only fills gaps.

## The reader menu's first focus

Opened with Start while Android is in touch mode, leaving that mode focuses any control first. `KeepRingInView(still =)`
keeps the menu from scrolling to it until "Return to reading" has the focus.

## Next in series (the panel after the last page)

- `ui/NextVolumeModel.kt` is pure (`NextVolumeTest`): `NextVolume` (which file follows, by the collection's order; what a
  catalog has by the rules of `NextUp`), `NextPanel` (texts, buttons, on which screen), `PastEnd` (when it may open: a new
  press, 400 ms after the last page turn or refused press, never a button held down).
- `ui/NextVolume.kt`: `NextVolumeHost` is composed over the pages (`PhysicalScreen`). It works the answer out while the last
  page is on screen, on one screen only, with the pieces of the card's `NextRow`; the catalog is asked once at most, and its
  list kept for an hour. The state is `ReaderSession.next` (`NextUpPanel`).
- It opens from `ReaderSession.step`, `swipedPast` (a swipe in `Reader.kt`) and `scrolledPast` (`ScrollReader.kt`); keys are in
  `ThorApp.handleNextKey`. The buttons go through a `PressGate`, which also ignores the release of the button that opened it.
- `ThorApp.openNext`: the usual close, then the usual open. "Read again" uses `setCompletedFromStart` with the date it had, so
  the book stays finished, and tells progress sync (`restarted`), or another device's place would win over page 1.
  The same `again` comes from the "Read again" buttons of the card, Inspect and the collection (`openBookAnimated`, `readFromInspect`);
  a tap on a cover never sets it (`Book.restarts`).
- A catalog's list is asked for once when it is added (`OnlineIndex.added`), so the panel knows it before the Online shelf
  is opened. If that fails, only opening the shelf asks again.
- `ThorApp.inUse`: automatic removal leaves alone the open book, the one being opened and the one the panel offers.
- Comics have no collection: `NextVolume.ofIssue` goes by the numbers of the library's comics of the series, and offers
  nothing in doubt (annuals, decimals, another run, volumes among issues). Their catalog series is `OnlineIndex.sureSeriesFor`:
  downloaded from it or linked to it, never by its name alone.
- After a volume, a chapter is offered only if the list of the volumes' chapters says it comes later.
- Known limits: automatic downloads still ask the catalog for their own list. Not yet tried on a Thor.

## Text of a book (font, line spacing, alignment)

- `engine/BookTextStyle.kt` is pure (`BookTextStyleTest`): the choices, their CSS, what they add to the layout's name
  (`textLayoutId`: nothing for "Book's own", so older disk caches stay good), and how they are saved (preference set
  `text_style_book`, `id:FONT,SPACING,ALIGN`; in backups `textFont`, `lineSpacing`, `textAlign`).
- MuPDF 1.28.5 reads the global `Context.setUserCSS` once per document, at its first layout: changing it later does nothing to
  an open book. `ReflowEngine.useLayout` gives the document its own stylesheet instead (`Document.style`), which lays it out
  again. The global one is set once in `MuPdf.init`, for import and covers: they never see a book's style.
- MuPDF ignores `max-height`: the picture limit in our stylesheet has no effect. It adds 1000 to the weight of an `!important`
  rule and 10000 to a `style="..."`: those, and a book's own `.class { ... !important }`, win over ours.
- `serif` / `sans-serif` are MuPDF's built-in Nimbus Roman / Nimbus Sans. Code keeps its font (`pre *, code * { inherit }`). A
  symbol font set on a `span` is replaced too; on an `i` it stays.
- `ui/DockedPane.kt`: a pane alone at the bottom of the screen in place of the menu, without a veil. `ReaderPane.docked` says
  which ones; `ReaderPanes.docked` is the open one. Left and right can't leave its rows for the cross.
- `ReaderSession.keptPlace` now also holds for books: the place stays the same through any number of changes, until a turn.
- Tried on an emulator in the four modes; not yet on a Thor.

## Borders and colours of the pages (trim, contrast, warm filter)

- `engine/PageTrim.kt` is pure (`PageTrimTest`): `PageScanner` (the darkest and lightest value of each cell of a small grid),
  `PageTrim.find` (what is empty on each side: white from 235, black up to 30, a stroke stops the cut, 15 % at most),
  `samplePages` (10 pages through the book), `typical` (their median, only for the pages not looked at yet), `cut`.
- Two pages of one view get the smaller cut of the two at the top, the bottom, the outside and the fold: same scale, same
  height. A plain page stays whole and doesn't limit its neighbour. A split double page is never cut at the fold, and both
  halves lose the same.
- `Engines.kt` (`FixedEngine.look`, `cutOf`): looked at on the engine thread, one page per task, on a reduced picture, only
  with trim on. Kept in `pagesizes/b<id>-<size>.trim`, beside the page sizes, whose file is unchanged. `PageUnit.cut` is part of
  the page cache's key, and is empty with trim off: same keys as before.
- `ReaderSession.renderBeforeShown` renders the new cut before it is published, so toggling trim doesn't flash.
- `engine/PageColors.kt` (`PageColorsTest`): one object per choice, kept by `ReaderSession.colors`, used at display by every place
  that draws a page (`Reader`, `ScrollReader`, `PanelReader`, `PageTurnOverlay`, `BookAnimOverlay`). Bitmaps and saved pages
  keep the file's colours. Contrast and warm together are a matrix, then a tint multiplied over the page: a single matrix can't
  stop the whites at white between the two, and the warm filter would fade.
- Preferences: `trim_borders`, `contrast` (by series, same key as "First page alone"), `warm_filter`. Same names in backups.
- Known limit: in continuous scroll, two slices of a strip with different side borders may get different scales.
- Time to look at the 10 pages on an emulator: 0.6 s (1200x1800 pages), 1 s (300 pages, 391 MB). Not yet tried on a Thor.

## Notes and links in books

- `Page.getLinks` of MuPDF 1.28.5 on an EPUB: in the reverse order of the text; one rectangle a line, some of them empty; the
  address is the path from the root of the zip, decoded, plus `#id`. `mailto:` becomes a path too, so the `href` of the HTML is
  what counts. A missing `#id` leads to the start of its file, a missing file nowhere (chapter -1).
- `engine/BookLinks.kt` is pure (`BookLinksTest`): `BookLinks.join` (the pieces of a link), `HtmlDoc` (one pass, forgiving, bounded,
  no regular expression), `BookLinks.targetOf` (web link, note or place: the six cases of the spec) and the text of a note.
- `ReflowEngine.linksOf` / `placeOf` read them on the engine's thread, a chapter at a time.
- `ui/BookLinkModel.kt`: `NotePlace` and `LinkPick` are pure; `BookLinkReader` is `session.links`. The links of the pages on screen are
  read once they show; until then a touch turns the page. Positions come from the layout shown, never kept over a new one.
- `ui/NotePanel.kt`: the note, the web link, the messages, and the outline of the chosen link. Keys: `ThorApp.handleNoteKey`.
- The note panel and `ui/DockedPane.kt` have a solid `Ink.Base` under their glass, so the page's text can't be read through.
  The warm filter is multiplied over the whole note panel (`PageColors.warmth`). Over or under its link (Bottom, one page or
  scroll), the panel takes the width of the screen and its buttons go beside the title: height is what is short there.
- `TakenPress.kt` (pure, `TakenPressTest`): B closes the menu and the page slider on the press; `handleKey` swallows its release.
- `Landing` (`ReaderSession.landing`): the page a link led to. Until a page is turned, progress sync and the journal keep the
  place left; a page opened to read a note isn't saved as the place in the book, and none of them finishes the book.
- Known limits: in continuous scroll, the way back is to the top of the page left. Tried on an emulator; not yet on a Thor.

## Marks (bookmarks, chapters, thumbnails)
- `data/BookMark.kt`: table `marks`, one row per mark. Kinds: BOOKMARK (set by the reader), AUTO (left here: lid closed, app
  left; removed on return), HIGHLIGHT (see "Words"). `MarkStore` writes in
  order, off the main thread, and removes a book with its marks in one transaction. `MarkRules`: what a restore adds.
- **Database 6 -> 7** (`MIGRATION_6_7`): creates the table, moves each book's bookmark into it, empties the old columns, which
  stay unused. No destructive fallback. room-testing isn't a dependency, so `MarksTest` compares the statements with the
  entity through a fake database. After any change to the entity or the SQL, also run the statements on a real SQLite file
  and install over the previous version.
- `ReaderSession`: `marks` (loaded at open), `ribbonOn`, `setBookmark`, `removeBookmarks`, `markLeft` / `clearLeft` (only ever
  touch AUTO), `removeMark` / `restoreMark`. The first words are read afterwards, on the engine thread.
- **Backups**: `BackupBook.marks`; the old single-bookmark fields are still written, for older versions, and read as a mark.
- **Panel**: `ui/MarksPanelModel.kt` (state, pure, `MarksPanelTest`), `ui/MarksPanelUi.kt` (drawing),
  `ThorApp.handleMarksKey` (gamepad). Bottom screen in the four modes: over the page in Book and Bottom, on the free screen in
  Top, which is released when it closes (`BottomUse`).
- **Going to a place** (`jumpToChosen`, `jumpToMark`): a `Landing` with `visit = false`. B returns, but it counts as reading,
  unlike a followed link.
- **Small pages** (`BookEngine.thumb`, `ReaderSession.thumb`): drawn small directly, one at a time, after page turns and
  prefetch; 24 MB kept. EPUB pages need the full layout: "Laying out…" until then. On the emulator: about 80 ms each in an
  EPUB with very long chapters, 40 ms in a 390 MB CBZ, 10 ms in a PDF (log: "Small picture of … in N ms").

## Words (highlights, notes, look up)
- **A highlight's place** is its chapter and two letter numbers (`textStart`, `textEnd`): only letters and digits are counted,
  so spaces, punctuation, ligatures and line-end hyphens don't matter. `engine/ChapterText.kt` (pure) counts them and finds words,
  lines and boxes. The table `marks` is unchanged (version 7).
- **The numbers must be the same at every size, width and font.** `ReflowEngine.addText` therefore reads the text with
  `mediabox-clip=no`: by default MuPDF leaves out what sticks out of the page (a word longer than a line), and that changes with
  the size. To check after a MuPDF update: open a book with a very long word, change size and font, and compare the letters in the
  log ("Words: … in chapter …, N letters"). `ChapterTextTest` covers the counting, not MuPDF.
- If the words at those numbers aren't the stored ones (another edition), `ChapterText.find` looks for them in the chapter, the nearest first; not found:
  greyed in the list, never deleted.
- **Speed**: read in the background, one MuPDF page at a time, so that page turns come in between. On the emulator: 0.3 to 0.9 s for
  10,000 letters, about 12 s for 520,000 (a chapter that long waits until the reader rests on a page, `LONG_VIEWS`).
- `ui/WordModel.kt`: `WordPick` (pure, `WordsTest`), `WordReader` (selection, bar, notes, messages). `ui/WordUi.kt`: drawing.
  Touch: `ui/Reader.kt`, and `holdsWords` in `ui/ScrollReader.kt`, which must stay inside the tap handler (it takes the touch
  first). Gamepad: `ThorApp.handleWordKey`; the release of the button that opened something is swallowed (`endedBy`).
- **Overlaps**: `MarkRules.join`, also after a restore (`Restored.gone` are the rows joined into another). Quote and note stay under
  `MAX_TEXT` (20,000 characters), the limit of backups. `MarkStore.write` is one transaction and tells whether it worked.
- A restore joins two highlights only if the letters they share are the same, and never two that are merely side by side: the numbers
  may come from another version of the file. The same goes for entries waiting for one file: `mergeWaiting` / `addWaiting`
  (`backup/BackupRules.kt`) put them together. A waiting list that can't be read is never written over: a restore renames it
  `pending.json.bad`, and books whose file is gone stay in the library until then.
- `ui/LookUp.kt` is the only place where words leave the app, to the app the reader picked. `<queries>` in the manifest: PROCESS_TEXT,
  TRANSLATE and DEFINE only (TTS_SERVICE is for the voice). In the Book modes and in Top the other app opens on the bottom screen, and our window there comes back
  when our screen is touched.

## Editing a catalog (6.4)
- `opds/CatalogEdit.kt` (pure, `CatalogEditTest`): `CatalogEdit.signIn` (which sign-in is saved; the saved password only for the same scheme, host
  and port) and `CatalogMove` (what an address the catalog gave before is now). `Catalogs.update` checks like `add`, then replaces the row, same id.
- After a new address or sign-in: the Digest challenge, the covers in memory, the Online list and its file, the open folder and the last update's result
  go. `Catalogs.isCurrent` drops an answer to the old address that comes late.
- `FollowStore.catalogChanged` moves the list, cover and chapter addresses of the followed series.
- Doesn't follow: entries without an id of their own (their address is their id), a download already waiting (Retry uses the new address), and the
  link between a book and its catalog in backups made before the change.
- Not tried on a Thor yet.

## Notebook (T40, 6.4)
- `ui/NotebookModel.kt`: `NotebookList` (pure, `NotebookModelTest`: gathering, filters, search, where the gamepad goes) and `Notebook`
  (`ThorApp.notebook`: open, filter, search, going to a passage). `ui/NotebookUi.kt`: the sheet over the library, as Settings.
- **Missing files**: their marks come from `BackupStore.pending()`. `matchBackup` and `MarkRules.restore` put a book that is in both only once.
  Marks that aren't in the table get ids below 0, for this list only.
- **Gamepad**: `ThorApp.handleNotebookKey`. In the list the d-pad doesn't go through Compose's focus search (`Notebook.Pad.move`): in the turned
  modes that only finds rows already laid out, and a text shown in full can be higher than the list.
- **Going to a passage**: the file is opened once to check it, then `openFromNotebook` → `ReaderSession.openAt`, which waits for the opening animation and
  for the page, then does as the panel of marks. `WordReader.goTo` waits for its layout. If progress sync answers meanwhile, the passage stays and "Back" leads
  to the synced place. `closeBook` sets `comeBack`; the library then opens the notebook again.
- **Export**: `notebook/NotesMarkdown.kt` (pure, `NotesMarkdownTest`: text, names, which file may be replaced), `notebook/NotesExport.kt` (SAF).
  Ours = `source`, the same `book_file` and the end line. Written as `….thor-new` and read back; the old one is renamed `….thor-old`, the new
  one takes its name, then the old one is deleted. A run cut short is put right by the next one. A folder whose provider can't rename doesn't work.
- The folder is `Settings.notebookFolder`, not in backups. `AutomaticBackup.release` never gives its access back.
- `Importer` skips Markdown files with our `source`: when a folder is looked at, and when they are picked by hand.
- Not tried on a Thor yet.

## Shelves (the reader's own lists)
- Not the tabs: those are the enum `Shelf` (Library, Completed, Online). A reader's list is a `UserShelf` (`data/UserShelf.kt`),
  shown as one more grouping: `LibraryChip.SHELF`, `LibraryView.SHELVES`.
- **Tables** (database 7 -> 8, `MIGRATION_7_8`, only new tables): `shelves` (`nameKey` = `seriesKey` of the name, unique),
  `shelf_books` (a book by its id), `shelf_series` (a whole series by its key, so later volumes are on it). No foreign keys, like
  `marks`: `MarkStore.deleteBook` takes the book off its shelves. An entry of a series with no book left stays, unseen.
  Checked on a real SQLite with a filled version 7, and against the tables Room makes (`AppDatabase_Impl`); `ShelvesTest` reads the
  statements only.
- `ShelfStore`: all the writes, one after the other; none of them touches `books`. `followingSeries` goes around every change of
  a series name (Edit info, Add series, Series info, the online lookup, a restore, a file that comes back): a series whose books all
  went to one other series takes its shelves along. The lookup does one book at a time, so there the last book decides.
- "Remove finished" keeps a book put on a shelf by itself (`MarkRules.keepsBook`), not one that is there only with its series.
- `ui/ShelfLogic.kt` (pure): what is on a shelf, the list with its counts, the marks of the panel. The series of a book is the one its
  stack has: from the file name if the book has none (`ShelfLogic.seriesOf`).
- `ui/ShelvesUi.kt`: the rows, the menus of a shelf and of a stack, the panels `Shelves` (`app.shelfFor`) and `New shelf` / `Rename shelf`
  (`app.namingShelf`). A field ended with "Done" is `TypingSession.entered` / `TypingField(onEnter)`; the release of that button is
  swallowed (`endedBy`).
- **Backups**: `BackupData.shelves` (empty ones too, series keys) and `BackupBook.shelves` (names). A restore only adds
  (`restoreShelves`, `ShelfDao.putBook`). Books waiting for their file know their shelves by name, so renaming or deleting one also changes
  the waiting list (`BackupStore.changeShelf`), or the file's return would bring a deleted shelf back.

## Reading a catalog's chapter without downloading it
- Any row with an OPDS-PSE link (`Opds.Entry.stream`) has "Read". `opds/StreamReader` (`app.streams`) opens it: `StreamReading` (the
  chapter, its place in the list, its pages) goes to `ReaderSession.stream` with a `Book` that is **not** in the database (id below 0,
  the same for a whole online series). Null `stream` = a book of the library. Every write about the book is skipped when it isn't null:
  places, marks, finished, sync, reading lists, automatic downloads (`ReaderSession`, `ThorApp`). **A new write there needs the same check.**
- `engine/StreamLogic.kt` (pure, `StreamTest`): `PageQueue` (on screen, then 2 ahead; a failed page only again by `retry` or when it
  comes back on screen), the title, the next row, where to start.
- `opds/StreamPages`: one request at a time (30 MB a page, 500 MB a chapter, 2000 pages), given up when a page on screen would wait
  behind it (`Catalogs.PageCall` closes the connection). Files in `cacheDir/stream/<id>`, deleted on closing and as the app starts.
  Nothing waits on the engine's thread: `ReaderSession.render` gives null for a page that isn't here, and `came` renders again.
- The engine is `ImageArchiveEngine` without a size file: every page counts as 1:1.4, so no page is split or trimmed; drawn, it has its
  real shape. A turn to a page that isn't here shows its place at once, without animation (`commitWhenReady`), with `ui/StreamCell`.
- `ThorApp.catalogVisit` (`CatalogVisit`) keeps the catalog window's folders while the reader is there; setting `browsing` drops it.
- The next chapter is the next row of that list, asked for only when "Read" is pressed (`NextPanel.ofStream`). None after a search.
- Its series is then followed, see the next part. Also kept in the preferences `stream_reading` (not in backups): the last page by catalog and chapter, the direction by catalog and series.
  The scrolling, the page turn and the like of an id below 0 count while the app runs, and aren't saved (`Settings.isPassing`).
- Journal key (`journalKey`): file name and size; without a known series, the id too (catalog and folder), so the "Chapter 1" of two
  series stay apart. An importer's final status (`Importer.statusFinal`) wraps in the library bar; progress stays on one line.
- Not checked on real servers: whether Kavita or Komga note the pages asked for as read. The app sends no such request itself, and
  puts `updateProgress=false` in Suwayomi's addresses. Not yet tried on a Thor.

## Series read from their catalog, in the library (T37, 6.0)
- **Tables** (database 8 -> 9, `MIGRATION_8_9`: two new tables, and `books.fromOnline`): `online_series` and `online_chapters`
  (`data/OnlineSeries.kt`, `OnlineDao`). `kind` BOOK = a single book, a series of one chapter with a `seriesKey` of its own. `followed` =
  in the library; taken out, the row and the places stay. `listKey` = the number the server gives the series (`series/12`), else its
  title (`t:`), or `b:` and the id of a single book. `genres` and `lookupState` are for the info lookup: nothing fills them yet
  (its queue, its waits and its retries are tied to the rows of `books`; it would need a queue of its own). Without a file, a series keeps its default type.
  The SQL was compared with `AppDatabase_Impl`, and run on a real SQLite with a filled version 8 (by hand); `FollowTest` reads the
  statements only.
- **`Book.fromOnline`**: finished, but only in its catalog. Set with the place (`BookDao.givePlace`), cleared when the end of the file is
  reached (`ReaderSession.readHere`) or by a mark of the reader, not by opening it or by "Read again" (`BookDao.restart`). `OnlineLogic.plan`
  never removes such a file nor counts it among those kept; `nextToDownload` skips what was read online.
- **A place never goes to another series.** A server set up again gives its numbers again, so a number proves nothing: a list, or a
  chapter, is only taken with the series' name from the feed (`feedTitle`, `SeenChapter.names`; never a name of ours), or with chapters known by more
  than "Chapter 5" (`FollowRules.isSame`, `isCommon`). A list that isn't the same changes nothing. If that other series is then read or
  added, the first one is set apart: known by its title, the ids of its chapters behind "gone:", until its list is found again.
  In a list, a title goes before an id (`paired`); ids that change places are written in two steps (`OnlineDao.write`).
- **No address with a key is kept in `listRef`** when its form is known (`engine/OnlineAddress`, pure): it is relative to the catalog's, so it
  also follows a new key. The addresses of the chapters (`links`) are whole, in the database only, never in a backup.
- `opds/FollowStore` (`app.follows`): all the writes, one after the other, each in a transaction. `opds/FollowRules` (pure, `FollowTest`):
  which series a chapter is of, a list that comes (an empty one changes nothing; what has gone is hidden if it was read, else
  deleted), two copies put together (backup, catalog added again), which lists are due.
- `engine/SeriesLines` (pure, `SeriesLinesTest`): files and chapters in one order, by the rules of `OnlineLogic.owners` (in doubt both stay);
  the current chapter, the one to read offline, finished, what is new; what a file takes from its chapter and gives back.
- "+3" is a mark on each chapter (`fresh`), not a number already seen: a list that loses chapters can't make it wrong.
- **When it is written**: the first page on screen (`StreamPages.opened`) puts the series in, and "Read" (`asked`) brings back one that was
  taken out; the next chapter doesn't. Any list `OnlineIndex.askChapters` gets is given to `listCame`: no request of its own.
  `Catalogs.inPlace` after a download, `ThorApp.removeBook` before a file goes. `followingSeries` takes these series along.
- The preferences `stream_reading` hold what isn't followed. A page is taken over by any list that brings its chapter, and then leaves them.
- A chapter and its file: the last one read wins, "read" online is never taken back, a file never opened changes nothing when it goes
  (`SeriesLines.carried`, `fromFile`).
- Automatic downloads never start from a chapter read online (`OnlineIndex.autoManage`, `StreamLogic.isStream`).
- **Backups**: `BackupData.online`, format still 1 (an older version reads the rest and leaves these out; saving again there loses them). Ids
  that are addresses are only a print (`OnlineAddress.safeId`), enough to find the chapter when its list comes. Without its catalog a
  series waits with the id it had. Each series is restored by itself, after the books: a bad one is left out; `Catalogs.add` gives it back by address (`FollowStore.catalogAdded`).
- **Screens, lot 3a.** `ui/FollowedModel.kt` (pure, `FollowedModelTest`): `FollowedEntry` = what is followed under one series key + its files;
  its `book` is a stand-in with an id < 0, so that sorting, search, filters and groups treat it as any book (never write it to the database).
  `ShelfContent.of` puts it in the place of its files; no followed series = the old path. `Reach` = can it be read now. `FollowedCell` = the
  collection's cells; their key is the chapter's row, not its file, so a download moves neither the grid nor the focus. `FollowedCard` = the card.
  `ui/FollowedUi.kt`: cloud, grey covers, menus, card. `ui/FollowedCollection.kt`: the collection; `CollectionHeader` is shared with `CollectionScreen`.
- `LibraryScreen` works the entries out off the main thread and leaves them in `app.card.followed`. It is only composed without a book open:
  `chapters` is never observed behind the reader.
- `ThorApp.readLine` / `downloadChapter`: the only ways in from these screens. `closeBook` gives back the collection (`collectionBack`) and
  the chapter (`collectionAtChapter`, `collectionAt` for a file).
- `OnlineSeries.changed` (in 8 -> 9): the server has another series at this number; nothing is read until the right list comes again.
  The first list of a series is taken whatever its name, unless the chapters known say otherwise. Rows known only by title stay guarded.
- A page that fails marks the catalog out of reach (`StreamPages.answered`); a chapter that never showed a page keeps nothing (`StreamReading.keep`).
- **Lot 3b: "Read" beside "Download"** (`ReadFromCatalogTest`). `StreamLogic.readable` = the catalog can send its pages (Suwayomi: taken for granted, it says so
  at the press). Ways in: `ThorApp.readOnline` (a row of a catalog; the series is followed from then on), `readSeries` (its menu; asks for the
  list first), `readAfter` (panel after a file), `addSeries`. `openingOnline` / `onlineTrouble` are keyed by `OnlineIndex.chapterKey`, or `Item.key` for a series.
- **What comes next is the library's** as soon as the series is followed: `FollowStore.after` for a file, `StreamReading.now` for a stream (the library's list
  takes the place of the catalog's one it was opened from), both by `SeriesLines.from`. Else, for a file, `NextVolumeLookup` as before.
  `NextWays` = what the panel's two buttons do. Nothing is asked for before a press.
- Online shelf: `OnlineRead` (the card's main button), `FollowStore.preview` (where the reader would be in a series not followed), `FollowedShelf.find` / `keysOf`.
  Card of a file: `FollowedShelf.ofFile`, with the row of the followed series and `FollowedNextRow`. `LibraryFilter.where`: a mixed series is in both.
- **Fixes before the test of 6.0.** A row of a catalog's window is saved under its series (`OnlineIndex.download`: the file's name, the source; `joinSeries`
  if the import found none), comics only: an EPUB says its series itself. The source is recorded for every catalog, so automatic downloads, if on, count
  that series. Beside the 3D view, what is read online says "Online" (`SeriesPage.withOnline`); followed comics have no such collection
  (`FollowedShelf.beside3D`): the book is shown alone, and closing it goes back to the series. `FollowRules.leaving` = what the question of a catalog's removal counts.
  Panel after the last page: `downTo` ("down" as the reader sees it, from a wide button to the main one), and the focus goes to "Read" when the button
  it was on goes away (`lost`: by itself it landed on the cross).
- **A file that can't be found** (`FileMissingException`, or no access): `ReaderSession.instead` = the chapter to read online (`FollowStore.insteadOf`,
  `FollowRules.isInstead`), offered by `ErrorMessage`, never by itself. `ThorApp.readInstead`: the place goes to the chapter (`fileGone`), the chapter opens, and only
  then (`StreamReader.settled`: removing the open book would close it) the book leaves, if `goneForGood`: nothing of the reader's in it, and `Catalogs.surelyDeleted` (a
  download of ours, storage mounted, no file nor line of Android's left). In doubt it stays, and both keep the same place.
- **A catalog added again** has a new id: `Catalogs.remove` leaves a print of its address and user name (`gone_<id>`), `cameBack` gives the `src_` lines and the marks of
  automatic downloads to the new id. A release build has no `Log.i`: nothing about automatic downloads is in its log.
- A cover not found is asked for again once there is something new to ask with (`FollowStore.loadCover`). Card of a chapter: "Download" is only its icon when the words leave no
  room for the last button (`roomForActions`). Collection opened by the finger: the first press of the gamepad goes to the chapter it opened on.
- Seen on the emulator with a made-up Komga catalog, never on a Thor or with a real server. `FollowStore` itself has no test (it needs Room): its decisions are in `FollowRules`
  (`OnlineReadTest`: from one step to the next).

## Book info from the servers (T44, 6.1 and T45, 6.2)
- **Who wins**: typed by hand, the server, the file, the online lookup (`metadata/ServerInfo.kt`: `ServerInfo`, `ServerRules`, pure). `Book.serverFields` = the fields
  the server gave, `Book.rating` out of 5 (database 10). Whatever writes book info asks `Book.held(field)`, not `edited`. A slow writer (lookup, Edit info) reads
  the row again and goes through `ServerRules.keep` / `byHand`. "cover" in `serverFields` is never in a backup.
- **Reading**: `engine/CalibreServer.kt` (pure): addresses, `/ajax/books` and the description lines of Calibre and Calibre-Web. `Opds.Entry.details` has the rest;
  null for Suwayomi, folders and lists saved before 6.1 (`OnlineIndex.LIST_FORM`: fetched again once). `published` is the day a book was added at Calibre, its publication
  at Calibre-Web; year 101 is "no date"; Calibre's dates are in UTC (31 December, late = 1 January). `custom_column:` categories are no tags.
- **Asking** (`opds/ServerLookup.kt`, pure but for `ServerAsk`): Calibre by uuid, 25 at once, in the libraries its first page names; a bad answer is asked for again in
  halves. Others: search by title, and only the very same id is taken. Requests go through `Catalogs.asking`, closed when cancelled.
- **`opds/ServerUpdate.kt`** (`app.serverInfo`): `start(target)`, `cancel()`, `now`, `results`, `catalogOf(s)`, `clear()`; one update at a time, no timer. `stepFor` is the step
  of a download: `Importer.importFiles(server = …)` runs it before the online lookup, one minute at most, and its failure changes nothing for the book.
- **A new series**: `followingSeries` when all its books move; else the book is put on the shelves its old series was on (taken off again if the whole series followed)
  and the direction is copied.
- **A series that changes its name** goes through `ShelfStore.followingSeries` (never `AppDatabase.followingSeries`, but for a restore). `ShelfLogic.moved`: shelves and online series.
  `ShelfLogic.renamed` (all the books of the new name come from the old one, also one after the other since the app started): `SeriesThings.carry` copies the reading lists' link, the
  page settings and the pictures, never over what is there. `justCame`: a book added to a series already on a shelf, read online or set up takes nothing of it along
  (kept in memory: not after a restart). `byHand`: the reader's own change, where that doesn't count.
- **A series renamed on the server** is written whole or not at all: `BySeries` keeps what is to be written until all its books have been asked for (`Progress.held`). Cancelled, or the
  app closed before that, nothing of it has changed. Its books from two catalogs, updated one after the other with a restart between, are still two halves.
- **A restore** (`BackupStore`): a waiting book that comes takes no series along; nor does one here whose series the backup has too (`apartFromSeries`).
- **A name the app gives** to a book that comes (`ServerRules.inSeries`) is in `serverFields`, not `editedFields`, unless it was chosen in Series info. Books of 6.0 keep their mark.
- **A catalog removed**: its `file_` lines become `old_` (`OnlineLogic.leftRows`), which nothing reads until `cameBack` (`backRows`). As `file_`, they would let files be deleted.
- **"Remove finished"** needs the file's own `src_`; in a series its server gave it, the one it was downloaded from (`OnlineLogic.isChapterOf`).
- `End.UNREACHED`: no answer. `End.TROUBLE`: an error for an answer, said in its own words. Nowhere to search: "not checked", never "not found".
- **Limits**: a cover being saved when the minute is over, or whose book is removed during the lookup, stays in `covers/` (some dozens of KB, nothing cleans it). The sign-in goes to
  the catalog's host whatever the port (already so in 6.0). Backups made before 6.2 lack the download link. Catalogs removed before 6.1,
  or added again at another address, don't find their files.
- Not done: the series of Calibre-Web 0.6.25 and older (its catalog doesn't name them), custom columns. Never tried with a real server or on a Thor.
- **On screen**: `ui/ServerModel.kt` (pure: where it is offered, the texts of the count and the result, which row has "Cancel") and `ui/ServerUi.kt`: `ServerUpdateRow` (menus
  of a book, a stack and a followed series that has files), `ServerBadge` (`LibraryStatus`), `ServerResult` (gives the result to the library's notice), `ServerLineOr` (header of a
  collection), `CatalogUpdateButton`. The books and the known downloads are read off the screen's thread: once when a menu opens, and again in the tab when books come or go.
- `now` changes with every book: only the badge, the busy catalog's row and the header of a collection read it; the rest goes through `derivedStateOf`.
- The result waits in `now` until the library, or the collection it is about, is shown with nothing over it; whoever says it calls `clear()`. A whole catalog's also stays in
  `results`, for its row.
- `app.settingsToUpdate`: Settings opens on "Cancel" (`CatalogRow` takes the gamepad there). For a book or a series, "Cancel" is in the row of the first catalog its books come from.
- `EntryRow(under = true)`: the buttons under the name.
- Tests: `ServerInfoTest`, `ServerLookupTest`, `ServerModelTest`. `ServerUpdate` has none (it needs Room). The screens were never seen on a device.

### Send to Calibre (6.2)
- The book menu offers **Send to Calibre** for a linked book with edits the server can take. **Save and send…** in Edit info
  also works for the first edit. It waits for the write and reads the book again. Both entry points need a saved catalog and a unique UUID link.
- `app.serverSend` holds one preview. `SendPanel` opens over the library or collection. A toggles a field, X sends the selection
  and B cancels until the write starts. `SendModel` compares the original tags with the outgoing list, including tags too long for the app.
- `SendRules` compares the title, authors, series, number, genres, description and year. Empty values start unchecked.
  The preview warns about clearing a field and losing formatting. Covers, ratings and files stay out of the request.
- `ServerSend` reads the book again before writing. A change here or a conflict in Calibre brings back the preview.
  After the write it checks each selected field against a fresh copy. Only verified fields move from `editedFields` to `serverFields`
  if they still match the local edit. A lost reply never triggers a second write.
- `LibraryNotice` lists the fields when all selected changes are confirmed. It also says when both copies already agree.
  Conflicts and other results stay in the panel until Close.
- `BackupDownload` links a book to a catalog entry. Restore needs a unique match by file name and size and checks the catalog fingerprint.
  A link can wait for its catalog to come back. The backup leaves out passwords.
- Tests cover the engine in `ServerSendTest` and the preview and results in `SendModelTest`.

## Languages
- **Every text the reader sees is a resource**: `res/values/strings_*.xml`, one file per part (common, settings, edit, reader, library,
  online, series, import, sync, journal, backup). `strings.xml` has what is never translated (the app's name, the names of the
  languages). A comment above a text says what its arguments are, or how short it must stay. Never translated either: names of
  services, formats, genres, buttons of the gamepad, file names, the log.
- A new language: `values-xx/` with the same keys, `res/xml/locales_config.xml`, `AppLanguage.Choice`, `resourceConfigurations`
  (`app/build.gradle.kts`), and its own `language_tag`. `LanguagesTest` compares all of them with English (keys, arguments, length of the tiles,
  mode buttons and listening messages) and passes with English alone.
- **Off screen, a text is a `UiText`** (`UiText.kt`): the id and the arguments, read when shown (`read()`, or `read(app.words)` for the
  notifications). So a status, an error or a list that waits changes language too, and two equal ones are equal states. `ui`, `uiCount`,
  `plain` (a title, a name), `facts` ("a · b"), `percent`, `fileSize`. No text glued from two; a whole sentence per resource.
- **Errors**: `SaidException` (`said(R.string.x)`) has a sentence of ours; `Throwable.said` is null for the others, whose `message` is only
  shown after a sentence of ours (`why()`).
- What a catalog leaves unnamed is named when the feed is read (`Opds.Fallback`), in the language of that moment.
- "Recent updates" of the reading lists are kept as `TrackNote` (what happened, not how it is said); lines of older versions stay as they were.
- **The choice is Android's** (`LocaleManager.applicationLocales`, `AppLanguage`): no preference of ours, not in backups. Nothing restarts:
  `ThorApp.onConfigurationChanged` sets `locales`, and every window goes through `InAppLanguage`. The Presentations of the bottom
  screen need it: opened in an app with a language of its own, their context keeps the console's, although Compose's configuration
  already says the new one. **A new window needs `InAppLanguage` too.**
- `appLocale()` for dates and numbers; `AppLanguage.ofConsole` for what isn't the interface (voice, first day of the week);
  `Locale.ROOT` for keys, addresses and file names (`textLayoutId`: another language must not lay out the books again).
- Layout: interface texts wrap, only contents (titles, names) end in "…". A `HouseBadge` with a sentence has `maxLines = 4`. The names
  of the tabs show when they fit, measured (`LibraryFrame.tabNamesFit`). `WrappedStyle`: hyphens in German, phrases in Japanese.
- To look for a text left in English, or cut: make a `values-fr` of every text with odd letters and a third longer, in `src/debug`,
  and `adb shell cmd locale set-app-locales <app id> --locales fr`. Done for this step on the emulator, not kept.
- Tests read the English resources: `UiText.en`, `en(R.string.x)` (`EnglishWords.kt`).

## Where you were (T41, 6.5)

- Use the library date before saving the position. Wait for the page and the opening animation. Skip the first page, finished books, notebook jumps, errors and online reading without a download.
- Show the previous page in reading order or its last words and the two newest highlights. Load them locally after opening. The Screen setting starts on and travels with backups.
- Keep the card on the bottom screen until an action. In Top screen mode leave another app alone. A page turn goes through only when the card covers no page. B closes it and Start, Select or Menu opens the menu.
- Check on Thor in both book orientations and both single-screen modes. Try a held R1, a swipe on each screen, a sync jump, a chapter boundary, a right-to-left spread and an immediate reopen.

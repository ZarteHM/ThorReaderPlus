# Changelog

## Next

## 7.0

- Settings and the reader menu have larger labels and easier touch targets. In General, open the language, keyboard or new book mode row to see its choices. Press B to go back without changing the choice.
- Catalog titles can use two lines. On narrow screens, Read and Download sit below the title.
- The notebook leaves more room for notes. Export asks for a folder the first time, then lets you export again or change the folder.
- The Fluid background is darker and has less grain.

## 6.9

- Press Start or tap “…” in the library for the notebook and settings. Filters now sit beside the sort order.
- List cards show larger titles and an accent bar beside the reading percentage.
- Online groups catalogs under Sources, with counts and connection errors. Refresh and Downloads stay on the right on wide screens and are available in Sources on narrow screens.

## 6.8

- "Free this screen" on the reading controls hands that screen back; the reader menu brings them back.

- Read on one screen and use the other for touch controls. The controls turn with Top upright and fade to black after 15 seconds without a touch.
- Settings → General → Screen lets you free either screen for other apps. Both sets of controls start on.

## 6.7

- Top upright shows one page on the top screen with the console held sideways.
- Pinch pictures in continuous scroll or use X to cycle through Full width, Whole page and 2×. The book remembers the zoom.
- Either stick turns pages and scrolls while reading.
- Pinch text to preview a new size. The book changes size when you lift your fingers.

## 6.6

- **Fluid background**: a third choice in Settings, where the colours of the cover flow past each other without mixing. Gentle remains the default.
- Small fixes: a cover flow with only two books is centred; the journal no longer offers to clear an empty journal; the gamepad hints hide while you type, and in the notebook B says it closes the search; the "OK" key is less like the focus ring.
- Catalogs: descriptions keep their paragraphs; "Update from server" says why some books could not be checked, and "Remove" no longer moves while it runs; editing a catalog clears an old error, and a new name alone no longer needs the server.
- A chapter read online shows the cover of its series in the reader menu.

## 6.5

- Reopen a library book after 14 days to see where you left off. The bottom screen shows the last lines or page you read and up to two recent highlights. Press B or touch the card to close it.

## 6.4.3

- A series of a catalog is in order also when Calibre gives the same number to all its books: then by their titles.
- Removing a book from the library keeps its bookmarks and highlights in the notebook; they come back if you add the book again.

## 6.4.2

- On the Online shelf, the books of one series of a catalog (Calibre) now make one series: the "Series" filter shows them, and opening one lists its books by number.

## 6.4.1

- **Comic series are stacked**: comics that have the same series name are one tile, as manga and books are. It opens the series'
  collection, in the order of their numbers. Nothing is looked up online for them.

## 6.4

### Notebook
- **The highlights, notes and bookmarks of all your books in one place**: the new **Notebook** button of the library, beside Settings.
  They are grouped by book, the one you marked last first. Choose Highlights, Bookmarks or All, and search the words, the notes, the titles
  and the authors, without minding accents.
- **A** goes to the passage, even far into a long book. **B** first goes back to where you were reading. When you close the book, the
  notebook is as you left it.
- A long text is cut after 3 lines: **X**, "Show all" or a long press shows the rest.
- The notes of a book whose file has gone stay in the notebook.
- **Export** writes one Markdown file per book in a folder you choose, for Obsidian for example. Export again and the app only
  replaces its own files. What you add below their last line is kept. No file is ever deleted.
- These files are not added to the library as books, even in a watched folder.

### Catalogs
- **Edit a catalog**: Settings → Catalogs → **Edit** changes its name, its address or its sign-in, without removing it. Downloaded books,
  followed series, places and automatic downloads stay. It is checked first; if that fails, nothing changes.
- An empty password keeps the saved one. If the server, its port or http / https changes, the password must be typed again:
  the saved one is never sent to another server.

## 6.3

### Automatic backup
- **Settings → Backup → Automatic backup**: choose a folder, and the app saves a backup there by itself, at most once a day, while the app
  is open and no book is. Nothing is written when nothing has changed.
- The 5 latest copies are kept. The app only ever deletes copies it wrote itself, and never one with at least twice as many books as the new one.
- When it can't be done (card removed, no space left), Settings and the library say so. The copies already there stay.
- The file is not encrypted. After reinstalling the app, choose the folder again: the older copies are still in it.

### The voice that reads
- **Choose the speech engine and the voice in the app**: in the reader menu, **Voice**. Choosing one lets you hear it. Voices that need the
  internet say so.
- Fixed: "No speech engine" although one was installed from the Play Store. Android ignored it when no default engine was set.
- Without any engine, the app says what to install and opens the Play Store.

## 6.2

- **Send to Calibre** lets you send changes you made in Edit info back to the Calibre content server you downloaded the book from.
  Open the book menu or choose **Save and send…** in Edit info. Compare the two copies and choose which fields to send.
  The preview warns you about tags you would remove, formatting you would lose and fields you would clear.
- The app checks for changes before sending and reads the book details back afterwards. Only fields confirmed in Calibre
  follow future updates from the server. Your other edits stay on this device.
- **Backups** now keep the link between a downloaded book and its catalog. Restore reconnects them when it can identify both.
  You may need to sign in again.
- A Calibre server with user accounts on plain http, with its default settings, can be added again: signing in no longer ends with
  "HTTP 400".
- New CBZ and CBR downloads from OPDS catalogs keep the author separate from the library title when the file has no title.

## 6.1

### Book info from your server
- A book **downloaded from a catalog** takes the info the catalog has: title, authors, series and number, tags, year and summary. **Calibre** also
  gives the publisher. Calibre, Calibre-Web and Komga are read this way; other servers give what they name.
- What you typed in **Edit info** always stays. Then comes the server, then the file, and the online lookup only fills what is still empty.
- What the server doesn't say never empties anything.
- A book without a cover, or with a very small one, takes the server's. A cover you picked is never replaced.
- The summary of a Calibre book no longer starts with its rating, tags and series.
- When a whole series gets another name, its shelves, its link to AniList / MyAnimeList (**Not tracked** too), its page settings and its pictures
  follow. This is also true when you rename it yourself.
- **Update from server** on one book also takes the server's cover if it is another one. A cover you picked stays.
- A catalog removed, then added again, finds the books you downloaded from it: they can be updated.
- "Remove finished" only removes files that were downloaded as part of a series.
- Fixed: a book that has just come no longer renames a series you read online, or moves its shelves.
- Fixed: saving **Edit info** no longer undoes what the online lookup found while it was open.
- Fixed: a restored book no longer renames a series you read online that has the name written in its file.
- Backups remember which info came from the server. Older backups can still be restored.
- **Update from server** asks the server again: in the menu (X) of a book or a series, or for a whole catalog in **Settings → Catalogs**. You can go
  on reading meanwhile. The library shows how far it is; press that to find **Cancel**. What is already updated stays.
- At the end the library says what was updated, what was up to date already and what was not found.
- **Edit info** says which catalog the info comes from, and shows the server's rating.

## 6.0

### A number of its own
- Thor Reader+ now counts its versions by itself: 6.0 comes after 0.3.1-plus.25. It installs over it, and your library stays.

### Series read online, in your library
- Read a chapter or a book from a catalog, and its series joins your **library**, with its cover and your place. A small **cloud** means
  it is read from the catalog. If you have files of the series too, it is one entry.
- **Add to library** puts a series there before you read it. Nothing is downloaded.
- **Read** is now beside **Download**: on the Online shelf and its card, in a series' collection, on the card of a book, and after
  the last page. A catalog that can't send pages, like Calibre, only has Download.
- After the last page, the next chapter is the one of your library: a file if you have it, else online. Nothing opens without a press.
- "212 ch. · +3": three chapters came since you last opened the series.
- A series' collection has files and online chapters in one order. X on a chapter: Read, Download, Mark as read.
- **Filters (Y)** has **Where**: on this console, or online.
- **Without a network**, what is online is grey and your files can still be read.
- **Download** a chapter you began online: the file opens at the same page (an EPUB only knows if you finished it).
- X on the series: **Remove from library**, or **Remove online chapters** if it has files. Before a catalog is removed, the app says
  how many series leave with it (one that has files stays), and that your places in what you read online are forgotten.
- "Remove finished" never removes a file you only read online.
- A chapter **downloaded from a catalog's window** joins its series with its number, even if the catalog only calls it "Chapter 5".
- **Backups** have these series too, without any password.
- **The file of a chapter is gone?** The message now has **Read online** (A): it opens at your page. The book leaves the library only if its file was
  downloaded by the app, is surely deleted, and has no bookmark, note, shelf or cover of yours. With a memory card taken out, nothing is forgotten.
- A catalog removed, then added again, goes on with the automatic downloads of its series.

## 0.3.1-plus.25

### A better keyboard
- The keys follow the language of the app: AZERTY in French, QWERTZ in German, and so on. The globe, or **Settings → General →
  Keyboard**, picks another layout. Select goes to QWERTY and back.
- **Accents**: hold a key, slide to the letter you want, let go. With the gamepad, hold A, or press Y to change the letter just typed.
- **Japanese**: type in romaji, it becomes hiragana or katakana. There is no kanji: paste it, or search with the part in kana.
  Server addresses, user names and tokens start in Latin letters.
- Bigger keys, a digit row, a bubble over the key pressed, and two thumbs can type at once.
- Slide on the space bar to move the cursor. Hold delete to go faster, then word by word. **Clear** can be undone.
- Every gamepad button has a use, shown on the keys: L2 capitals, R2 symbols, X space, L1 / R1 cursor, B delete, Start OK.
- Notes start their sentences with a capital and can have several lines.
- **Search in a book** uses this same keyboard, and goes to the first place found.
- In Bottom screen mode the keyboard takes a little more than half of the screen. Hold a key of the first row for its accents; its digit is at the end of the same bar.

### Search
- Accents don't matter any more in the library, online and in reading lists: "etoile" finds "Étoile".

## 0.3.1-plus.24

### The language of the app
- **Settings → General → Language**, at the very top: the app can have another language than the console. It changes at once, on both
  screens; the page, the listening and the downloads go on. The choice is Android's own, so it is also in Android's settings of the app.
- **System default** follows the console, and says which language that is. A console in a language the app doesn't have gets English.
- Dates, hours (12 / 24), decimals and the names of days follow the language. The calendar still starts on the day your region does,
  and the voice still reads in the language of the book, else in the one of the console.
- Texts that were cut can now take a second line: buttons, menu rows, gamepad help, why a download failed.
- Clearer messages when a catalog, a file or a reading list has a problem. Percentages are written "38%", and counts say
  "1 book" or "3 books".

## 0.3.1-plus.23

- A password-protected CBR (RAR4 or RAR5) says so, when you add it and when you open it. It is no longer added without a cover.
- What an import ends with (books added or not, and why) can be read in full: it wraps instead of being cut.

### Reading a chapter without downloading it
- **Read** in the catalog window, next to Download: a chapter or book that the catalog gives page by page (Suwayomi, Komga,
  Kavita) opens at once. It isn't added to the library, and nothing goes to Download/Thor Reader. In a Suwayomi series,
  open the chapter first.
- The page on screen comes first, then the next two. The others are asked for as you go. The pages are deleted when you close the chapter.
- A page that doesn't come says why. **Try again**, or A, asks for it again; the pages you already have can still be read.
- Past the last page, **Next: Chapter 13** reads on, from the list you came from. If the library has that chapter, its file opens.
- Closing goes back to the catalog window, on the chapter you read. The chapter opens again where you left it, and the
  right-to-left setting is kept for the online series. Removing the catalog forgets both.
- The time and pages count in the reading journal. Bookmarks, Contents, Trim borders and Split wide pages need the whole
  file, so they aren't in the menu.
- Progress sync and reading lists aren't told, and the app asks Suwayomi not to change its reading progress.

## 0.3.1-plus.22

### Listening to any book
- Books without audio of their own can now be read aloud too, by Android's voice: press **X**, or **Listen** in the reader menu.
  EPUB, MOBI, FB2, TXT, DOCX and the other text books; not PDF or comics. EPUBs that come with their audio keep it.
- Everything else is as for read-aloud EPUBs: the same bar and buttons, the sentence marked, pages that turn by themselves, the
  speed, the sleep timer, headphone buttons, and it goes on with the screens off. X starts again where you stopped.
- A pause starts the sentence again. The sleep timer lets the voice finish its sentence, without a fade.
- The voice speaks the language of the book. If that isn't the one of the console, **Voice language** (reader menu → Reading) lets
  you choose, for each book. **Voice settings** opens Android's own page, where the engine and the voice are chosen.
- A voice on the console is preferred to one that needs the internet. When the voice is missing, the bar says so; touch it or
  press A to open the right settings.

### Your own shelves
- Put books and whole series on shelves of your own ("To read this summer", "Lent"). They are in the sort menu: **Group by →
  Shelf**, in the Library and Completed tabs.
- **Add to shelf** is in the menu of a book (hold it, or press X), and a series in the library now has a menu too, with
  **Open series** and **Add to shelf**. A book of a series can be put alone, or with the **Whole series**: volumes added
  later are then on the shelf too.
- **New shelf** is at the end of the list. Hold a shelf, touch its **…** or press X to rename or delete it. Deleting a shelf
  never removes a book, its place or its marks.
- When a book's file goes missing from a watched folder, its shelves wait for it and come back with it.
- When a series gets another name (by hand, from the online lookup or a restore), it stays on its shelves.
- **Remove finished** keeps a book that you put on a shelf by itself. Volumes on a shelf only with their series are still removed.
- Shelves are kept in backups. A restore adds to your shelves and takes nothing off them. Older backups can still be restored.
- The help line now calls LB / RB **Tabs**.

### A reading journal you can see
- **Settings → Journal** now shows how many days in a row you have read, and your longest run. A day counts from 1 minute, one page
  or a finished book; until you have read today, the run of yesterday is kept.
- A calendar, month by month: the lighter a day, the longer you read, and a dot marks a finished book. Touch a day, or go to it
  with the d-pad, for its time, its pages and its books.
- Your year: time, pages, finished books, days read, a bar for each month, the best month, the longest run and the book you spent
  the most time on. The years before are there too.
- It is all made from the journal you already have. The day-by-day list of the last 7 days is replaced by the calendar, and
  the list of finished books is now the one of the year.
- Listening counts as reading time, also with the screens off. A book that you only opened isn't listed.
- A day after today, from when the clock was wrong, is no longer counted.

## 0.3.1-plus.21

### Highlights, notes and looking words up
- Books: hold a finger on a word, then let go: it is chosen, and a small bar opens: **Highlight**, **Note**, **Look up**,
  **Copy**. Keep holding and slide, or pull the two handles, to take more words. Holding for 2 seconds still opens the menu.
- Gamepad: **Y** starts on the page (or **Select text** in the reader menu), the d-pad goes from word to word, L1 / R1 take
  fewer or more words, A opens the bar, B closes.
- Highlights stay on their words when you change the text size, the font or the reading mode. Two that overlap become one,
  and their notes are kept.
- **Note**: written with the keyboard of the bottom screen. If it can't be saved, the app says so and lets you try again.
- Touch a highlight to change its note or remove it (with **Undo**). They are also in the **Marks** list, with a pencil for
  the note, and in the backups.
- **Look up** gives the chosen words to a dictionary or translation app that you pick. Nothing is sent before you pick one.
- Not for comics, manga and PDF.

### Several bookmarks, chapters and small pages
- A book can have as many bookmarks as you like. The bookmark you already had is kept.
- **Contents** in the reader menu, now there for every book, opens a panel on the bottom screen: **Chapters**, **Marks** and
  **Pages** (every page in small, right to left for manga). Touch a place to go to it; B, or **Back to page**, returns.
- The list of marks shows the first words of the page (a small picture for comics and PDF). A removed mark can be brought
  back for 6 seconds with **Undo**.
- **Marks (N)** in the reader menu, in the place of "Go to bookmark", opens the same panel.
- Gamepad: L1 / R1 change tab, L2 / R2 scroll, A goes there, X removes a mark, B closes.
- All of a book's bookmarks are kept in backups. Older backups can still be restored.

### Fixed
- Restoring an older backup no longer replaces what waits for a missing file: both are put together.
- Finished books are no longer removed automatically when they have bookmarks or highlights. When a book's file is missing, its
  marks wait for it and come back with it.
- Closing the lid or leaving the app no longer replaces the bookmark you set yourself, and coming back no longer removes it.
- The warm filter also covers the panel of a note or a web link, so it is no longer whiter than the page in the evening.
- Bottom screen with one page, or in continuous scroll: a long note shows more lines. The panel is as wide as the screen, with
  its buttons beside the title. It still never covers the number you touched.
- Text of a right-to-left book: the alignment called "Left" is now **Right** there, the side the text really goes to.

## 0.3.1-plus.20

### Notes and links in books
- EPUB: touch the number of a note to read it without leaving the page: on the other screen in the Book modes, beside the
  text in the others. A touch beside it, or B, closes it. Long notes scroll.
- Other links, like the ones of a contents page, go to their place. B, or **Back to page**, returns as long as you
  haven't turned a page.
- Gamepad: **A** opens the first note or link of the page, the d-pad goes from one to the next, A again goes to it.
- Web links are never opened: their address is shown, and can be copied.
- Looking at a note this way doesn't move your place in the book, on this device or on the others.

### Text of a book
- Books: choose the **Font** (the book's own, Serif, Sans), the **Line spacing** and the **Alignment**, for each book. A book
  you don't change looks as before.
- The "Text size" tile of the reader menu is now **Text**: sizes, font, line spacing, alignment and margins together. It opens
  at the bottom of the screen, so you see the page change as you choose. L1 / R1 turn the page meanwhile.
- **Use the book's style** goes back to the publisher's look; the size and margins stay.
- Trying sizes, fonts or margins one after the other no longer moves you back in the book.
- Kept in backups. Books that set their look word by word in their own pages may not change.

### Borders and colours
- Manga, comics and PDF: **Trim borders** cuts the empty edge of the pages, so the drawing is bigger. It is for the whole
  series. Only plain white or black edges are cut, 15 % of a side at most; page numbers are kept.
- Two pages side by side are cut alike, so they keep the same size. A drawing across two pages is never cut at the fold.
- **Contrast** (Off, Low, Medium, High) for pale scans, for the whole series.
- **Warm filter** (Off, Low, Medium, High) for the evening, in every book. Night keeps its pure black.
- Manga, comics and PDF: these are in the new **Picture** tile of the reader menu. Books: the warm filter is in
  **Page theme**, which now opens at the bottom of the screen, so you see the page change as you choose.
- Saved pages keep the colours of the file. Kept in backups. All off at first: nothing changes until you choose.
- Manga, comics and PDF without chapters no longer show an empty **Contents** tile.

### Fixed
- **Read again** on the card of a finished book, or in its collection, starts from the first page, like the same button at
  the end of a volume. The book stays finished. A touch on its cover still opens it where you left it.
- A catalog you have just added is known at once: the panel after the last page offers its next volume without opening the
  Online shelf first.
- When a download or a catalog fails, the message no longer says "Try again later" beside a button that tries again.
- After a backup is restored, the bottom screen shows the book card instead of Android's home screen.
- Read-aloud: the time left of the sleep timer stays readable when the listening bar dims, on Paper, Sepia and Night.
- Reader menu: closing it with B no longer stops the listening or closes the search.

## 0.3.1-plus.19

### Next in series
- At the end of a manga, comic or book of a series, try to go past the last page: a panel offers the next one. **Read** or
  **Continue** opens it; **Download** gets it from your catalog, with its progress, then **Read**. Nothing opens or
  downloads by itself.
- A missing volume is named, and you can go on with the one after it.
- The panel shows on the side of the next page, in the four reading modes, panel by panel and in continuous scroll. B, or a
  touch beside it, stays on the page. A button held down never opens it.
- When nothing is known to follow, the last page works as before. The same when it isn't sure: comics with an annual or a
  number like 5.1 in the way, chapters that may be in the volume you have just read.
- Comics: a download is offered only if the series comes from your catalog, or was linked to it in Series info.

### Sleep timer (read-aloud EPUBs)
- Stop listening after 15, 30, 45 or 60 minutes, or at the end of the chapter: touch the speed on the listening bar, or
  open the reader menu while listening. The time left shows under the speed.
- Only the time listened to counts. The sound fades out over the last 10 seconds, then pauses. Play starts again from the
  sentence the fade started on, with the same length; from the next chapter if this one was heard to
  its end. Stopping the listening turns the timer off.

### First page alone
- Comics and PDF: **First page alone** (reader menu → More) shows page 1 on its own, then 2-3, 4-5... Turn it on if the
  double pages of a manga scanned page by page are split over two views. Off by default, kept for the whole series and in
  backups.
- Switching between reading modes in a comic or PDF and back returns to the same pages.
- Reading journal: a blank page beside a real one no longer counts as a page read.

## Thor Reader+ up to 0.3.1-plus.18 (released)

### New icon
- A page that curls over the colours of a cover. It also follows Android's themed icons.

### Fixed
- **Catalogs**: a web page or a broken file sent in place of a book is refused, with the reason; before, it was added as an
  empty book. The "Download" button becomes "In library" as soon as the book is there.
- **Comics with the wrong ending** (a CBZ that is really a RAR, for example) are opened as what they are.
- **Reading lists**: the app opens again after signing in, even if it was closed meanwhile.
- **Settings** with the gamepad: right goes to the first button of the tab, not to one further down.
- **Edit info**: empty fields look empty, and a number or a year that isn't one no longer erases the one that was there.
- The ring around "Try again" is no longer cut.

### Search in a book
- **Search** in the reader menu of an EPUB finds words anywhere in the book. Capitals and accents don't matter. The places
  show with the words around them, their chapter and about which page.
- Choose one: it is marked on the page. Y / X go to the place before / after, B closes the search, and "Back to page"
  returns to where you were reading.

### Backup
- A backup also keeps where you stopped listening in a read-aloud EPUB.

### Read-aloud EPUBs
- EPUB 3 books that come with their audio (Media Overlays) can be listened to: press X, or **Listen** in the reader
  menu. The sentence being read is marked, and the pages and chapters follow by themselves.
- A plays or pauses, Y / X go to the sentence before / after, B stops. Touch a sentence to hear it from there. Speed
  from 0.75× to 2×.
- It goes on with the screens off, with Android's media controls, and starts again where you stopped.
- Books read word by word: Y / X go back and on by about 5 seconds.
- Other books don't change.

### Page theme
- Continuous scroll: books now use the page theme (Paper, Sepia, Night). They were always black on white.

### Updates
- A pop-up tells you when there is a new version as the app opens, with what's new. **Download** starts it, **Later** hides
  it for 7 days, B closes it until the next start.
- The app looks for a new version once an hour at most when it opens or comes back, instead of once a day.

### Fixes
- Book info: a wrong ISBN inside a file gave the book another book's summary and year. The title or the author must now
  match too.
- **Refresh info** and choosing another match also replace the summary and genres that came from the earlier match. Those of
  the file, and the ones you typed, stay.
- Reader menu: opened with **Start** right after touching a page, it was scrolled down, with "Return to reading" and the
  gamepad's ring out of sight.
- Library: the "finished" mark shows on white covers too, and the ring no longer touches the title under a cover.
- Bottom screen: the volumes missing after your last one show in the card's row, like those before your first one. They
  only came once the series' collection had been opened. Rest on a series for a moment: the app looks up how many there are.
- Manga series: Wikipedia often refused the app's questions ("HTTP 429"), so volumes lacked their chapters. The app now
  asks for several pages at once, searches only when it has to, and waits when a site asks it to. If
  one still doesn't answer, opening the series again asks it again, without restarting the app.

### Missing volumes
- The volumes after your last one show for many more manga: when Wikipedia has no list, or a shorter one, the number of
  volumes comes from AniList (finished series) or MangaUpdates (running ones). No catalog needed.
- A series under its French name (or another one AniList knows) is found too.
- The count is that of the first edition, in Japan: some volumes may not be out in your language, and a reissue in fewer,
  thicker volumes shows too many missing.

### Reading journal
- **Settings → Journal**, a new tab: time read, pages and finished books (today, last 7 days, this
  month, all time). It stays on the console and is part of backups. It can be switched off or cleared.

### Panel by panel
- Comics and PDF: press X (or "Panels" in the reader menu) to read one panel at a time, large on the
  top screen, with the whole page and the panel marked on the bottom one. A or the d-pad go on, B
  goes back to whole pages. Hold the Thor normally: from the Book or Bottom screen modes the
  screens switch over while panels are on, and back afterwards.
- Panels are found by the plain strips between them; a page with slanted or overlapping panels is
  shown whole.

### Calibre
- Calibre's default sign-in (Digest) works: nothing to change in Calibre's preferences.
- The server's address is enough (`http://192.168.1.20:8080`): `/opds` is added for you.
- Book series: the card of a book says which come next in your Calibre and downloads them; the series'
  collection offers the ones your library doesn't have.

### Backup
- **Settings → Backup**, a new tab: save your places, bookmarks, series, book info, your own covers and
  settings to one file, and restore it after removing the app or on another console.
- Not in the file: your book files, passwords and sign-ins, and what follows the host in a catalog's
  address. The file is not encrypted: it holds book titles, folder names and catalog hosts.
- After a restore, give access to your folders again: each book found takes back its place and details.

### Fixes
- The colours no longer stay on the same book ("From cover": buttons, halo, background). It could happen
  when two copies of the app were open, one over the other.
- The app's icon no longer opens a second copy over the first one, for example after closing a book read on
  the bottom screen.
- Online: a cover the server refused at first now shows on the shelf as soon as another part of the
  app has loaded it. The shelf also asks for its missing covers once more when you come back to the app
  or close a series' page.

### Updates from the app
- Thor Reader+ can look for its own new versions on GitHub, download one and hand it to Android to
  install. A row over the books says so ("Update available"); **Later** hides it for 7 days.
- **Settings → About**, a new tab: check now, download, install, what's new in the version, and the
  switch "Check when the app opens". The credits and "Show tutorial again" moved there from General.
- It looks when the app opens or comes back, not while reading, once a day at most, and never in the
  background. It can be turned off. Nothing is downloaded or installed unless you ask.
- The file is checked before installing: checksum, app, newer version, same signature. Your reading
  place is saved first. Android always asks you before it installs; the app closes then: open it again.

### Look (Aurora redesign, part 1: colours and focus)
- One set of colour, text, size and motion tokens for the whole app; no more hand-picked greys.
- The gamepad focus is a white ring with a dark edge (it shows on white covers too), no longer
  the theme colour; a tap shows a light press instead of the ripple.
- Chosen chips (On / Off, filters, choices) are white with black text; the theme colour is kept
  for the main button of each screen.
- Green "done" marks and coloured series statuses are now white / grey.

### Look (Aurora redesign, part 2: icons)
- The app's own set of 37 line icons replaces the emoji and text signs on buttons, chips and marks.
  Buttons with only an icon have a spoken name for screen readers.
- The library's view button shows the current view (List, Grid, Cover flow), no longer the next one.
- New battery icon in the reading menu; a full battery fills it completely.
- Fixed: the library search drew a tight outline that could cut the first letter; the whole search
  pill is outlined while you type.

### Look (Aurora redesign, part 3: colours from the covers)
- **Theme colour "From cover"** (Settings → General), the default on a new install: the main
  buttons and progress take the colour of the book you're on (gamepad focus, Inspect, or the open
  book). Always readable: a black and white cover gives white, a cover with no clear colour Orange.
- If you had already picked a theme colour, it stays; choose "From cover" to try the new one.
- The colours are worked out in the background and saved, once per cover.

### Look (Aurora redesign, part 4: aurora and glass)
- The library's background shows the colours of the book you're on: three soft lights on black, the
  brightest at the top right. They fade to the next book's colours.
- **Background** (Settings → Animations): *Gentle* (default) drifts for about 20 seconds after you
  pick another book, then stays still; *Still* never moves. It also stops for a pop-up, typing,
  Inspect, an open book, the screen saver and when the app is hidden, and stays still on a low
  battery or when Android's animations are off.
- Pop-ups, Settings and the reading menu are frosted glass. Over the library they are fully opaque:
  nothing behind shows through (a book's menu let the text under it show). Over a Paper or Sepia
  page the reading menu is warm grey, else dark with a little of the book's colours.
- Small text in the theme colour is lightened when it wouldn't read on the new background.
- Fixed: the bookmark colours ran off the edge in the narrow modes; they go on two lines.

### Look (Aurora redesign, part 5: the library)
- New top bar: tabs with icons on the left, round buttons on the right (search, filters with how many
  are on, view, add, settings). It takes two lines on a narrow screen.
- One **sort chip** replaces the row of eight labels. Its menu has the four sorts and the four
  groups; pick the current one again to turn the order round.
- **Cover flow**: the title, volume, author and progress of the book you're on are shown under it.
  It keeps the focused book in the middle.
- **Grid**: every cover has the same 2:3 shape, with its title and a thin progress line. A series
  shows how many volumes or chapters it has; a finished book has a white check.
- **List**: smaller rows with the progress on the right. A book's menu opens with its "..."
  button, by holding it, or with X (it replaces the mode button on each row).
- A gamepad help line at the bottom, only while you use the gamepad. It shows only what works on what
  you're on.
- The focused cover grows a little, with a white ring and a halo around it that nothing cuts.
- Fixed: closing a series (or any pop-up) with B put the gamepad back on the sort row. It now goes
  back to what opened it, to the book you just closed, or to the next book when one is removed.
- Opening and closing a book no longer squeezes a cover that isn't 2:3.
- Sorting, searching and stacking a big library no longer hold up the screen.

### Look (Aurora redesign, part 6: the book card and Inspect)
- **The bottom screen shows the book you're on** in the library: cover, title, author, year, pages,
  format, progress, and one button to read or go on. Under it, the volumes of its series (read,
  current, missing), or the description. Tap a volume to inspect it, a gap to open the collection.
- It only answers to touch: the gamepad stays in the library. It goes black after 45 seconds without
  input, and it is gone while you read in the Top screen mode and when the app is hidden.
- **Book details on the bottom screen** (Settings → Library, on by default): turn it off to leave the
  bottom screen free. If another app takes the bottom screen, the card stays away; a round "i" button
  at the top of the library brings it back.
- The card's buttons are off while Settings or Edit info is open, so nothing you typed is lost.
- Inspect's details use the same card, with **Read**, **Reset view** and **Close**, their gamepad
  buttons, and a full help line (it only named Y and B before).

### Look (Aurora redesign, part 7: the reading menu)
- New reading menu: the two main buttons, the book with how far you are, the page slider, then quick
  **tiles** (Bookmark, Go to page, Contents, Save page, Page theme, Text size, Mode, Pages / Scroll). A
  tile shows its current value; its choices open right under the tiles, one at a time.
- **B closes what is open first** (number pad, chapters, colours...), then the menu.
- **Swap screens** is in the menu too, for comics in the Book modes.
- The page slider shows where the chapters start and works with the gamepad: left / right for one step,
  LB / RB for ten. Next to it, buttons to the previous and next chapter. It is off while the book is
  still being laid out.
- **One page number everywhere**: the menu counted screens ("Page 2 of 90") and the slider pages
  ("Page 3 of 176"). Both now show the page. While a book is still being laid out they show a
  percentage, not a made-up number.
- The page behind the menu is a little less dark; the slider opened from the page number is glass.
- Fixed: the hue slider of the bookmark colour ignored how the Thor is held in the Book modes.
- Fixed: letting go of a held page button always stops the pages. They could go on to the end of the
  book when the menu was opened with the button held. Opening the menu now stops them too.
- The page itself, its gestures and its buttons have not changed.

### Look (Aurora redesign, part 8: pop-ups and keyboard)
- **A book's menu** has an icon for each action and the four reading modes side by side. It fits on the
  screen without scrolling, so "Mark as completed" is no longer hidden under the edge.
- "Remove from library" still asks first: the gamepad is now put on "Cancel", and B goes back to the menu.
- **Filters, Edit info, Series info, Choose the right match, Add author / series**: the title and a round
  Close button stay at the top, the main buttons at the bottom, whatever the length of the list. The
  library behind is less dark (40 %).
- With the gamepad, a pop-up opens with the white ring already on something harmless. If the button you
  were on goes away, the ring comes back inside the pop-up.
- Fixed: a pop-up opened over another one (Edit info over a series, Series info over a catalog) never
  got the gamepad. It does now, and closing it goes back to the button that opened it.
- Fixed: B in "Choose the right match" acted on the library behind. It closes the window.
- Fixed: in "Choose the right match", a double press on "None of these" could also dismiss the next book, and
  results that came late could be offered for the wrong book. Each new book starts on its search field.
- Fixed: a double tap on "Remove from library" could remove the book without asking. A double press no longer
  answers the next question of Add author / series either, nor types "1" in the name.
- Filters: "Done" shows the Y button while you use the gamepad.
- **Keyboard**: plain black, the field's name and your text in a strip at the top that follows the cursor,
  and the gamepad's key in solid white. That key hides while you type with a finger; the first gamepad
  button only shows it again.
- The gamepad help line shows only what works while a small menu or "Hide?" is open.
- Small red text (warnings, "Remove") is easier to read on glass.
- Small menus turn with the library in the Book modes.

### Look (Aurora redesign, part 9: Settings)
- **Settings** fill the screen: the six tabs, with icons, are a column on the left, or a row at the top that
  scrolls sideways on a narrow screen. The open tab is light grey, no longer in the theme colour.
- On / Off settings are switches: press anywhere on the row. Choices are glass segments that go on more lines
  when they don't fit. The reading menu's "Reading" and "More" have the same rows.
- The chosen theme or bookmark colour has a check; the white ring only shows where the gamepad is.
- **Remove** (a catalog), **Sign out** (Sync), **Disconnect** (reading lists) and **Unhide all** ask first, in their
  place, with the gamepad on "Cancel". A double press no longer reaches the row that moves up.
- **B** closes one thing at a time: a question, the "Add a catalog" form (what you typed is kept until you leave
  the tab) or a list's search, then Settings. A tap beside the sheet no longer closes it.
- In the Bottom screen mode the sheet moves to the upper half while you type, so the keyboard doesn't cover it.
- Changing Background between Gentle and Still glides instead of jumping, and its help says when you'll see it.
- Every setting is still there, with the value you chose.

Nineteen pull requests from ZarteHM, merged after a full review (the review fixes are listed at
the end).

### Look (Aurora redesign, part 10: series and collections)
- **A series' collection** is a grid of its volumes, like the library's. The volume you are at has an edge in the
  theme colour, and one main button goes on with it ("Continue · Vol. 3"). It replaces the "Cover flow" and "List"
  views and their "Read" button on every row.
- **A reads** a volume; a tap opens it in Inspect, as before. Its menu is on the small "⋯" on its cover, on X, or by
  holding it. Novels have their title under the cover.
- **Missing volumes** take one row per run: "Vol. 4–24 · Not in your library". Open the row to see them one by one. If
  a catalog has them, the row's button downloads the run, or one alone.
- "Earlier volumes (4)" folds the ones before your first volume.
- **Download all** still gets what the catalog has and you don't, but nothing twice: not the chapters of a volume you
  have, not a volume and its chapters, not two files with the same title. Those can still be picked one by one. A
  chapter that one group titles "Chapter 5" and another "Chapter 5: Name" counts as one chapter when the catalog lists
  them together; with other titles for the same number it can't tell, and keeps them all. It
  waits for the list of the series' chapters (10 seconds at most); if none is found, it can't tell which volume a
  chapter is in, and counts them all.
- Files with the same number but another title ("[Season 1] Ep. 1", "[Season 2] Ep. 1") are different chapters. When
  you have downloaded one, the other stays in the list.
- A catalog that can't be reached says so, with "Try again".
- **Series info** opens from the collection too.
- Inspect on a volume shows the same page, turned the right way in the Book modes. Tapping another volume no longer
  scrolls the list back.
- B in Inspect goes back to the collection it was opened from, on that volume. Closing the collection goes back to the
  series in the library.
- The gamepad starts on the volume you are at. A double press on a series no longer opens a book, and when a volume or
  a button goes away, the gamepad goes on beside it.
- The library, the card on the bottom screen, the collection and Inspect always agree on the volume you are at, also
  with two files of the same volume.
- Two files of the same volume both show. Finished volumes have the white check, no longer gold text.

### Look (Aurora redesign, part 11: Online and downloads)
- **The Online shelf** looks like the library: the same grid and rows, quick filters in the second line ("All 312",
  "Series", "Books", "Not in library", your catalogs if you have more than one), "3 in library" on a cover, a check when
  you have it all, and a ring while it downloads.
- **The bottom screen** shows the card of the online series or book with the focus: what you have of it, "Download all
  (6)" for the rest or "Open in library", and "Series info". "Download all" asks first ("Download 6"), and gets the
  same files as in the series' collection. The card asks nothing but the catalog: for a series you have books of and
  whose list of volumes isn't known yet, it has "Open in library", and the collection looks the list up as before.
  A catalog that doesn't answer isn't asked again at each series: "Try again", "Refresh" or the network coming back does.
- **X, holding, or "⋯"** opens an item's menu: open the series, open it in the library, Series info, download. A book
  you don't have no longer downloads on the first press on its cover: its menu opens, with the gamepad on "Cancel". A
  book you have opens in Inspect.
- **Offline**, the shelf says so and shows what was found last time. A catalog that can't be reached has its own row.
  Both have "Try again". A refresh no longer empties the list while it runs.
- **A catalog** opens in a sheet over the whole library, with where you are in it at the top. Going up a folder is
  instant, and the gamepad is back on the folder you came from; in a new folder it starts on the first row. "Load more"
  goes on from the first new row. Press a book to read its description. A tap outside no longer closes it.
- **Inside a series** of Suwayomi, Calibre or Calibre-Web, a catalog lists volumes and chapters first to last, by number
  (1, 2, 10, 10.5, 11); Suwayomi sent the newest first. The whole series is read before it shows, so a long one takes a
  little longer to open: "Loading… 300 so far". What has no number is at the end, and so are extras and side stories.
  If the connection stops halfway, a line at the top says that only part of the series is here, with "Try again".
  Other folders and searches keep the server's order.
- **What comes next** on the bottom screen: when a catalog has more of the series, the card of a book in your library
  says so, "Next: Vol. 3–4, 7–9", "5 files on Komga", with a button to download them. It counts from the book shown, and
  asks first for more than one file. It asks your catalog only, once you stay on a book. If it can't tell which chapters
  you already have in your volumes, it says so and has "Open series" instead. Series of a Calibre catalog aren't found yet.
- **"Open series"** in a book's menu (X) opens its series, also when you have only one book of it: with the gamepad, the
  next volumes are one press down.
- **Downloads**: covers, one line per file ("12.4 MB of 30.0 MB · 1.2 MB/s", and only what is known: "about" when the
  size is a guess), one round button to cancel or retry. A retried file keeps its place. "Cancel all" and "Clear
  finished" are at the bottom. A double press no longer answers the button that has just changed.
- **Fixed**: "Cancel" or "Cancel all" on a file that was still getting ready ("Waiting…") didn't stop it. A cancelled
  book no longer shows "Cancelled." as an error on the shelf. Covers seen small in a catalog were blurred on the shelf. A
  catalog added from the Online shelf loads at once. "Download" in the list does nothing right after the list has moved.
- The "free Metron token" notice has the new look.
- In a series' collection, the gamepad always starts on the volume you are at, and a press is only held back when a
  button or a row has really moved.

### Library
- **Filters** pop-up on **Y** (also a round button): type, reading state, genre, needs
  review; for the Online shelf also catalog, Suwayomi categories, series / books, in library.
- **LB / RB** switch between Library, Completed and Online.
- **Watched folders**: folders you added are kept up to date (checked when the app comes to the
  front, at most every 15 minutes). A renamed or moved file keeps its reading place; a book you
  removed stays removed.
- Volumes like 1.5 and numbers filled in on import; comic files with a Manga / Manhwa / Manhua
  genre count as manga.
- "Mark as completed" / "Mark as unread" go back to the first page.
- Spines drawn from the cover, a back cover for a whole series, printed-look spines.

### Reading
- **Reading mode per type** (Books, Manga, Comics), and **Endless scroll** (Top / Bottom modes).
- Save a page as a picture from the reading menu; Select opens the menu.
- Books made of double-page spreads are split; a whole spread is shown landscape.
- A series opens on the volume you're reading, with the gamepad on Read.
- The gamepad stays inside pop-ups.

### Online
- **Suwayomi** and other catalogs on your home network (plain http allowed only to local
  addresses; a sign-in is only sent over http to an IP address).
- **Online shelf**, Series info and a **Downloads** screen.
- **Automatic downloads** (off by default): download the next volumes ahead, and remove finished
  ones (asks before turning on; only for series that came from a catalog).
- More book-info sources (Metron; MangaUpdates as a choice), per-volume info, a match chooser.
- Fixed a crash when searching an OPDS catalog.
- Settings tabs: Catalogs, Reading lists, Sync; LB / RB change tab.

### Reading lists (Settings -> Online -> Reading lists)
- **AniList** and **MyAnimeList** for manga: closing a volume or chapter moves your list to it
  ("Reading"; "Completed" after the last volume / chapter of a finished series).
- **Hardcover** for books: pages read, then "Read" at the end.
- Also sent when a book is marked completed, and when the lid closes with a book open.
- Lists only ever move forward; a series you completed before is left alone.
- A series is linked when the site has it under the same name, give or take spelling, accents,
  punctuation and words like "Arc" / "-hen", "Deluxe", "Kanzenban" (and a typo, when no other
  manga is close); numbers must match, so a sequel is never taken for the first series. Otherwise
  it waits under "to link", with the closest results already listed (or "Don't track"). Every
  link can be changed.
- Nothing is sent until you connect an account; tokens are kept in the Android Keystore.

### Review fixes
- A reading-list sign-in is only taken when the app asked for it (no token can be planted).
- Automatic removal never deletes without asking first, never touches series that didn't come
  from a catalog, and doesn't run on start-up, on a setting change or on "Mark as completed".
- No repeated downloads of the same chapter; no freezes with long series or big catalogs.
- Endless scroll keeps your place, is sharp, and finishes the book at the end.
- Book info no longer overwrites a chapter number or the book's own description; manga info
  stays AniList-only unless you choose otherwise; fewer Open Library requests.
- Landscape picture books stay whole; no background timer.

## 0.3.1 (Thor Reader 0.3.1)

Polish and fixes from a full review of the app.

### Reading
- A quick double tap or double press of B no longer opens or closes a book twice.
- A book that's slow to open can be cancelled: B / Back while "Opening…" shows goes back to the library.
- A book whose first page can't be drawn no longer leaves the cover stuck on screen.
- A swipe started while a big book is still being laid out lands on the right page.
- No false "start of book" bump while earlier chapters are still being laid out.
- Closing the book while dragging the page slider keeps your real place, not the preview.
- The last page of a book counts as 100 %.
- Very tall pages (big tables, long pictures) are shown whole instead of cut off.
- Plain messages when a book can't be opened ("This PDF is password-protected", ...).
- A book's own text size no longer carries over to the next new book.

### Screens
- Dimmed (not yet black) screens: a touch or button now does what it normally does.
- A shorter "Dim, then black screens" time takes effect at once.
- The bottom screen comes back by itself if it was switched off and on while reading.
- Mode 4: tapping the app icon on the top screen no longer starts a second copy; one refused
  bottom-screen launch no longer sticks for the rest of the session.
- Changing the system language or font size no longer interrupts reading.
- Passwords and API keys stay hidden while typing; the menu clock follows 12 / 24 hours.

### Library
- An empty library still has Settings and "Get books from a catalog".
- List covers load once and stay (no flashing while scrolling); lists keep their scroll position.
- Series collections open on the first book you own; Back closes the panel on top first.
- Cover-flow spines follow a new front cover; text no longer cut off mid-letter.
- Clear messages for an empty group, or when every entry is hidden.

### Importing
- The same file added twice by different routes (single file, then its folder) is added once.
- UTF-16 text files, translated EPUBs (translators no longer listed as authors), Word text boxes,
  older non-UTF-8 EPUBs and odd RTF files all import correctly.
- One broken book or cover no longer stops a whole folder import.
- Stronger protection against malicious Kindle, 7z and XML files.

### Online
- Sync never overwrites a newer place read on another device with pages turned before the
  server was asked; turning sync off or signing out stops a waiting send.
- Catalogs: no crash on feeds with repeated or id-less entries; "Load more" can't add another
  folder's books; downloads use one request; http:// addresses get a clear "https only" message.
- Book info: no 30-day caching of errors, back-off on rate limits, no auto-applying a series when
  two match equally; "Search online" respects "Look up book info online".

## 0.3 (Thor Reader 0.3.0)

### Library
- **Three ways to see your library**: List, Grid and the new **Cover flow** - a row of books
  standing turned so you see each spine and its cover at an angle. The view button in the top
  pill steps between them.
- **Series collections for manga**: volumes and chapters are recognised from file names; a
  series with 2+ books becomes one stacked tile that opens its collection - cover flow or list,
  with the volumes/chapters you have, the gaps you're missing, and "Ongoing" or "N Completed".
- **Series collections for books**: series lists come from Wikidata (Dune 1-6, Harry Potter
  1-7...), books without series info are matched by title, and the collection shows the books
  you have and the missing ones by title.
- Grid covers show a small icon of the mode each book opens in (Settings -> Library to hide).
- Inside a Series group, a series' books are shown one by one.
- Closing a book lands its cover in its new place in the library.

### Inspect (3D book)
- Tap a cover to lift it into a 3D book you can spin and zoom; tap it to read.
- Spine and back cover in the cover's own colour, with title and author centred on the spine.
- For a book or manga in a series, the series list is on the top screen and the 3D book on the
  bottom one.
- Read from Inspect: the cover lifts straight from the 3D book - at its angle, and from the
  bottom screen when the series list is on top - and swings open, with no flash in between.
- Edit info: choose your own front cover, spine and back cover pictures.

### Reading
- **Page-turn animations**: a realistic paper curl, Flip, Slide, Fade or None, at three speeds.
  In the book modes one sheet turns across the hinge from screen to screen; swipes follow your
  finger.
- **Open / close animation**: the cover lifts out of the library and swings open across the
  screens (styles Hinge and Classic, three speeds). Smoother start in 0.3.
- Paper / Sepia / Night swatches next to the bookmark in the reader menu.
- Night keeps a book's front cover in its own colours.
- The mode badge now appears in the top-left corner, and can be turned off (Settings ->
  General -> "Mode badge when reading starts").
- Books with conversion damage (a "?" inside hyphenated words, e.g. "fief-?complete") are
  read from a repaired copy; your file is never changed.
- Simpler animations below 15 % battery.

### Online (Settings -> Online)
- **Reading progress sync** with CrossPoint (Xteink X4) and KOReader (Kobo, Kindle, PocketBook,
  Boox, Android), or your own sync server. Checked against CrossPoint's current firmware: same
  book fingerprint, positions and percentage; a book is also found when the other device matches
  books by file name instead of file contents (and the other way round). Each book's title,
  author and file name go with its position, so CrossPoint's sync site shows the book instead
  of "Untitled book" ("Send book title and author" to turn this off).
- **OPDS catalogs**: browse, search and download books into your library (Project Gutenberg,
  Internet Archive, Calibre-Web, Kavita, Komga...).
- Online lookups only happen with "Look up book info online" on, and only the series name or
  book title is sent.

### Screens, safety and efficiency
- **Burn-in protection** for the OLED screens: after no input they dim, then go black
  (Settings -> General -> Screen); content shifts by a pixel or two now and then, only as a
  page turns.
- Uses no CPU and draws nothing while idle, in every screen; nothing runs in the background.
- Gaming on the other screen (Modes 3 and 4) is unaffected.
- HTTPS only; secrets kept in the Android Keystore; downloaded and imported files checked
  against oversized and malicious content.
- Settings reorganised into tabs: General, Animations, Library, Online.

## Earlier releases
- 0.2 and 0.1: see their notes on the GitHub Releases page.

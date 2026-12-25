## 0.5.3
- Audit fixes for 0.5.2: cancelling at the exact moment an operation finishes no longer orphans the result (recycle-bin rows are always written once the move completes), a cancelled/failed move to the bin or restore removes its partial copy, copying an unreadable folder fails loudly instead of silently copying it empty, and a failed copy removes its partial file.
- Image viewer delete now shows the same progress notification; paste/trash batches no longer re-walk big folders just to weigh them; analyzer bounds parallel Root/Shizuku listings and empty-folder drill-down no longer re-scans.

## 0.5.2
- Storage analyzer fast scan: folders are walked in parallel with one stat per entry, folder sizes roll up bottom-up, volumes and app measuring run together, duplicate hashing is parallel. Same cards and drill-down.
- Telegram Cloud Uploads selection auto-cancels when leaving the section (close, switch section, or leave the Cloud tab).
- Copy / cut-move / delete / compress / extract now show a progress notification with a real progress bar, current file and Cancel, plus a completion/failure notification. Cancelling removes the half-written file or partial archive.

## 0.5.1
- Audit fixes: TDLib 1.8.72 data stamp, safe Telegram refresh (no wipe on partial history, DB-backup JSON excluded, message-id/dedupe fix), per-item bulk-delete cleanup, 15-minute refresh armed at app start on any network, untick-all clears destination, cleared channel folders stay cleared.
- Dual Panel select-all/parent-row/Open terminal fixes; Library APK/split taps now use the same popups; storage analyzer free-% and duplicate-scan cancel fixes.

# Vault X – changelog

Newest first. The features themselves are described in [README.md](README.md).

> Versions after v0.2.0 are in development / personal builds until published. The latest public release is v0.2.0.

## v0.5.0 (testing)
- Own compiled TDLib (paradox1905006/TDLib-paradox 1.8.72) replaces the previous TDLib artifact.
- Dual-Pane redesign: compact MT Manager-like rows, path/disk header, bottom navigation, filter/sort/bookmarks/home menu.
- APK tap info popup (FUNCTION/VIEW/INSTALL) and split APK popup (Install/View/Convert to apk).
- Telegram Cloud multi-select bulk delete; Refresh from channel/Telegram removes stale cached entries; 15-minute background refresh; channel Save asks folders for that channel.
- Storage analyzer redesign: Analyze/Clean cards, categories, apps and large files, folder drill-down by size.
- Red bold-italic warnings on advanced features; encrypted upload 10-second locked warning; flood-wait default 5s.
- SD/USB format and rename open system storage settings (Android has no public format/rename API for normal apps).

## v0.4.3
- **VaultX Installer now appears in the chooser** when opening `.apk` / `.apks` / `.apkm` / `.xapk` from other file managers (e.g. Cx). Android's `pathPattern` does not backtrack over dots in a file name, so names like `Claude_1.261217.19_merged.apk` never matched; patterns now cover 0–6 extra dots for every extension, plus package-archive and octet-stream intent filters.
- **Smooth scrolling on every screen**: Liquid Glass backdrop/shine redraws are quantized, app icons are cached in APK Manager and Cache Cleaner, file-row stat calls are remembered per path, thumbnails decode near display size with crossfade off, and large lists/grids declare `contentType`.

## v0.4.2
- **Split install fixed on ROMs without `pm install-multiple`** (e.g. some Realme ROMs answered "Unknown command: install-multiple"). Split install now uses an install session — `pm install-create` → `pm install-write` per staged split → `pm install-commit`, with `pm install-abandon` cleanup on failure. Applies in APK Manager and in VaultX Installer; Merge remains the fallback.

## v0.4.1
- **View APK contents**: browse inside an APK (folder tree, file search, sizes), preview text and images, extract selected files to `Download/VaultX_APKs/extracted/`, and read `AndroidManifest.xml` decoded into readable XML. Available from APK Manager, Files/Library and VaultX Installer. Read-only, no new library (dex/smali viewing not included).

## v0.4.0
- **Split install**: install `.apks` / `.apkm` / `.xapk` bundles directly through Shizuku (or Root), original signature kept, other-CPU splits skipped, Merge offered as fallback.
- **VaultX Installer**: Vault X registers as an installer for `.apk` / `.apks` / `.apkm` / `.xapk` opened from other apps — "VaultX Installer, powered by Shizuku" with Install, Downgrade, Merge, Clone and View contents.
- **App details**: permissions (granted/denied), activities/services/receivers/providers, signature SHA-256, install/update dates, min/target SDK.
- **Batch uninstall**, **freeze/unfreeze**, and **clear data / clear cache** for other apps through Shizuku (or Root).
- **APK compare**: version, size, package, SDK, signature match and permissions difference between two APK files.
- Single APKs can also be installed through Shizuku from APK Manager.

## v0.3.2
- **Split-APK Merge**: merge a `.apks` / `.apkm` / `.xapk` bundle into one standalone APK (ARSCLib merge engine), signed V1+V2+V3 with the VaultX key, saved to `Download/VaultX_APKs/<name>_merged.apk`; other-CPU splits are skipped and reported.
- APK Manager now lists `.apks` / `.apkm` / `.xapk` bundles with app name, version and icon; tapping a bundle (or its menu) offers Merge, and Files/Library show the same option.

## v0.3.1
- **Downgrade SELinux fix**: `system_server` cannot read APKs from shared storage (fuse), so the APK is staged to `/data/local/tmp/` through the privileged shell before `pm install -d -r` and removed afterwards. File names with spaces/parentheses are quoted safely.
- Downgrade errors are trimmed: friendly summary first, stack traces and duplicate lines removed, raw output capped and scrollable in the dialog.

## v0.3.0
- **APK Downgrade** in APK Manager: force-downgrade an installed app to an older APK keeping its data, through Shizuku (or Root) with `pm install -d -r`. Entry points in Installed apps, APK files and Files/Library; installed vs APK version shown with clear warnings (signature must match, newer data can crash the older version, system apps may refuse, split apps unsupported).
- Marin card text clipping fixed (no fixed heights, labels wrap).
- Bottom navigation / toast overlap fixed (snackbars sit above the bottom bar and navigation bar).
- Dual-Pane keyboard overlay fixed (`imePadding`, pane content padding; back behavior unchanged).
- Secret redactor: bot tokens, API hashes/keys, passwords, bearer tokens and similar values are redacted from crash logs, tunnel errors and share access logs.
- README synced with the five UI styles and Downgrade.

## v0.2.5
- **Marin UI** (fifth identity): pink anime theme with Marin faces on buttons, cards, rows and toggles — toggle OFF shows an upset grayscale face, ON a happy one; large Marin hero card; Light/Dark/AMOLED + Liquid Glass like every style; high-resolution expression faces.
- Personal edition at this stage; not published yet.

## v0.2.0
- Four complete UI styles — **Main**, **Purple Dark**, **Cyan Pro / Root Files**, **Dual-Pane** — each covering every screen, with Light/Dark/AMOLED + Liquid Glass, a distinct hero-card design per style and a theme-aware in-app logo. Tagline: "Same app but multiple identity."
- Dual-Pane browser with independent panes, Copy/Move to the other pane, root `/` and `/system` browsing with Root/Shizuku, and back navigation that never ejects to the dashboard.
- APK Clone (new package/app name, manifest/authority/permission rewrite, re-sign) and APK Sign (V1/V2/V3 in any combination, persistent keystore).
- Upgraded text editor: syntax highlighting, line numbers, bracket matching, indent guides, find & replace, undo/redo, wrap, font size, go-to-line; opens from other apps as "Vault X Editor".
- PDF/image pinch zoom anchored to the fingers; PDF zoom/rotate; rename selects only the base name.
- Drawer navigation; crash fix for Compose state read on an IO thread.
- Latest public release.


## v0.1.23 changes
- **File picker for other apps:** when another app asks for a file (the system "choose a file" screen, `ACTION_GET_CONTENT` / `ACTION_OPEN_DOCUMENT`), Vault X can answer with its own screens instead of the plain system list. In the system picker open the side menu and choose **Vault X** under "Open from" (apps that use `OPEN_DOCUMENT` show a chooser first). Home, folders, search, Images / Videos / Audio / APK / Documents and your shortcuts all work; tap a file to return it, or (when the other app allows several files) tick files and press **Select**. Only the file types the other app asks for are listed. Back cancels. The file goes back as a read-only `content://` link; nothing is copied.
- **APK manager** (Tools): list installed apps and APK files with icon, version, size and date; install, uninstall, extract / back up the APK of an installed app to `Download/VaultX_APKs` (split APKs go into one `.apks` bundle), share an APK, open app info. Files are always written as new files, never over an existing one. Adds the `REQUEST_DELETE_PACKAGES` permission (needed for the uninstall screen).
- **Media compressor** (Tools): photos and videos are compressed into new `name_compressed` files next to the originals. Photos: quality, longest side, JPEG / WebP (EXIF location is not copied). Videos: resolution (short side) and bit rate, MP4 with H.264 + AAC through Media3 Transformer; never enlarged. Runs in WorkManager with a progress notification and a Cancel button, continues when you leave the screen, shows before / after sizes. New libraries: `media3-transformer`, `media3-effect`, `exifinterface`.
- **PDF tools** (Tools): images to PDF (A4 or picture-size pages, drag order with arrows), merge several PDFs in a chosen order, split a PDF by page ranges (one file per range or all in one). Results are new files, written to a hidden `.part` file first so a cancelled run leaves nothing broken. Merge and split use PdfBox-Android (new library, Apache 2.0) and keep text and links; password-protected PDFs are reported, not opened.
- The read-only system DocumentsProvider (Settings → File picker for other apps, v0.1.12) is unchanged.
- README rewritten: screenshots, core features and how they work. The version history lives in this file now.

## v0.1.22 changes
- Settings → App updates: link to the GitHub repository, automatic update check (on app start, at most every 12 hours, can be switched off), manual "Check for updates" that lists every release newer than the installed version, and Download buttons that open the APK in the browser.
- Cloud → Stream: videos (mp4, mkv, webm, …) uploaded to your channels, searchable and filterable by channel; the selected one plays in the browser straight from Telegram without downloading it first (TDLib mode; encrypted uploads are decrypted on the fly; a Wi-Fi link lets another device on the same Wi-Fi watch too, with a switch, Share and Copy buttons). Paste a t.me message link of a public channel / group to play its video without downloading.
- Cloud → Media: every folder with photos, videos or audio; tick whole folders and channels, then "Upload now" once or "Auto upload" (added to the scheduled backup, restores like any other backup).
- Share page redesigned in the style of the login page; delete dialog with a "Delete permanently" tick box; Telegram "Delete from Telegram"; haptics; exit confirmation; video player back-flash fix.

## v0.1.19 changes
- Built on the v0.1.16 screens (Cloud screen keeps its section cards: Uploads, Queue, Backup, DB, each opening in its own full-screen window) with every v0.1.18 feature added: Cache cleaner, in-app file picker, keyboard fix (imePadding), text editor save/discard prompt, DB export to a chosen folder, Google Drive direct upload.
- No v0.1.16 feature or screen was removed.

## v0.1.18 changes
- Tools → Cache cleaner (Root or Shizuku): measures the cache of every installed app and shows the total before cleaning. "Clean all caches" runs in the background (leaving the screen is fine). Afterwards it shows the total before and after, how much was cleaned, and a list with each app's cache size and the amount freed. Root empties each app's cache and code_cache (internal and external); Shizuku uses `pm trim-caches` plus the external cache folders. Vault X gives itself usage access through the privileged shell to read per-app sizes (falls back to `dumpsys diskstats`). Cleaning waits while Telegram uploads are running, and Vault X's own cache is not touched.

## v0.1.17 changes
- Version bump only (no code changes since 0.1.16).

## v0.1.16 changes
- Keyboard: every screen now shrinks above the keyboard (imePadding on the NavHost), so text is never hidden behind it. The text editor also has extra room at the end, so the last lines can be scrolled above the keyboard. The floating bottom bar hides while the keyboard is open.
- Text editor: leaving with unsaved changes (back button or arrow) asks Save / Discard / Cancel.
- In-app file picker (`InAppFilePicker`) replaces the system picker, which opened other file managers. Used by: Google Drive upload, Secret vault import, keystore import (Encrypted upload), database import. It browses the internal storage newest first, with quick folders, multi-select, and Back goes up one folder.
- Database export now asks for a target folder with the in-app folder picker and saves the file there (it used the system "Save as" screen).
- Google Drive upload now uploads the picked files directly instead of copying them to the cache first.

## v0.1.15 changes
- Cloud screen: quick on/off switch for Encrypted upload inside the upload destination card. Turning it on without a keystore opens Settings, where the password and key are created.

## v0.1.14 changes
- Cloud screen: the lists (Files, Queue, Backup, DB) now have room under the floating bottom bar, so the last row is no longer cut off. The Backup tab is one scrollable list.
- Encrypted upload (Settings → Encrypted upload). Turning it on asks for a password and creates a random 256-bit key, locked with that password in a keystore file (`vaultx-<keyid>.vxkey`, saved to Download/VaultX_Keystore; it can also be shared). From then on every uploaded file, including backups and every part of a big file, is encrypted on the phone (AES-256-GCM, 1 MiB chunks, `VxCrypt`) and uploaded as `name.ext.vxenc`. If the switch is on but no key exists, uploads fail instead of going out unencrypted.
- New phone: import the database, then Settings → Encrypted upload → Import keystore (pick the .vxkey file, enter the password). Restore (and Open with…) then decrypts `.vxenc` files automatically and saves them under their normal names. Several keystores can be imported; each file records which key it needs.
- The database backup is not encrypted (it must be importable before the keystore). File names stay visible in the channel; file content does not.

## v0.1.13 changes
- Files: the Paste button now disappears after a successful paste (it used to stay after Copy). A small X next to it clears the clipboard without pasting.
- Files: select one or more folders while the clipboard has items, and the selection bar shows a Paste button that pastes into every selected folder at once. For Cut, the originals are moved into the last folder and copied into the others.

## v0.1.12 changes
- Vault X can now appear in the Android file picker under "Browse files in other apps" (like Cx File Explorer or MT Manager). It is a read-only DocumentsProvider for the internal storage (Android/data and Android/obb stay hidden). Settings → "File picker for other apps" turns it on; it is off by default and Vault X is not listed while it is off.

## v0.1.11 changes
- Settings → System file access → Shizuku: Shizuku forks (apps with another package name) are now detected. Vault X looks for a running Shizuku service first, then for any app that declares the Shizuku API permission or has "shizuku" in its name. "Open Shizuku" opens the fork. Added the QUERY_ALL_PACKAGES permission so the fork is visible on Android 11+.
- Library (Images / Videos / Audio / APK / Documents / New files / shortcuts): the selection bar now has the same menu as Files: Copy, Cut, Delete, Share link, Upload and More (Select all, Send via other apps, Compress, Rename, Properties, Favorite, Extract here / Extract to). Copy and Cut ask for the target folder.
- Files and Library share one selection bar component (SelectionActions.kt), so the menus always match.
- Zip browser: Delete added for the selected items inside a zip.
- Storage analyzer: deleting an item no longer rescans the whole storage; the row just disappears.
- Default sort is now Date (newest first) for every folder and file list; folders and files are mixed in Date sort. The Library Folders tab is sorted by newest file. The sort menu shows a check mark on the active mode. Viewer swipe order follows the same date order.

## v0.1.10 changes
- Fix: text on the AMOLED / Dark theme (Settings, Cloud, lists) was dark on dark when Liquid Glass was on; the app surface now sets the right content colour.
- Cloud: "Add more channel" button under the upload destination → channels dialog with the phone folders of every channel, add / remove channels (the earlier ones stay). Uploading from Files / Library with more than one channel asks which channels get the files (all ticked by default).
- Cloud → "Show more" (next to Refresh from channel) opens a full-screen Upload history: uploaded files of every channel, scheduled-backup uploads, waiting / failed items; search and filters by kind and channel.
- Library (Images / Videos / Audio / APK / Documents / New files / file-type shortcuts): long-press selects, tap toggles, select all, Share link, Upload to Telegram and Delete (recycle bin). Long-press on a folder in the Folders tab opens it with everything selected.
- Files: while items are selected the floating bottom bar is hidden, so the action bar no longer overlaps it. Scrolling down hides the bottom bar, scrolling up shows it again.
- Settings → System file access: Root or Shizuku. With it on, Android/data and Android/obb can be listed, opened (copied to cache first), copied, renamed and deleted (permanent) from Files; Android/data and Android/obb chips appear on the Files screen.
- HTML files always open the system "Open with" pop-up (browser, HTML viewer, text editor ...).
- Bug fixes: Root/Shizuku commands can no longer hang on a full error pipe; copying/pasting into Android/data picks a free name; the bottom bar shows again when you open another folder; deleting inside Android/data asks first (it is permanent); a symlink inside a shared folder no longer breaks the web listing; upload history respects the navigation bar.

## v0.1.9 changes
- Several channels at once: Settings / Cloud → Upload destination → Choose / create now has check boxes. Tick one or more channels or groups (and Saved Messages with TDLib); a new channel/group created there is ticked automatically.
- Folders per channel: Settings → Auto backup lists every ticked channel with its own folders (add several, remove any). Scheduled backup sends the files of a channel's folders to that channel only; the same folder can be added to two channels and goes to both.
- Stored in the upload database (database v5, tables backup_targets and backup_folders): the channels and folders are part of Export / Import and of the pinned Telegram backup, so "Restore from pinned Telegram backup" brings them back after a reinstall. Settings of older versions (one channel + its folders) are copied in once on first start. "Reset database" keeps the channels and folders.
- Telegram DB backup (manual and automatic) is uploaded and pinned in every ticked channel; each channel keeps only its newest pin.
- Cloud tab: with more than one channel, a chip row switches the channel whose files are listed (only the list; manual uploads go to every ticked channel). Queue rows show the target channel; Backup tab shows folders per channel.
- Manual uploads (Files → upload, image viewer) are queued once per ticked channel, so every file goes to all selected channels.
- Fixes: duplicate-key crash risk in the Backup / DB lists when the same file is backed up to two channels.

## v0.1.8 changes
- Big files: a file larger than one Telegram message can carry (50 MB Bot API, ~2 GB TDLib / own Bot API server) is uploaded in parts (name.part001of012). The number of finished parts is stored (database v3), so a stopped upload continues with the next part. Settings → Big files sets the part size (auto, 100mb, 500mb, 1gb, custom).
- Restore: runs as a foreground service (works with the app closed), 4 files at a time, joins the parts of big files, skips files that are already restored. Progress, speed, time left and Cancel in the notification panel and at the top of Cloud. Backups and uploads already showed the same in notification + Cloud.
- Backup safety: Cloud → DB → "Restore from pinned Telegram backup" brings the upload list back after a reinstall; files deleted through the FTP server go to the Vault X recycle bin.
- Custom domain: Settings → Custom domain (Cloudflare). Needs a Cloudflare tunnel token, a wildcard DNS record (CNAME * → <tunnel id>.cfargotunnel.com) and an API token with Account · Cloudflare Tunnel · Edit. Each link then gets https://random.yourdomain.com (ingress is pushed through the API, one cloudflared process serves all links). New link → Link type: My domain / Free temporary / Local only.

## v0.1.7 changes
- Images / Videos / Audio libraries: opening an item uses the whole library list as the swipe queue, so swiping continues into the next folder's items (gallery style). Browsing inside Files still uses the files of that folder.
- Google Drive: several Google accounts (account menu in the top bar: switch, add another, sign out), storage used / free (shared with Gmail and Photos), Trash view with Restore, Delete forever and Empty trash. Accounts from earlier versions are kept.

## v0.1.6 changes (share links)
- The embedded server no longer closes a connection after 45 s without traffic (Ktor CIO default); slow downloads used to be cut and showed "paused".
- cloudflared is supervised: if it exits after it was working, it is restarted with back-off and the new address is shown (and logged as TUNNEL_RESTARTED). Link status shows "tunnel reconnecting…" while cloudflared retries.
- Link status now says which tunnel is used: "active · Cloudflare" or "active · SSH tunnel (slower)".
- Settings → Share / Cloudflare: tunnel protocol http2 (default), quic or auto.

## v0.1.5 changes
- Share tab: hero card with live numbers (links, online, traffic) and buttons New link, Tunnel console, FTP server and a how-it-works shortcut; nicer empty state.
- Tunnel console: now shows status (tunnel program, active links, public URL) and the log. The share-files option is gone from it; the old controls are behind "Diagnostic tools".
- Cloud tab: Google Drive and FTP server buttons under the upload destination (they are also in Tools).

## v0.1.4 changes
- Settings → Telegram upload delay: pause between two uploads (off, 3s, 10s, 40s, 5m, 1h or custom like 40s, 5m, 1h). If Telegram still answers with a flood wait, the queue waits exactly that long and retries the file.
- Cloud → Files: "Restore all", "Restore folder" (with the folder chip selected) and "Restore results"; four files download at the same time, with a progress card and Cancel. The ⋮ menu has Open with… (downloads, then shows every browser / player), Send again and Edit caption.
- Tools → FTP server: a built-in FTP server (port, username, password or random password, show hidden files, read-only). Other apps and computers connect with an FTP client; passive mode supported. Not encrypted: use on a trusted network.
- Tools → Google Drive: sign in through the system browser (loopback redirect, no Google Play services), then browse, search, open with, download (files and folders), upload, edit text files, rename, create folders and move to trash. You need your own OAuth client of type "Desktop app" (steps are shown in the app). The manifest now has a vaultx://drive link so the sign-in page can send you back to the app, and MainActivity is singleTask.

## v0.1.3 changes
- First launch shows a privacy policy + terms screen with "I agree" (also under Settings → Help & about).
- Photo viewer: bottom bar Share / Rotate / Delete / Info / More. Video player: seek bar with times, previous / play-pause / next, screen rotate, fit-fill-zoom, touch lock, speed + subtitles menu, double-tap ±10 s. Tapping an empty spot hides or shows the bars.
- Files → Categories: new "New files" shortcut (everything added or changed in the last 7 days).
- Auto backup: folders are picked inside the app (add several, remove any); custom intervals such as 10m, 6h, 8d (minimum 5m; under 15m uses chained work, Android may delay it in battery saver).
- Cloud → Files lists everything in the destination channel/group (TDLib mode; Bot API cannot read history) and can filter by folder. Queue: pause / resume / cancel per item, pause all, cancel all. Scheduled backups now go through the queue. Backup tab lists what was uploaded.
- Progress with speed and time left in the notification and at the top of Cloud.
- Music: media card in the notification panel (previous, play/pause, next, close, seek).
- Cloud → DB: uploaded vs not uploaded, export / import JSON, upload to Telegram (auto-pinned, replaces the previous pin), optional auto upload with custom interval.
- R8 (minify + resource shrinking) is on for release builds, with keep rules in proguard-rules.pro.
- Database version 2 (adds a column to the upload queue; existing data is migrated).

## v0.3.1 fixes
- Tab/navigation hardening (index clamp, no repeated writes); crash reporter: after a crash the next launch shows the stack trace with a Copy button.
- Fixed list-key crashes (Media screen, zip browser), Tunnel console log IndexOutOfBounds, false "folder into itself" on paste, restore path traversal, thumbnail cache OOM risk, double biometric prompt, battery-settings intent crash.
- Storage analyzer scans are cancellable when you switch its tabs.
- R8: own code kept and not obfuscated (readable crash logs); libraries still shrunk.
- v0.1.2: TDLib 'Wrong version' abort: incompatible saved TDLib data is wiped automatically (log in again); if it still aborts the app falls back to Bot API.

## v0.3 changes
- **TDLib** now uses the same prebuilt library as Paradox Uploader (`com.github.fazilus:tdlib-android:1.8.61`). `TdlibClient` was updated for that API (plain `InputFileLocal` document, native log level, R8 keep rules, restart of login when API credentials were saved after the client started).
- **Cloud → Files**: *Resend* (copies the already uploaded file to the current destination, no second upload) and *Edit caption* (edits the Telegram caption and the stored name/folder). Works in Bot API and TDLib mode.
- **Cloud → Queue**: *Resend* on finished items (uploads the local file again) and *Edit* (caption folder) on items that are not uploading.
- **Files home**: shortcuts no longer jump to Tools. Quick access has Images, Videos, Audio; Categories has APK, Documents and a custom **Add** tile. Each opens a library screen with *Folders* and *All* tabs. Custom shortcuts can point to a folder or to file types (e.g. `pdf, epub`); long-press one to delete it.
- **ZIP files**: tapping a zip opens a menu: *View contents* (browse without extracting; open files, select items to *copy to…*, *move to…* or *rename* inside the zip), *Extract here*, *Extract to…* (choose any folder), *Properties*. View/rename/move work for `.zip` only; other archive types (7z, tar, gz) still support Extract here / Extract to…. Password-protected zips are not supported.

## v0.2 additions
- Gallery-style image viewer (swipe), video player with folder playlist, music player with cover art + mini bar + background playback.
- File thumbnails: APK icons, audio covers, PDF first page, zip/doc tiles. Files home has quick access shortcuts.
- Cloud: pick a destination channel/group from a list (or create one, TDLib); no chat IDs to type.
- Share login page (assets/login.html) used for password and username+password links.
- UI state (tab, folder) survives the app being killed in the background. In-app "How to use" and About (D.Paradox).

# Changelog

All notable changes to OpsDeck are documented here. Versions follow `MAJOR.MINOR.PATCH-pre.N` or
`MAJOR.MINOR.PATCH-rc.N`. From 1.0.0-rc.1, `versionCode = major*10_000_000 + minor*100_000 + patch*1_000 +
stage*100 + N` (stage 0 = pre, 1 = rc, 2 = final). Pre-releases up to 1.0.0-pre.99 used
`major*1_000_000 + minor*10_000 + patch*100 + N`, which had no room after pre.99.

## 1.1.0-rc.25 (versionCode 10100125) — 2027-01-01 — RELEASE CANDIDATE
"Where are you?" is fully automatic now: choose the place, and every kind of traffic takes its route. The page for choosing routes yourself is new and simpler. Routes that were still the automatic ones change with the update, and what you chose yourself stays. Checked in tests and on an emulator, not on a physical device or with real servers.
- AI uses the United States first, in every place. Before, it was Japan. When no server there answers, the quickest one in Japan, South Korea or another country that the AI services accept takes over, and never one in Hong Kong or China. It changes back by itself.
- Abroad, Chinese sites and apps such as WeChat use your Hong Kong server, like Hong Kong ones. Before, they went without VPN. Without a Hong Kong server, or while it does not answer, both go without VPN. Their names are not asked at the ad-blocking DNS there either.
- The place card says that it is automatic and what happens to AI and to everything else. The switch "Use the VPN for AI" is gone from it; "No VPN" for AI is a choice on the page for routes now, and who had turned the switch off keeps that.
- Automatic routes follow your servers: with the first server in the United States AI moves there.
- "Different routes" is now "Choose routes manually". It first says whether everything is automatic, then has one line each for AI, Hong Kong, China and everything else. A tap on a line asks one question, which way, with the automatic one on top. What you chose is marked, and "Back to automatic" undoes all of it.
- "Site goes the wrong way?" on that page: name a site that a list puts in the wrong place, see where it goes now, and send it with AI, Hong Kong, China or everything else. That counts more than the built-in lists and the app, in every place, and its name is looked up accordingly. Before, a site could not be sent with everything else.
- The page says how traffic is sorted: apps first, then sites, and that apps and sites you add count in every place, also while the routes are automatic.

## 1.1.0-rc.24 (versionCode 10100124) — 2027-01-01 — RELEASE CANDIDATE
The VPN page shows the speed of every route, and a switch logs where the apps connect, to find out why something does not load. Saved settings and configuration files stay as they are. Checked in tests and with the real core on an emulator, not on a physical device or with real servers.
- VPN page: with "Different routes" on, AI, Hong Kong, China and everything else each have their own download, upload and data, also where two of them use the same server. A server that stands in for another one is named there. Without routes the page stays as it was, and so does the notification.
- Connection log: a switch on the VPN page notes for every app and every route where it connects, by which server, whether that worked, and the error. It stays on until you turn it off. Its page can show one route or only the problems, and shares the log with the VPN report. The latest 2,000 connections are kept in memory on this phone, until you clear them or OpsDeck restarts. This takes the place of "Record for 5 minutes", which had Chinese apps only.

## 1.1.0-rc.23 (versionCode 10100123) — 2027-01-01 — RELEASE CANDIDATE
With "Ad-blocking DNS" on, that DNS could decide about the servers of WeChat and other Chinese apps. It no longer does, which may be why pictures and videos in WeChat did not load. In case they still do not, the VPN report can record why. Saved settings and configuration files stay as they are. Checked in tests and on an emulator, not on a physical device or with real servers.
- Ad-blocking DNS: names of Chinese apps and sites that the Chinese DNS does not answer are asked at an ordinary DNS through the VPN. Before, they went to the ad-blocking one, which can refuse servers that the lists on the phone leave alone, or answer late. The lists on the phone block ads in Chinese apps as before.
- VPN report: "Record for 5 minutes" on the page "Events and report" notes where WeChat and other Chinese apps connect to, whether that goes through the VPN server, and what fails. It stays on the phone unless you share the report, and is gone when the app restarts.

## 1.1.0-rc.22 (versionCode 10100122) — 2026-12-31 — RELEASE CANDIDATE
Two things that could keep pictures and videos in WeChat from loading with the VPN on are gone. Saved settings and configuration files stay as they are. Checked in tests, on an emulator and against the rules in the real Xray core, not on a physical device or with real servers.
- VPN: apps get IPv4 only, like the names that the VPN looks up for them. Before, the VPN offered IPv6 also where the phone has none and accepted such connections before it knew that they fail, so an app that uses IPv6 addresses of its own waited for nothing. Android refuses IPv6 at once now, and none of it leaves outside the VPN.
- Ad blocking: the servers for pictures and videos in WeChat Moments, official accounts and mini programs are no longer blocked. "CN Apps Ad-Free", AWAvenue, OISD and anti-AD all had some of them, and anti-AD had everything below wxs.qq.com. WeChat's hosts for ads only stay blocked, and so does every site you block yourself.

## 1.1.0-rc.21 (versionCode 10100121) — 2026-12-31 — RELEASE CANDIDATE
The VPN notification fits on phones that show the time beside its title. Saved settings and configuration files stay as they are. Checked in tests and on an emulator, not on a physical device or with real servers.
- VPN notification: open, it has a line for "VPN" and a line for "Direct", each with both speeds and the data. Closed, it has the download speed of both. The title only says "VPN is on" or "Partly down", so the time can no longer cut off numbers.

## 1.1.0-rc.20 (versionCode 10100120) — 2026-12-31 — RELEASE CANDIDATE
The big changes inside the app: the VPN, SSH and the nodes each have one part that is in charge. Your nodes get an ID that never changes. Export files of older versions still open. Checked in tests and on an emulator, not on a physical device or with real servers.
- Nodes: a node keeps everything under a new name, also muted alerts, open terminal tabs, unfinished IP changes and the AI gateway. A check or a speed test that ends after a rename finds its node. Export files carry the ID, so an import finds a node that has another name by now.
- VPN: one part decides about every start, stop, retry and change of server, so fast taps can't leave it halfway. The app, the tile and the widget say when the VPN is disconnecting or waits before it tries again.
- SSH: changing from a server that does not answer to another one no longer waits for the first login to end. Pages that need the same server at the same time share one login.
- SSH: whether a command worked no longer depends on the words it prints.

## 1.1.0-rc.19 (versionCode 10100119) — 2026-12-31 — RELEASE CANDIDATE
A terminal you can scroll back in, and uploads and downloads that show how far they are. Saved settings and configuration files stay as they are. Checked in tests and on an emulator, not on a physical device or with real servers.
- Terminal: the last 2,000 lines that left the screen can be read again. The view follows the output until you scroll up, and "Jump to end" goes back. Bold, underlined and marked text and all colours are shown, such as the selected line in htop.
- Terminal: without internet it waits, also for a long time, and connects again when the network is back and the app is open. Before, it gave up after a few tries. What you type while the connection is lost is dropped and not sent later.
- Files: uploads and downloads show their progress, can be cancelled and tried again, and go on when you leave the page. After a cut connection they try again twice by themselves, and a download goes on where it stopped.
- Files: uploads go piece by piece, so files above 25 MB work too. The old file stays until the new one has arrived whole. Servers without SFTP take larger files than before.
- VPN: one list for the settings of a link and one for the kinds of routes. A setting the editor does not show is kept when you save.

## 1.1.0-rc.18 (versionCode 10100118) — 2026-12-31 — RELEASE CANDIDATE
Mostly work inside the app: clearer parts, so that later changes are safer. Except for the VPN notification, pages, buttons and texts look the same. Saved settings and configuration files stay as they are. Checked in tests and on an emulator, not on a physical device or with real servers.
- Nodes: a rename takes everything along that this phone keeps for the node, and a removal leaves nothing behind that a new node with the same name could get.
- Saved passwords and keys: when the secure storage of the phone does not answer, such as right after a start, the app tries again by itself within seconds.
- History: the charts keep 30 days for every node. Before, some nodes of a list with more than 64 lost theirs.
- Alerts: colors, alerts and forecasts use the same limits everywhere.
- Sheets: Back closes the sheet that was opened last, and open sheets come back after Android closed the app.
- Network check: a port that answered is no longer shown as closed when only the route could not be read.
- VPN notification: only two lines, "VPN" and "Direct", each with its speed and data. The names of servers and routes are gone. "VPN partly down" appears while the servers of a route do not answer and no other server takes over.
- VPN: the sheet that adds a server no longer opens with the error of the last time.
- Newer versions of the libraries for web requests and SSH keys.

## 1.1.0-rc.17 (versionCode 10100117) — 2026-12-30 — RELEASE CANDIDATE
Safer saved data, fewer false alerts, and a VPN that changes servers faster. Saved settings and configuration files stay as they are. Checked in tests and on an emulator, not on a physical device or with real servers.
- Saved data: when a part of the nodes, the VPN settings, the SSH sign-ins or the cloud keys cannot be read, the app says so, keeps the old text on this phone and goes on with the rest. Before, the next change could save over it.
- SSH: connections stay open for a while when you leave the app, such as in the file picker, and good logins no longer use up the small limit that is meant for failed ones. A slow check no longer ends a download on the same server.
- Files: folders with hundreds of links open at once.
- Alerts: a node counts as down after a second try. When no node can be reached from this phone, there is one message instead of one for each. "Disk full in" needs a real rise, not one step of rounding, and old numbers are no longer saved as new ones.
- Nodes: a refresh shows each node as soon as it answers, more of them at the same time, and opens no second connection for the ping. A command for all nodes runs on a few at a time.
- VPN: when your server stops working, a few promising servers are tested first and the first good one is used, instead of waiting for all. The new connection is prepared while the old one still runs. A server you chose that does not start brings the one before back. The settings explain Android's Always-on VPN and open its page.
- VPN page: less work while the speed changes, and server tests no longer save all servers again.
- Settings: saved keys and passwords can be replaced or removed, and pages with keys allow no screenshots. A new export file needs a password of at least 10 characters; older files still open. The import preview says when a file replaces the PIN of the app.
- Home: a cloud IP change that stopped halfway has a card with a button that finishes it.
- Each release file is now started on an emulator before it is published.

## 1.1.0-rc.16 (versionCode 10100116) — 2026-12-30 — RELEASE CANDIDATE
Three changes to the VPN and to SSH. Saved settings and configuration files stay as they are. Checked in tests and on an emulator, not on a physical device or with real servers.
- VPN: a backup is only used until your own server works again. The app tests your server every 5 minutes with the screen on, every 15 minutes with it off, and goes back after 3 good answers in a row. If your server then carries no traffic, the backup takes over at once and the next try waits longer. Open connections start again when the server changes.
- VPN shared over the hotspot: other devices reach the internet through this phone, no longer the private networks the phone is in, such as Tailscale. While the VPN runs as a proxy only and is shared, this also holds for apps on this phone that use the proxy.
- SSH: a server of your list that gets a new address has to show the key that was saved for the old one. Before, any key was accepted at a new address. If you moved or reinstalled the server, remove the old key in Settings > SSH sign-in; the message names it.

## 1.1.0-rc.15 (versionCode 10100115) — 2026-12-30 — RELEASE CANDIDATE
Bug fixes from a check of the whole app: every screen and button was followed through the code. Saved settings and configuration files stay as they are. Checked in tests and on an emulator, not on a physical device or with real servers.
- Crashes: a node called "search" or "filters", a folder with two file names the app cannot read, and saving a PIN while the secure storage of the phone does not answer.
- Messages: what a button in a sheet or dialog did is shown there. Before, it was hidden behind the open window, so the button seemed to do nothing. Results of maintenance, containers, stacks and alerts are also told when the page was left.
- Refresh without internet keeps the last values instead of calling every node offline. A failed check says why, and a refused SSH login is no longer reported as success.
- Alerts: a fix no longer hides later alerts for 4 hours, "Correct DNS" asks first and changes one node only, and muted alerts no longer notify. Certificates that were muted before have to be muted once more.
- Nodes: a typed domain stays the address, a name in use is refused, an empty name is taken from the server, and a rename keeps history, startup command and VPN server.
- Terminal: the screen commands that nano, tmux and vim need, "clear" with a prompt, a question before another server ends a running session, and Connect no longer waits after a network failure.
- Files: a full disk no longer destroys the file that is saved over, downloads can be saved to the phone, large folders and slow connections get enough time, and edits come back after Cancel.
- Server tasks work without sudo for root and find Compose and stopped containers. Own commands can be added and deleted in the app.
- VPN: "Apply and reconnect" appears when it is needed, also after the app was closed. A server that cannot connect says why, a test without internet no longer marks servers as down, two servers of one node keep their own links, and Ads only stays on after "Reconnect".
- Block ads: "Check a site" uses the names on the screen, "Always block" also works for push hosts, and a server with its own setting says so.
- App lock: the wait after wrong PINs no longer depends on the clock of the phone. A copied secret is also cleared while another app is open.
- Settings: a saved SSH sign-in can be removed, Tailscale asks before it replaces a sign-in, Android asks for notifications when background checks are turned on, and an export says when something could not be read.

## 1.1.0-rc.14 (versionCode 10100114) — 2026-12-30 — RELEASE CANDIDATE
Plain words on the VPN pages, in English and Traditional Chinese. How traffic is routed, saved settings and configuration files stay as they are. Checked in tests, on rendered pages and on an emulator, not on a physical device.
- VPN: where everything else goes without VPN, the status says what does use it, such as "Only AI uses the VPN", instead of "Protected". The top bar, the widget, the tile and the notification say the same.
- VPN: the server row says what the main server is for: "Only a backup for AI now", "Used only for …" or "Not used now". The server page gives the reason and opens "Different routes".
- VPN: on "Different routes" the card "Everything else" comes first and says what the main server still does. "Direct" is now "No VPN", "VPN server in use" is "Main server", and "Same as everything else" shows what that is now.
- VPN: errors say what to do next, such as "The link of Tokyo is broken. Open Main server, then edit it or choose another one." The exact reason stays in the events.
- VPN: the notification has a line for each route, such as "AI → United States" and "Everything else → No VPN", and changes when another server stands in.
- VPN: the ms of a main server that nothing uses is no longer shown. "Test connection" then tests the servers in use, such as the one for AI.
- VPN: when everything else goes without VPN and the phone itself has no internet, the page says so instead of blaming the server.

## 1.1.0-rc.13 (versionCode 10100113) — 2026-12-30 — RELEASE CANDIDATE
Fixes a false alert about AI gateways and shows more before an import. Saved settings and configuration files stay as they are. Checked in tests and on an emulator, not on a physical device.
- AI gateway: LiteLLM and Ollama in the home network or on Tailscale are asked directly again. Android refused this check in the public build, so a gateway that could not be asked over SSH either was reported as down.
- AI gateway: when a gateway is asked over SSH, the time of the login no longer counts. A slow login could report a fast gateway as degraded.
- AI gateway: a server name that only starts like a private IPv6 address, such as `fd.example.com`, is no longer asked over plain HTTP.
- Import: the preview shows every new or changed startup command and the server it runs on. Such a command runs without a question when the terminal of the server opens.

## 1.1.0-rc.12 (versionCode 10100112) — 2026-12-29 — RELEASE CANDIDATE
Verification and audit fixes for 1.1.0-rc.11. Checked with Xray-core 26.12.22 (matching `libv2ray.aar` v26.12.22) and CI tests, not on a physical phone.
- App presets (correction to 1.1.0-rc.11): five Hong Kong package names added in 1.1.0-rc.11 (`com.hsbc.payme`, `com.lalamove.hkg`, `com.lalamove.driver.hkg`, `com.gogox.consumer`, `com.gogox.driver`) were wrong and return 404 on Google Play; removed them. The real Google Play packages (`hk.com.hsbc.paymefromhsbc`, `hk.easyvan.app.client`, `hk.gogovan.GoGoVanClient2`, `hk.gogovan.GoGoDriver`) were already matched by the `hk.` prefix. Also removed `lalamove.com` from Hong Kong sites because it serves multiple countries, and added `com.sankuai.sailor.courier` (Keeta Rider) to Hong Kong and 15 verified mainland China apps (`com.chinamworld.main`, `com.chinamworld.bocmbci`, `com.android.bankabc`, `com.bankcomm.Bankcomm`, `com.pingan.paces.ccms`, `com.yitong.mbank.psbc`, `com.Qunar`, `com.taobao.trip`, `com.wudaokou.hippo`, `com.douban.frodo`, `com.baidu.tieba`, `com.umetrip.android.msky.app`, `com.csair.mbp`, `com.rytong.ceair`, `cn.caocaokeji.user`) to direct China routing.
- VPN: while a stand-in route (`Outcome.STANDING_IN`) is active with the screen on, the route checker keeps the 2-minute check interval instead of sleeping 10 minutes, so a recovered preferred server is restored within 2 minutes; the 10-minute sleep applies only when all routes are `FINE`.
- VPN: in Hong Kong and Abroad (no main server), `NOT_IN_TUNNEL` after a `DEGRADED` ("No traffic") state now clears health back to `OK` immediately instead of leaving "No traffic" stuck until the next interval, and a network change detected mid-probe retries right away without counting a failed round.
- VPN: normalized 3-letter country codes (such as `HKG` or `JPN`) in preferred-country server selection and initial profile picking, and prevented initial automatic profile selection with untested servers from keeping a server skipped by auto-switch.
- VPN: in Mainland and Abroad splits without a main server, `proxiedNamesInChinaList()` now routes `geosite:category-ai-!cn` and `.hk` names (`domain:hk`) to non-CN DNS before AliDNS.
- AdBlock: added `r.openai.com`, `links.emails.international.lloydsbank.com` and `email.alerts.deutsche-bank.de` to the built-in email-link safety allowlist, preserved `waitingSessionId` when a background VPN restart throws during screen-off list refresh, guarded installed-app lookups against `PackageManager` exceptions, and added a copy fallback when `GeositeAdsReader` temp-file rename crosses filesystems.

## 1.1.0-rc.11 (versionCode 10100111) — 2026-12-29 — RELEASE CANDIDATE
VPN, AdBlock, app preset and battery audit fixes. Checked with the real Xray binary (26.11.9) and unit tests in CI, not on a physical device.
- VPN: in Hong Kong and Abroad (where other traffic goes direct), a failed direct-traffic check now marks the tunnel "No traffic" instead of leaving it shown as "Protected".
- VPN: guarded route-choice lookup (`currentOf`) against a server removed mid-session.
- AdBlock: removed `umengacs.m.taobao.com` and `umengjmacs.m.taobao.com` from the built-in CN ad list so they no longer conflict with the Umeng push-service allowlist.
- AdBlock: a phone clock set backwards no longer blocks filter-list retries until the clock catches up.
- Battery: while the screen is on and the core log pipe tracks new connections, the route checker sleeps 10 minutes instead of 2 minutes (6 wakeups/hour instead of 30; stalled connections still trigger a check immediately).
- App presets: added 6 verified Hong Kong apps (`hk.alipay.wallet`, `com.hsbc.payme`, `com.lalamove.hkg`, `com.lalamove.driver.hkg`, `com.gogox.consumer`, `com.gogox.driver`), `lalamove.com`, and 19 verified mainland China apps (separating `com.sf.activity` vs `com.sf.hmto`, `com.starbucks.cn` vs `com.starbucks.hk`, and `com.mcdonalds.gma.cn` vs `com.mcdonalds.mobileapp`).

## 1.1.0-rc.10 (versionCode 10100110) — 2026-12-28 — RELEASE CANDIDATE
AI abroad. Checked in tests, not on a physical device.
- VPN: with the place "Abroad", AI uses a server like in Hong Kong, because some countries do not allow it. Without a fitting server it goes direct until you add one.
- VPN: a new switch "AI through a server" below the places sends AI direct where it is allowed. The app remembers it for the next trip.
- If you are in "Abroad" while you update, AI stays direct until you turn the switch on.

## 1.1.0-rc.9 (versionCode 10100109) — 2026-12-28 — RELEASE CANDIDATE
Easier VPN pages. Nothing changes in how the VPN or the ad block works. Checked in tests and on rendered pages, not on a physical device.
- VPN: while no traffic gets through or after an error, "Fix it" is a real button and "Other server" next to it opens the server page.
- VPN: the servers are on the first screen of the server page. Who chooses the server is now one row: I choose, Fastest or One country.
- VPN: "Different routes" shows one way out per line, and turns yellow while another server stands in or a route has no connection.
- VPN: the total of a connection shows how long it has been running, such as "297 MB in 3 h 12 min".
- AdBlock: while nothing is connected, the page says that no ads are blocked and has the button to connect. Without a server it starts Ads only.
- AdBlock: lists from yesterday say "1 day ago".

## 1.1.0-rc.8 (versionCode 10100108) — 2026-12-28 — RELEASE CANDIDATE
Less battery for the VPN, and fixes from an audit of the VPN, the ad block and the routes. Checked in tests and with the same Xray version, not on a physical device.
- VPN: a server that stops while you use the phone is noticed from the traffic after about 8 seconds and tested at once, with every check interval, "Never" included.
- VPN: a route that works is tested every 10 minutes instead of every 2. Direct connections send no packets of their own to stay open, and changes of the signal alone wake nothing.
- VPN: during an outage the app waits between its tries as planned.
- VPN: AI sites opened inside a Chinese or Hong Kong app, such as WeChat, take the AI route.
- VPN: in the mainland, AI uses any server in a country that AI accepts, instead of going out through Hong Kong when there is none in Japan, Singapore or the other usual ones.
- VPN: in the mainland, the router, printer or NAS at home opens too.
- VPN: the page offers to connect again when the link of a server of a route changed, when a new server brought a route with it, or when you installed an app that has a route.
- VPN: losing the network no longer writes "All routes work again". A server that works but could not be measured no longer gets a made-up delay of 120 ms.
- VPN: a second tap on the tile or the widget right after the first one cancels the connection.
- VPN: a server with a country of three letters, such as HKG or JPN, is found by the routes.
- AdBlock: links in mails from banks, airlines, ticket shops and others open, such as Uber, Eventbrite, Ticketmaster, British Airways, Zoom, Monzo and Lloyds.
- AdBlock: the hosts with which Chinese apps sign in by phone number (China Telecom, Mobile and Unicom) are no longer blocked.
- AdBlock: rules of AdGuard that only change a page no longer block the whole site when you add such a list.
- AdBlock: a list that names your server or a resolver of this app cannot stop the VPN.
- AdBlock: new lists that arrive while you use the phone are applied when the screen goes off, not only at the next connection.
- AdBlock: lists older than a week are renewed in battery saver too, and after the clock was set back.
- AdBlock: the site check gives the same answer as the VPN for a site below both an allowed and a blocked one.

## 1.1.0-rc.7 (versionCode 10100107) — 2026-12-28 — RELEASE CANDIDATE
Only fixes, from an audit of the VPN and the ad block. Checked in tests and with the same Xray version, not on a physical device.
- VPN: AI, Hong Kong and China traffic is only moved to servers the running connection knows. Before, with more than three servers for a route, new test results could send it to one the connection did not have, and those sites stopped loading until the next connection.
- VPN: connecting again while it still connects no longer opens a moment in which apps use the normal network.
- VPN: a server with damaged settings no longer stops the whole VPN. It is not used, and if Xray refuses a server of a route, the VPN connects without it and the timeline names it. A link with a damaged REALITY page address no longer ends the app.
- VPN over Wi-Fi: a name that leads to this phone is refused for other devices too when that is only known after looking it up.
- VPN: gemini.google.com and similar sites keep the AI route when google.com is in your allowed sites.
- VPN: servers in Russia, Belarus, Iran, North Korea, Syria and Cuba are never picked for AI.
- VPN: a Wi-Fi login page no longer counts as a working route. Without direct traffic after a change of the network, the test runs again soon.
- VPN: when the phone does not start the process for server tests, the time to open a connection is no longer saved as the delay of a server.
- VPN: the notification says "Connected" only when it is. When another VPN app takes over, the page keeps saying so. Starting with the phone leaves a connection alone that Android made already.
- VPN: a server you add while connected no longer makes the one in use look like a backup.
- VPN: more apps use the Hong Kong route by themselves: ICBC (Asia), inMotion of CNCBI, Dah Sing Bank, VBrokers, Longbridge, ValueGB of SmarTone, Syfe, Eatigo, Ichiran, Trip.com and the betting app of the Jockey Club.
- VPN: 24 more Chinese apps go direct by themselves, such as Xianyu, Tmall, Quark, Fanqie, Hongguo, China Unicom, Mi Home and the ICBC app of the mainland.
- AdBlock: sites that lists only block inside other sites open again, such as simplyhired.com, jango.com and ahrefs.com, and links in mails from Constant Contact, Customer.io, Intercom and iContact work.
- AdBlock: a list against private DNS no longer cuts the name lookups of the VPN.
- AdBlock: each filter list says when it is not downloaded or when its last update failed. AdGuard exceptions and names with a comment behind them are read.
- AdBlock: the site check says when "Stop apps from going around it" is what blocks a site.

## 1.1.0-rc.6 (versionCode 10100106) — 2026-12-28 — RELEASE CANDIDATE
Two fixes for what a log from a phone with rc.5 showed.
- Settings: hiding the server tools also ends a refresh that is running. Before, it went on to the next servers and left their SSH sessions open.
- VPN: when other traffic goes direct and no route uses the main server, the timeline now says how the check after a network change or a long pause went.

## 1.1.0-rc.5 (versionCode 10100105) — 2026-12-27 — RELEASE CANDIDATE
Only fixes, from an audit of rc.3 and rc.4. Checked in tests and with the same Xray version, not on a physical device.
- VPN: a slow phone could still run a server test inside the VPN, and direct sites then lost the DNS of the VPN until it restarted. This never happens now. The test process gets more time to start, and if it does not, the app compares how fast the servers accept a connection.
- VPN: a server that makes the test process crash is not tested again inside the app.
- VPN: when your only server does not say its country, AI traffic no longer moves to another country because you add a server.
- VPN report: the host of a server in letters outside English is hidden too.
- AdBlock: an allowed site keeps its way out for devices that share the VPN over Wi-Fi too. A site with this phone itself as its address stays closed for them.
- AdBlock: when blocks cannot be counted for a while, the page says that it counts again after the next connection.
- Update: when the phone cannot read the saved logins at the first start, the app waits with hiding the server tools.
- App lock: messages that name a server wait until you unlock.
- App lock: a new install on a phone without working secure storage starts without a lock, like all others.
- Notifications: the one about the AI gateway opens Services. A tap counts once, and not again when Android restores the app.
- Configuration files: a file that hides the server tools closes the open SSH sessions, and one that shows them offers a PIN.
- Settings: "Show server tools" no longer says that checks end when they go on in the background.

## 1.1.0-rc.4 (versionCode 10100104) — 2026-12-27 — RELEASE CANDIDATE
Fixes the limits that rc.3 still named. Checked in tests and with the same Xray version, not on a physical device.
- VPN: server tests run in a process of their own. Before, a test moved the name lookups of direct traffic to the phone's own DNS until the VPN restarted, and sites that need the DNS of the VPN stopped loading. Blocks during a test are counted now too. The process ends 20 seconds after the last test.
- VPN: a server test that makes the core crash no longer ends the VPN.
- AdBlock: allowing a site only undoes the ad block. A site that goes direct because its address is in China or Hong Kong went through the VPN server after you allowed it.
- VPN: server links whose host name has an underscore or letters outside English are accepted.
- VPN report: the names of your SSH bookmarks are left out too.

## 1.1.0-rc.3 (versionCode 10100103) — 2026-12-27 — RELEASE CANDIDATE
The app can now be only a VPN with ad blocking. The tools for servers are one switch away, and nothing of them is deleted. Phones that already have servers in the app keep every tab, and their app lock stays as it is. Older configuration files can be imported. Checked in tests and with the same Xray version, not on a physical device.
- Settings: "Show server tools" shows or hides Home, Nodes, Services and Tools. Without them the app has three tabs, VPN, AdBlock and Settings, and opens on the VPN page. A new install starts this way. Importing a file with servers from an older version shows the tools.
- Hidden server tools rest: the periodic checks stop, open SSH sessions are closed, and no alert is sent when a server stops. "Keep checking in the background" keeps the checks. Filter lists are still updated.
- AdBlock: the page shows how many times something was blocked today and the latest blocked sites, and allows one with a tap. This replaces the recording, which restarted the VPN twice. Site names stay in memory, only the number of the day is saved.
- New install: three steps on the VPN page, add a server, choose where you are, connect. Without a server, ad blocking alone starts from there.
- App lock: it can cover only the server tools and the settings, so the VPN opens without a PIN. A new install has no lock until you set a PIN, and offers one when the server tools are shown for the first time.
- App lock: while only the server tools are locked, the VPN page shows nothing about the servers, and a tap on an alert notification asks for the PIN first.
- VPN: the core no longer writes the address of every connection to the system log of the phone, also not during a server test.
- VPN: a place chosen before the first server was added gets its routes when the servers arrive. Routes that work, and those you changed, stay.
- VPN report: the names of your own servers are left out.
- Configuration files hold the three new settings. A file that turns the app lock on without a PIN leaves it off on a phone that had none, and the preview says when a file hides the server tools.

## 1.1.0-rc.2 (versionCode 10100102) — 2026-12-27 — RELEASE CANDIDATE
Different routes now have backups, and the app learns which servers are steady. Configuration files of 1.0 and 1.1.0-rc.1 can be imported. Checked in tests and with the same Xray version, where servers were stopped and started again, not on a physical device.
- Different routes: when no server in the chosen country answers, AI uses a server in another country that the AI services accept. It is never sent direct or through Hong Kong, Macau or China. Without the Hong Kong server, Hong Kong sites and apps use the VPN server, or go direct where everything else goes direct.
- Different routes: a change of server no longer restarts the VPN, so other apps keep their connections. The first choice comes back after it worked in three checks in a row.
- Different routes: with backups to change to, the routes are tested every 2 minutes while the screen is on and every 15 minutes while it is off. A failure of the main server starts a test at once.
- Different routes: "Only use the chosen countries" keeps the behaviour of before. This traffic is then blocked when no server there works. It is off at first.
- VPN page: it says which country does not answer and what is used for now.
- VPN: where only the routes use servers, as in Hong Kong and abroad, a failure of the VPN server in use no longer restarts the VPN.
- Automatic switching: the app remembers on the phone how often each server failed and how fast it was, separately for Wi-Fi and mobile data and for four parts of the day. A server that often fails loses against a steady one that is a little slower. Old results fade within days.

## 1.1.0-rc.1 (versionCode 10100101) — 2026-12-27 — RELEASE CANDIDATE
The VPN page asks where you are and sets the routes for that place. Until you choose a place, nothing changes. Configuration files of 1.0 can be imported. Checked in tests and with the same Xray version, not on a physical device.
- VPN: "Where are you?" on the VPN page. Mainland: China direct, AI and Hong Kong through their own servers, everything else through the VPN server. Hong Kong: only AI through a server, everything else direct. Abroad: only Hong Kong through a server, everything else direct. Ads are blocked in all three.
- VPN: one tap is enough. A running VPN connects again with the new routes at once. Routes you change are kept for each place. Routes from before this version become the ones for the mainland.
- VPN: after a trip the VPN page offers the new place, read from the country of the mobile network. It needs no permission and never switches by itself. On Wi-Fi without a mobile network it says nothing.
- Different routes: "Everything else" can go direct. Site names are then looked up directly too, so sites answer with a server near you. While it is on, a kind of traffic can also be sent to the VPN server in use.
- SSH: while everything else goes direct, SSH does too, and uses the VPN server when the direct way fails.
- Configuration files hold the place, its routes and "Everything else".

## 1.0.1-rc.2 (versionCode 10001102) — 2026-12-27 — RELEASE CANDIDATE
Only the SSH library changes, to JSch 2.28.10. Saved settings and configuration files stay as they are. Checked in tests and with a local SSH server, not on a physical device.
- SSH: when much output arrived faster than the app read it, a part could be missing without an error. The versions before had this too, also 1.0.0.

## 1.0.1-rc.1 (versionCode 10001101) — 2026-12-27 — RELEASE CANDIDATE
Newer versions of three libraries and of the build tool. The app itself does not change, and saved settings and configuration files stay as they are. Checked in tests and with a local SSH server, not on a physical device.
- SSH (JSch 2.28.9): the server has to use the kind of host key that was agreed on, and a packet size it announces is limited.
- Settings and configuration files (Gson 2.15.0): bug fixes in reading and writing JSON.
- QR codes (ZXing 3.6.0): bug fixes.
- Build: Android Gradle Plugin 9.5.3.

## 1.0.0 (versionCode 10000200) — 2026-12-27
The first final release. Compared with rc.38 it holds only what a last audit of the whole app found. Saved settings and configuration files stay as they are. Checked in tests, with the same Xray version and in a local shell, not on a physical device.
- App lock: a dialog, such as the one of a configuration import, no longer opens above the lock screen. It appears after the unlock.
- App lock: a PIN can be set on Android 7. If the secure storage does not answer for a moment, a new PIN is still written completely.
- Files: if the connection stalls while a file is saved, the file on the server can no longer end up empty. A full disk or a folder with the same name is reported, and nothing is changed.
- Import: a failed import no longer loses logins that could not be read at that moment.
- VPN: servers with empty fields in the XHTTP `extra` settings can be used again. With "Different routes", a server that Xray refuses is left out and no longer stops the whole VPN.
- VPN: a retry after a failed start no longer replaces a Disconnect or a new server that was chosen at the same moment.
- Ads only: devices in the home network can be opened by their local name on Android 12 and older.
- Terminal: connecting again right after a disconnect waits until the old connection is cleaned up.
- Docker: Pull & Up gets 10 minutes instead of 1. Renewing certificates gets 3 minutes in the maintenance actions too.
- Google Cloud: the check for a reserved static IP no longer depends on a search filter.
- Release: final versions get their own tag and stay unchanged. The licence texts of the libraries are included.

## 1.0.0-rc.38 (versionCode 10000138) — 2026-12-27 — RELEASE CANDIDATE
The small findings of the audit of the whole app; all findings are now done. Saved settings and configuration files stay as they are. Checked in tests, not on a physical device.
- VPN: a new server key is taken over when servers are read from a node, also for a server that was saved before.
- VPN: an old "VPN consent required" notification goes away when the VPN starts, and a tap on it no longer turns the VPN off.
- VPN: if Android refuses to start the VPN, an interface that is still open is closed. Before, apps could stay offline behind it.
- VPN: when Chinese sites leave through another country, their names are asked there too, not at a resolver in China.
- LAN sharing: other devices cannot reach local services through a public name in any routing mode.
- AdBlock: a list with an http:// link is downloaded over https://. Before, it was accepted but never downloaded.
- SSH: changing the login while a connection starts no longer keeps a connection with the old login.
- Terminal: spaces at the start of a line are sent.
- Snippets get 60 seconds instead of 3, and renewing certificates gets 3 minutes instead of 8 seconds.
- Files: before a folder is deleted, the app says that everything in it goes too.
- Google Cloud: a reserved static IP is not changed, because Google would keep and bill it.
- AI gateway: the ports from the configuration are used, and an error page of Ollama no longer counts as online.
- Firewall: `ufw limit` rules are shown, and deleted rules go away.
- Release: the build has no write access to the repository, the Gradle download is checked, and the old APK stays available until the new one is there.

## 1.0.0-rc.37 (versionCode 10000137) — 2026-12-27 — RELEASE CANDIDATE
The medium findings of the audit of the whole app. Saved settings and configuration files stay as they are. Checked in tests, with the same Xray version and with a local SSH server on a computer, not on a physical device or with a real Cloudflare account.
- VPN: links with XHTTP `extra` or ECH keep these settings. Before, they were dropped, and such a server could not connect.
- VPN: devices in your home network are reached directly by name too, in the modes that leave the LAN out.
- VPN: servers that use only HTTP/3 are no longer called offline because TCP does not answer.
- VPN: with "best in country, then others", a backup server in another country stays while it is about as fast as the best one.
- VPN: if the engine stops again and again within minutes, the VPN is turned off and a notification says so. Before, it still said "Connected".
- VPN: "Reconnect" in the tunnel details uses the chosen server and does not pick another one.
- AdBlock: an outdated list that cannot be downloaded is tried again after 12 hours, not at every start, and only the lists in need are downloaded.
- Files: saving keeps the owner, the mode and links, and a lost connection during the upload no longer leaves half a file.
- Files: uploading and renaming no longer replace an existing file unasked. A file that is not UTF-8 text is not opened in the editor, because saving would damage it.
- Files: names with a space at the start or end work. Edits you discard do not come back.
- SSH: a command with more than 2 MB of output no longer blocks the other work on that connection.
- Cloudflare: changing an IP keeps the proxy setting, TTL and comment of the record. If several records share the name, only the one with the old address changes. A name outside the zone is refused.
- App lock: after Android ended the app, it always asks for the PIN, and open screens no longer show over the lock. A PIN that could not be saved is no longer reported as set.
- Diagnostics: the port scan shows its real number of ports, and an old result goes away when the host or port changes.
- Docker: Pull & Up and Restart ask first.

## 1.0.0-rc.36 (versionCode 10000136) — 2026-12-27 — RELEASE CANDIDATE
The most serious findings of an audit of the whole app: changing an IP, deleting files over SFTP, and traffic outside the VPN. Saved settings and configuration files stay as they are. Checked in tests, not on a physical device or with a real cloud account.
- VPN: when an automatic start fails and is tried again, apps wait inside the VPN. Before, they used the normal network for up to a few minutes while the notification said "Connected". "Ads only" does not hold them back. After the last try the VPN is off and a notification says so.
- VPN: if an automatic change to another server fails, the VPN goes back to the server it used before.
- Change IP: Google Cloud replaces the address only on the VM that really has it. Before, with several VMs, the IP of another one could be replaced.
- Change IP: it goes on when you leave the app, turn the phone or the app locks. Open Change IP again to see the result.
- Change IP: if the old IP was released but no new one was assigned, "Replace IP" again finishes the change. Before, that failed on Oracle Cloud.
- Change IP: for the server your VPN runs through, the cloud provider is contacted without the VPN. If that does not work, nothing is changed.
- Files: deleting a name with `*` or `?` deletes only that file or folder, not all that match.
- Files: a slow upload, delete or rename on one host no longer shows its files under another host.
- SSH: a login saved for one host no longer deletes the others when the secure storage of the phone does not answer for a moment.
- Terminal: a command typed without a connection is dropped if the connection fails. Before, it ran the next time you connected.
- REALITY SNI: closing the screen no longer stops the change between the server and the app.

## 1.0.0-rc.35 (versionCode 10000135) — 2026-12-27 — RELEASE CANDIDATE
If the VPN stops at night, you can see why in the morning. Saved settings and configuration files stay as they are. Checked in tests, not on a physical device.
- VPN: the list of events is kept on the phone for 7 days. Before, it was lost when Android ended the app.
- VPN: the list also says how each test went when you used the phone again or changed the network, when a route lost its connection, when the VPN was turned off, and on Android 11 or later why the app ended.
- VPN: new button "Share report" under More settings, "Events and report". The file has the events, the VPN settings and the app log, without server addresses and passwords.
- VPN: the VPN tab says when the phone blocks background use, or when Android ended the app while the VPN was on, and opens the matching phone setting.

## 1.0.0-rc.34 (versionCode 10000134) — 2026-12-27 — RELEASE CANDIDATE
The servers of "Different routes" are now checked and repaired like the main one. Saved settings and configuration files stay as they are. Checked in tests and with the same Xray version on a computer, not on a physical device.
- Different routes: when you use the phone after a pause, change the network or the VPN tests its server, each route is tested through its own server too. Before, a dead connection to the server for AI or Hong Kong left those apps offline while the VPN looked fine.
- Different routes: if a server answers but its route has no traffic, the VPN connects again by itself. If the first server is down, another one in the same country takes over.
- Different routes: a country that no server reaches is named on the VPN tab, and the test is repeated until it works again.

## 1.0.0-rc.33 (versionCode 10000133) — 2026-12-27 — RELEASE CANDIDATE
No internet after a night with the VPN on, and the findings of an audit of the VPN, its routes, running in the background and ad blocking. Saved settings and configuration files stay as they are. Checked in tests and with the same Xray version on a computer, not on a physical device.
- VPN: it comes back after an app update if it was on. Before, Android ended it for the update and nothing started it again.
- VPN: a start that fails while nobody is looking is tried three more times. If the VPN still ends by itself, a notification says so and connects again with one tap.
- VPN: when you use the phone after a pause, the connection is tested and repaired at once. Before, only some of the choices for changing servers did that, and with one fixed server a dead connection was never repaired.
- VPN: a connection that died while the phone slept is given up after 20 seconds. Before, an app could wait for up to 15 minutes.
- VPN: sites still open when the provider of the ad-blocking DNS cannot be reached.
- VPN: when the secure storage of the phone does not answer for a moment, the saved servers stay. Before, they were deleted.
- VPN: Local proxy no longer leaves the phone offline while Android blocks connections without VPN.
- Different routes: a second server that did not answer last time no longer stands in for the first. Sites you send to China directly are looked up in China, and Hong Kong and Google sites no longer are.
- Different routes: corrected some app and site names in the built-in AI and Hong Kong lists.
- Ad blocking: "Always block" now works for a site below one that you allow.
- Ad blocking: a list you just turned on is downloaded even if another download was waiting, and an update no longer deletes a list added meanwhile.
- Ad blocking: login codes by SMS of apps that use MobTech are not blocked. Checking a site now also names the limit for all lists together.

## 1.0.0-rc.32 (versionCode 10000132) — 2026-12-26 — RELEASE CANDIDATE
Longer built-in lists for the different routes. Saved settings and configuration files stay as they are. Checked in tests, not on a physical device.
- VPN: Hong Kong apps are now found automatically, as AI and Chinese apps already were: banks, wallets, government, transport, shopping, food, TV, news, phone companies, hospitals and schools. More than 300 apps are listed by name, and every app whose package name starts with "hk." counts as well.
- VPN: about 80 more AI apps are recognised, also by the "AI & Agents" group on the Apps page. ChatGPT, Claude and Gemini were known before.
- VPN: more than 140 AI sites that the bundled site database does not have, such as character.ai, suno.com, runwayml.com and replit.com, now take the AI route. About 100 more Hong Kong sites without a .hk address take the Hong Kong route.
- VPN: Doubao, Kimi and DeepSeek count as Chinese apps, because they work without a VPN.
- Apps you added to a route or took out of it stay as you left them.

## 1.0.0-rc.31 (versionCode 10000131) — 2026-12-26 — RELEASE CANDIDATE
AI, Hong Kong and China can each take another way out while everything stays behind the ad blocking. Off until you turn it on; saved settings and configuration files stay as they are. Checked in tests and against the same Xray version on a computer, not on a physical device.
- VPN: new page "Different routes". Send AI to one country, Hong Kong to another and China directly; all other traffic uses the server you chose. The first time it suggests Japan for AI, Hong Kong for Hong Kong and direct for China, as far as you have servers there.
- Ads are blocked before a route is chosen, so also in apps that connect directly, such as Douyin.
- AI apps and Chinese apps are found automatically. You can add or remove apps for each route and add your own sites. Recognising apps needs Android 10; sites work on every version and with Local proxy too.
- With two or more servers in a country the second one stands in while the first cannot be reached. Traffic never moves to another country: without a working server there it is blocked.
- A site on your allow list keeps the route of its kind or its app.

## 1.0.0-rc.30 (versionCode 10000130) — 2026-12-26 — RELEASE CANDIDATE
SSH goes through the VPN, and the last older findings of the audits. Saved settings and configuration files stay as they are. Checked in tests and against the same Xray version on a computer, not on a physical device.
- SSH: while the VPN is on, SSH, file transfer and node checks to public addresses go through the VPN server. Before, the app always connected directly, so a firewall that blocks SSH also blocked it with the VPN on. If the way through the VPN gives no answer, the direct one is used. Home network and Tailscale addresses stay direct, and "Ads only" has no server to go through.
- SSH: with "Bypass LAN, CN & HK" SSH to Hong Kong goes through the server too; only servers in China are reached directly.
- Adding a node and changing how nodes are reached now also find a node that answers only through the VPN.
- Services: an offline node no longer lists its old containers as running. A system service that crashed is shown under "Problems".
- Home: containers that are unhealthy count as a problem, one that finished normally does not. This is the same count as on the Services tab.
- Tools: "Renew certificates" and "Reload firewall" fail when the server says so. Before, a failed renewal, or a firewall that is off, was reported as done.
- Tools: stopping a task and starting the next one at once no longer shows the next one as finished.
- Settings: leaving the page during "Reset to built-in data" no longer leaves the other tabs on the old data.
- Nodes: turning the phone while changing the IP keeps the chosen kind of address.
- VPN: the repair sheet and the questions before removing or sharing a server are in Chinese too, and in plain words.

## 1.0.0-rc.29 (versionCode 10000129) — 2026-12-26 — RELEASE CANDIDATE
Fixes from an audit of the redesigned Home, Nodes, Services, Tools and Settings. Saved settings and configuration files stay as they are. Checked in tests and rendered screens, not on a physical device.
- Nodes: the colour of a node, its problems, the "Problems" filter and the order of the list now agree. An offline node shows only "Offline", not numbers from before.
- Nodes: a node that answers but sends no data says "No data over SSH" instead of "SSH login failed". The time of the last check in the node sheet keeps counting.
- Home: a disk or memory that is only filling up says when it will be full ("Disk full in ~50h") instead of "almost full".
- Home: with every alert snoozed or muted it says "No new alerts" and how many are hidden, instead of "Everything is fine". The alerts sheet does the same.
- Home and Services: a service that is not set up no longer counts as "not checked". A certificate that is not trusted is shown, and the next one to expire is named.
- DNS: records that were not checked are no longer counted as wrong. A node without a DNS name raises no alert.
- AI: only the gateways you set up are counted, a gateway that is down is named, and no time is shown before the first check.
- Services: a container that finished normally is no problem; one that was killed is, and says so.
- Services, Tools and Network: an error shows above the list, wherever you have scrolled to.
- Tools: tasks a node cannot run are listed below the others. The question before a risky command no longer claims it deletes data.
- Network: speed tests state the real amount of data, sending and receiving together.
- Settings: Back asks before it drops keys or passwords that are not saved.
- Settings: a check that waits for a network is shown and can be stopped. "Notify me" is there without background checks too, and an old result no longer hides a newer one.
- Settings: Cloudflare says when the Zone ID is missing, SSH sign-in knows about nodes with their own, and the interval includes the battery saver.

## 1.0.0-rc.28 (versionCode 10000128) — 2026-12-26 — RELEASE CANDIDATE
Fixes from an audit of the new VPN tab. Saved settings and configuration files stay as they are. Checked in tests, not on a physical device.
- Apps: "Only chosen apps" and "All except chosen apps" each keep their own list. Before, changing between them kept one list and so reversed its meaning: apps chosen for the VPN went around it.
- Server: choosing "Fastest", or another country, while connected tests the servers and switches at once instead of at the next test (30 minutes by default).
- Server: each choice remembers its switch. Looking at "Fastest" and going back to "I choose" no longer turns the backup server on again.
- Server: while a backup is in use, the list shows "Backup in use" and "Your choice". "Apply and reconnect" no longer makes the backup your choice.
- Home: before connecting, an automatic choice shows its rule ("Fastest in Japan") instead of a server it may not use. When the server in use is in another country, the row says so.
- Add a server: a wrong link or a failed subscription is explained below the field; the message used to be hidden behind the sheet.
- Add a server: "Get from my nodes" also adds the VPN servers it finds on your nodes. Before, it only updated saved ones.
- More settings: the test interval is greyed out when no tests are needed. Ads only no longer says "Tap to block ads" while it is starting.

## 1.0.0-rc.27 (versionCode 10000127) — 2026-12-26 — RELEASE CANDIDATE
Last part of the redesign: Settings, alerts and the other sheets. Saved settings and configuration files stay as they are. Checked in tests and rendered screens, not on a physical device.
- Settings: a list that shows what is set, instead of one long page. A row opens its page; Back returns to the list.
- Settings: SSH sign-in and Cloudflare have their own page and their own Save button.
- Settings: export and import are two short lists. "Stop this check" stops only the check that is running; before, it also turned the background checks off.
- Settings: clearing the Google Cloud key asks first. The shortcuts to the DNS sheet and the NOC wall are gone; both are still on their tabs.
- Alerts: each alert is in plain words with one main action and Snooze. Open node and Mute are in its menu.
- Logs: filter, state and Pause are always in the same place; Copy is in the title bar.
- Changing the IP of a node, DNS, node traffic, Tailscale access rules, proxy link and network diagnostics: plain words instead of technical ones.

## 1.0.0-rc.26 (versionCode 10000126) — 2026-12-26 — RELEASE CANDIDATE
Second part of the redesign: Services and Tools. Settings and configuration files stay as they are. Checked in tests and rendered screens, not on a physical device.
- Services: containers and system services are listed per node, nodes with something broken first. States are in plain words ("Stopped 2 hours ago with error 1"). Log, Restart and Stop are in the menu of a container.
- Services: AI gateway, certificates and DNS are three rows. The VPN card is gone; the VPN has its own tab. The Proxy, AI and Monitoring filters are replaced by Problems, Containers and System; search finds the rest.
- Services: a container that keeps restarting or reports itself as unhealthy counts as a problem; it used to be shown as running. An AI gateway with only one endpoint no longer counts as half broken.
- Tasks: every task says what it does, and tasks a node does not support are left out. The result appears at the top instead of below the list.
- Speed: two buttons, "Test speed" and "Latency"; the large and custom test and route tracing are in the menu. A node takes one row.
- Terminal: text size, screen size, startup command and Copy SSH command are in one menu.

## 1.0.0-rc.25 (versionCode 10000125) — 2026-12-26 — RELEASE CANDIDATE
The design of the VPN tab comes to the rest of the app. First part: Home, Nodes and the page of a node. Settings and configuration files stay as they are. Checked in tests and rendered screens, not on a physical device.
- Home: starts with what needs attention. Each problem is named in plain words ("Disk almost full") and opens its node.
- Home: services that work take one line; only broken ones are listed. Load is one card with the average and the busiest node instead of six tiles.
- Home: the VPN card uses the same status words as the VPN tab. The Tailscale card is hidden when Tailscale is not installed.
- Nodes: a card says what is wrong and shows no empty numbers for an offline node. Copy IP and Edit are in its menu. Only regions that have nodes are offered as a filter.
- Node page: state and age of the data in one line, four everyday actions, and a "Tools" list that explains the rest.

## 1.0.0-rc.24 (versionCode 10000124) — 2026-12-26 — RELEASE CANDIDATE
Second part of the new VPN page: Apps, Block ads and More settings. Settings and configuration files stay as they are. Checked in tests and rendered screens, not on a physical device.
- Apps: choose "All apps", "All except chosen apps" or "Only chosen apps". A tap on a group (AI, Google, browsers and more) adds its apps, another tap takes them out. Before, a tap replaced the whole choice.
- Apps: the list shows app icons, and a tapped app stays where it is instead of jumping to the top.
- Apps: everything on this page is now also in Traditional Chinese.
- Block ads: the main switch is in the title bar. "What to block" and "Stronger blocking" say in plain words what each setting does.
- Block ads: filter lists have their own page. "Site or app not working?" too, with recording, a site check and your own allowed and blocked sites in one place.
- More settings: plain names for the connection type and the test interval.

## 1.0.0-rc.23 (versionCode 10000123) — 2026-12-26 — RELEASE CANDIDATE
New VPN page. Settings and configuration files stay as they are. Checked in tests and rendered screens, not on a physical device.
- The four tabs are gone. The VPN page shows the connection and then one row each for server, traffic, apps and ad blocking, with the current value. A row opens its page; Back returns.
- Server: one page for choosing and managing servers. "I choose", "Fastest" and "Fastest in one country", each with one switch, replace the six rules.
- Tapping a server now always keeps it. Under an automatic rule, the next speed test used to replace the server you had just picked.
- Tapping the server that is already in use no longer restarts the connection.
- All ways to add a server are behind the + button. Edit, share, sync, own traffic setting and remove are in the menu of each server.
- Traffic: the choices say what they do, for example "All except my local network", and the change can be applied from the same sheet.
- Hotspot sharing, battery, server tests and expert options moved to More settings.
- The country choice starts with a country that has servers.

## 1.0.0-rc.22 (versionCode 10000122) — 2026-12-25 — RELEASE CANDIDATE
Fixes from a debugging and a testing pass over rc.21. Reproduced with the app's own service in tests and the real Xray core, not on a physical device.
- VPN: choosing a server while an automatic check was finishing, or a core that stopped with the screen off, could leave the app on "Connecting" with nothing connected. An automatic restart now waits for a running start.
- VPN: a server that Xray refuses to load no longer ends the running connection. The app now knows Xray's rules for VLESS and Trojan without TLS, damaged IDs and keys, VLESS encryption, XHTTP modes and Shadowsocks 2022 keys, and says what is wrong.
- VPN: when a server is refused, the status stays with the connection that still runs instead of showing an error.
- VPN: a connection started without a network (after a restart, in airplane mode) is checked as soon as a network appears.
- VPN: turning the screen on during an outage checks at once. Choosing a server soon after an automatic switch no longer delays failover by up to 2 minutes.
- VPN: XHTTP over HTTP/2 has its ping every 45 seconds back. Without it (rc.21), requests could hang for 30 seconds after an idle connection had died. The other savings of rc.21 stay.
- VPN: Shadowsocks links with percent-encoded text or keys without padding work, a transport that Shadowsocks cannot use is named, and a subscription that starts with a byte order mark keeps its first server.
- AdBlock: a damaged copy of the ad database is replaced at the next start instead of stopping every connection.
- Import: an encrypted export with many servers (about 600 or more) can be imported again.
- Import: "Replace" with a file that has no server links keeps the servers of the phone.
- Export: AdBlock list addresses with a login or token are only in the encrypted part.

## 1.0.0-rc.21 (versionCode 10000121) — 2026-12-25 — RELEASE CANDIDATE
Battery use while the VPN or AdBlock is on. Measured with the real Xray core, not on a physical device.
- Idle connections are checked every 4 minutes instead of every 45 seconds, on every server type and on direct traffic. Chat and push apps keep such connections open all day, and each check used the mobile radio.
- XHTTP servers no longer get an extra ping every 45 seconds (every 10 seconds with HTTP/3; now 25). A connection that stops answering is dropped after 30 seconds.
- The status dots on the dashboard and the terminal card move only while something is loading or connecting. Before, they redrew the screen all the time.

## 1.0.0-rc.20 (versionCode 10000120) — 2026-12-25 — RELEASE CANDIDATE
Fixes from an audit of the VPN servers, the AdBlock data, battery use and configuration import. The DNS changes were checked with the real Xray core; nothing was checked on a physical device.
- VPN: when no server has traffic, the next check comes after 15 seconds and then less and less often, and at once when the network returns or the screen turns on. Before, it could take minutes.
- VPN: "Manual + Failover" keeps your chosen server selected while a backup carries the connection. "Manual Lock" keeps checking a server without traffic.
- VPN: importing a link or subscription again updates saved servers whose keys or options changed. Name and own settings stay.
- VPN: a server that Xray cannot use is refused before the running connection is stopped. Shadowsocks links with a plugin now say that they are not supported.
- AdBlock: allowing one site no longer sends every name to an unfiltered DNS server, and no longer turns off DNS blocking for the whole ad database.
- AdBlock: links in e-mails (password resets, order updates) that go through nine mail services work. You can still block those services yourself.
- AdBlock: the site recorder also finds sites that are on several lists or refused by the ad-blocking DNS.
- AdBlock: one unreachable list no longer stops the others from being used. Lists on GitHub have a second download address for networks that block GitHub.
- AdBlock: "Keep push services" also covers Umeng and one more JPush host. Subdomains of a listed site no longer take up room in the lists.
- Battery: background jobs close their SSH sessions, a live log stops while the app is not visible, SSH keepalives are slower in the background, and automatic checks test fewer servers while Low-Power Mode is on.
- Battery: the VPN tab links to the Android battery setting while Android may restrict OpsDeck.
- Import: a file without a password, key or token no longer erases the one on the phone.
- Import: merging the same server from another phone updates it instead of adding a copy. Blocked and allowed sites of both phones are joined.
- Import: the preview names the VPN settings that change and the servers that cannot be restored, and warns about LAN sharing, app lock and SSH host key checking. A setting with a wrong value is reported.
- Export: the switch says that VPN servers are included only with a password, the password is entered twice, and an export without them says so. A failed export leaves no empty file.

## 1.0.0-rc.19 (versionCode 10000119) — 2026-12-25 — RELEASE CANDIDATE
- Internal: the 423-line function that wrote the VPN configuration is split into DNS and routing decisions, shared sections and assembly. The DNS code existed twice and now exists once. Output is byte-for-byte the same in 14,208 compared configurations.
- Pasting the link of a server that is already saved now leaves Ads only mode, like every other way of choosing a server.

## 1.0.0-rc.18 (versionCode 10000118) — 2026-12-25 — RELEASE CANDIDATE
- Auto-switch: new "Skip Hong Kong & China servers" switch, off by default. When it is on, automatic switching never picks a server tagged HK or CN, because many AI services refuse access from there. Servers you choose yourself, and a preferred country you set to HK or CN, still work. Servers without a country are listed on the card, because they cannot be recognised.
- Auto-switch: when no server is reachable, the card now says why it did not switch.

## 1.0.0-rc.17 (versionCode 10000117) — 2026-12-25 — RELEASE CANDIDATE
Fixes found by running the real Xray core and OpsDeck's own configuration in a simulated China / Hong Kong network. Not checked on a physical device.
- Privacy: when a VPN server was entered by name instead of IP address, the name of every site you opened was also sent unencrypted to AliDNS (223.5.5.5), outside the VPN. AliDNS is now asked only for the server's own name and, in the China bypass modes, for Chinese sites.
- gRPC servers recover about 11 seconds after the phone changes network. Before, requests could hang for more than 30 seconds.

## 1.0.0-rc.16 (versionCode 10000116) — 2026-12-25 — RELEASE CANDIDATE
Fixes from an Android UI design review. Not checked on a physical device.
- VPN: starting "Ads only" from the AdBlock tab now asks first while a VPN is connected, because traffic then goes directly to the internet.
- VPN: choosing a server in the Servers tab, or scanning one that is already saved, leaves Ads only mode, as it already did on Connect.
- VPN: each tab keeps its own scroll position.
- VPN: the power button, title and frame always show the same state colour. "No Traffic" is no longer framed in green.
- VPN: each server has a "Routing" menu instead of a chip that stepped through hidden values.
- Switches that are off and text field borders are clearly visible, and small status chips are easier to read, in both themes.
- Tools: upload is blue and download is violet everywhere on the Speed screen.
- Large fonts: navigation labels and tabs no longer wrap or get cut off at 150%.
- Wording: "Block Ad Only" is now "Ads only", "VPN Config" is "Servers", and "No Routing" is "All via proxy".
- Servers are a radio list, choices between two or three options look the same everywhere, and setting text keeps clear of its switch.

## 1.0.0-rc.15 (versionCode 10000115) — 2026-12-25 — RELEASE CANDIDATE
Fixes hotspot / LAN sharing and prepares for a future Xray core. Not checked on a physical device.
- VPN: turning on "Share VPN to Hotspot / LAN" no longer stops the VPN and Block Ad Only from starting. Xray refused a guard rule that was already covered by another one. Devices on the network still cannot reach services on the phone itself.
- Xray: the two settings that Xray is going to remove are replaced. The `blackhole` outbound is now `freedom` with a blocking firewall rule that closes at once, and `freedom.domainStrategy` is now `sockopt.domainStrategy`. Blocking and direct traffic work as before.
- CI: every change now starts the app and the real Xray tunnel on an Android 15 emulator.

## 1.0.0-rc.14 (versionCode 10000114) — 2026-12-24 — RELEASE CANDIDATE
The remaining findings of the UI/UX review. Not checked on a device.
- AdBlock: the tab starts with "Site or app not working?". It checks a domain, or records for up to 5 minutes which domains are being blocked, each with an Allow button. Recording is off until started, restarts the tunnel when it starts and ends, and keeps only blocked domains, in memory. The core's own log also names other sites while recording; it stays in the private cache, is emptied every 1.5 seconds and is deleted afterwards.
- AdBlock: allowing or blocking a domain while connected offers "Apply now", because the running tunnel keeps its old rules until it restarts.
- VPN: the server list comes right after the main card, with "Test latency" next to it; "Auto-switch" is collapsed below. Tapping a server while connecting now moves to that server instead of only changing the highlight.
- VPN: latency shows its age, and a result older than a day loses its colour. Modes and options use neutral tags, so green only means a good result.
- VPN: sharing to hotspot / LAN asks first, because it has no password, and shows an amber "LAN open" chip while active.
- VPN: the top bar on this tab shows the VPN state, and its refresh button tests latency instead of probing nodes.
- VPN config: Sync, Share QR and Remove moved to a menu, so every button has a full-size target.
- Terminal: password prompts switch the input row to a hidden field that is not added to the history; a key button does the same by hand.
- Text is at least 12sp. The home-screen widget has a larger button with dark, readable text.
- Traditional Chinese for the VPN Connect, Config and AdBlock tabs and the widget. It follows the phone language; Android 13+ can set it per app. The server editor, Per-App, recovery and SNI screens, notifications and everything outside VPN are still English.
- Wording: "Real MS" is now "latency", "Sub" is "Import", "Mux" is "tmux", "Maint." is "Tasks", and the alert action "Prune logs" is "Show disk usage", which is what it does.

## 1.0.0-rc.13 (versionCode 10000113) — 2026-12-24 — RELEASE CANDIDATE
Usability fixes from a UI/UX review, plus an audit of the Xray 26.12.22 update. Not checked on a device.
- Xray: REALITY servers since Xray 26.9.9 drop the edge, android, ios, 360, qq and some randomized fingerprints. Profiles with those now connect as chrome, and the editor offers only the ones that work.
- Xray: links with `allowInsecure=1` no longer stop the core from starting. The certificate is always verified, because Xray removed the option; self-signed servers need a certificate pin (`pcs`, optionally `vcn`) in the link, which is now supported.
- Xray: `flow=none`, a padded REALITY key, a spiderX without `/`, an unknown fingerprint and an upper-case flow or XHTTP mode no longer break a profile.
- Xray: settings that the core has removed (h2 transport, XTLS, old Shadowsocks ciphers, old flows, REALITY over WebSocket) now give a clear message. The editor no longer offers h2.
- VPN card: shows when the saved mode is Block Ad Only instead of a server name, has a "VPN / Ads only, no VPN" selector while disconnected, and reads "Ads Blocked · No VPN" instead of "Protected" in that mode. Picking a server switches back to VPN.
- Cloud IP rotation: Auto-Rotate now asks first, names the IP that is given up and what gets updated, sits below the options that control it, and shows "Requesting a new IP" instead of the old address.
- Alerts: "Sync UFW" asks before reloading the firewall, like the same action in node details.
- Home: "Import Config" opens Settings › Backup, where the import is, instead of Tools.
- Terminal: arrow keys (now including ← and →) go to the server when the input row is empty, so shell history, vim and htop can be navigated; application cursor mode is supported. While a command is typed, ↑/↓ still browse the app's history.

## 1.0.0-rc.12 (versionCode 10000112) — 2026-12-24 — RELEASE CANDIDATE
Xray core v26.12.22, AdBlock fixes and refreshed rules. Not checked on a device.
- Xray core: bundled core updated from AndroidLibXrayLite v26.11.9 to v26.12.22, which also brings newer `geosite.dat` / `geoip.dat`. The new core refuses the nested `vnext` / `servers` outbound form, so VLESS, VMess, Trojan and Shadowsocks outbounds are now written with flat `settings`; the ignored `mux` block is gone and WebSocket uses its own `host` field.
- AdBlock rules refresh: 58 more hosts in CN Apps Ad-Free and 2 in Global Ad-Free, each live in DNS and on at least two independent public lists.
- AdBlock fixes: allowing a subdomain now works when its parent is blocked (the parent moves from the DNS sinkhole to the routing block); allowed China / `.hk` domains keep their direct route in the bypass modes; the DNS sinkhole holds 20,000 domains instead of 2,500, enough for all default lists; remote lists can no longer block `t.co` or country suffixes such as `com.cn`; a list that suddenly loses over 75% of its rules keeps the previous cache; "Test a domain" reports a blocked parent above an `@@` exception correctly; new opt-in "Keep push services" switch for JPush and Getui.
- Release: the GitHub release title now shows the app version.

## 1.0.0-rc.11 (versionCode 10000111) — 2026-12-19 — RELEASE CANDIDATE
Hotspot/LAN proxy sharing, expanded Douyin/CN AdBlock coverage, and VPN audit bug fixes. Not checked on a device.
- Hotspot / LAN proxy sharing: opt-in `allowLanProxy` (off by default, no plaintext password) exposes unauthenticated `0.0.0.0:10808` (SOCKS5) and `0.0.0.0:10809` (HTTP) proxies across `TUN_VPN`, `PROXY_ONLY`, and `Block Ad Only` modes while keeping `TUN_VPN`'s internal `http-in` isolated on authenticated loopback. Adds a strict loopback SSRF guard (`127.0.0.0/8`, `::1/128` -> `block`), `VpnLanShareHelper` interface/RFC1918 discovery, UI controls with copyable proxy addresses in `VpnRoutingAndBatteryCard`, and a `LAN :<port>` chip in `VpnHeroPowerCard`.
- AdBlock coverage audit: expanded `CN` built-in list from 94 to 344 validated domains (Douyin/ByteDance/Pangle/OceanEngine/VolcEngine, Kuaishou, Xiaohongshu, Tencent GDT, Baidu, Alibaba/Taobao/Tanx/Youku, JD, Meituan, Pinduoduo, Bilibili, Zhihu, Weibo, iQIYI, MangoTV, NetEase, and OEM ad SDKs), removed 5 risky ByteDance entries, added 10 anchored RE2 `CN_REGEX_PATTERNS`, enabled `awavenue_ads` by default, added optional `anti_ad`, expanded strict DoH/HTTPDNS guards (excluding WeChat/Alibaba core HTTPDNS), scoped remote `# allow=` strictly to remote lists, and tracked `# geosite_deduped=0|1`.
- VPN audit & bug fixes: added `1.0.0.1` bootstrap fallback in CN bypass and enabled `http-in` sniffing; quoted `dnsDomain` and bracketed IPv6 `NODE_IP` in `SshCommandCatalog`; cleaned up cancelled `XrayCoreBridge.startWithTimeout` attempts and added async core stop; snapshotted underlying networks before `stopCoreKeepTun()` and used async core stop in `OpsDeckVpnService.onDestroy()`; reused failed `aliveMs` in `VpnAutoSwitchCoordinator`; returned `DELAY_UNREACHABLE` on double probe failure and used `AtomicReference` for `lastProbeError` in `VpnServerSwitchEngine`; fixed idle `0 B/s` skip condition in `VpnTrafficMonitor`; checked `TunnelRouter.hasReadyStartTarget` before `VpnService.prepare()` across tile/widget/toggle entrypoints; preserved advanced URI fields in `VpnProfileEditorFields`; protected active `Block Ad Only` sessions when editing profiles; hid Ping during `Block Ad Only`; and fixed the `VpnTunnelSheet` hero button for `adBlockOnlyMode`.

## 1.0.0-rc.10 (versionCode 10000110) — 2026-12-19 — RELEASE CANDIDATE
VPN Per-App presets overhaul, custom GeoIP routing, and AdBlock audit + usability improvements. Not checked on a device.
- VPN Per-App Proxy: 8 curated presets including Claude Duet (`com.anthropic.aibo`), publisher-prefix auto-detection, Replace/`+ Add` merge, New AI Apps banner, and saved custom presets (`VpnPerAppController`).
- VPN routing: added `Bypass LAN, CN & HK` mode and custom GeoIP direct bypass (`geoip.dat`) for 12 countries while pinning `geosite:google` and `geosite:category-ai-!cn` to proxy.
- AdBlock audit fixes: user allowlist (`customAllowedDomains`), cross-list `@@` exception merging, 60k cap warning banner, remote-only manual freshness check, consent-first `Block Ad Only` persistence, `blackhole` `"none"` TLS teardown, non-CN `1.0.0.1` bootstrap fallback, LAN/Tailnet bypass before UDP 443 block in `Block Ad Only`, atomic worker writes, and orphan custom cache pruning.
- AdBlock rc.10 improvements: default-on independent `Block Ad Only filters all apps` scope, 2,500-domain DNS sinkhole priority budget, browser DoH canary (`use-application-dns.net`) + optional `tun-in`-scoped Strict DNS Guard (external DoT `:853` & DoH `:443`), standalone `Xray Geosite Ads` toggle with live rule count, accurate deduplicated `Global Ad-Free` count, live Hero card rule-count chip, Domain Inspector ("Test a domain" with 1-tap Allow/Block), and optional screen-off auto-apply after Wi-Fi list refresh.
- Architecture: extracted `AdBlockBuiltinDomains`, `XrayAdBlockConfigSupport`, `AdBlockDomainInspector`, and `VpnAdBlockController` to keep all main Kotlin files comfortably under the 900-LOC gate.

## 1.0.0-rc.9 (versionCode 10000109) — 2026-12-16 — RELEASE CANDIDATE
Fixes before the repository goes public. Not checked on a device.
- CI: workflows run on GitHub-hosted `ubuntu-latest` runners (no self-hosted runner), so pushes and pull requests
  from forks run safely in GitHub's sandbox.
- Release: the rolling `OpsDeck-pre` workflow no longer builds or uploads a private-flavor APK, and it stops
  before publishing if any private file lands in `dist/`.
- App lock: turning the lock on with a saved custom PIN applies at once instead of asking for a new PIN again.
- App lock: reading the PIN state no longer writes settings. The custom-PIN marker for installs from before rc.4
  is written once when the app starts.
- App lock: when the PIN data can't be read and the phone has no screen lock, the lock screen offers a
  "Set up screen lock" button and checks again when you come back, so the app can be unlocked without a restart.
- New `Rc9PublicCiSafetyTest` and `Rc9AppLockTest`.

## 1.0.0-rc.8 (versionCode 10000108) — 2026-12-16 — RELEASE CANDIDATE
Architecture step 4 of 4. No new features and no behaviour change. Not checked on a device.
- Two new Gradle library modules, both free of Android and app types:
  - `:core:ssh`: `SshRoutingPolicy` (now works on plain host, IP and port values; the `FleetNode` versions stay in
    the app), `SshCommandCatalog` and `CommandLogFingerprint`.
  - `:core:vpn`: `XrayConfigBuilder`, `XrayOutboundBuilder`, `ProxyUriCodec`, `ParsedVlessConfig` and `VpnRoutingMode`.
- `SshCommandCatalog.extractXrayVlessUri` takes the fleet DNS domain as an argument instead of reading the app
  catalog itself.
- New `CoreLog` hook in `:core:common`; the app routes it to `SafeLog`, so core debug logs keep the same redaction.
- Each new module has its own unit tests (`CoreSshModuleTest`, `CoreVpnModuleTest`), and CI and the release build
  run them. `Rc8CoreModulesTest` fails the build if a core module gains an Android or app-only reference.
- `verifyQualityGate` now scans `:core:common`, `:core:ssh` and `:core:vpn` as well as the app.

## 1.0.0-rc.7 (versionCode 10000107) — 2026-12-16 — RELEASE CANDIDATE
Architecture step 3 of 4. No new features. Not checked on a device.
- SFTP write, upload, new folder, rename and delete now return their failure reason with the call itself
  (`SftpResult`). The global `SshEngine.lastWriteError` is removed, so two file operations running at the same
  time can no longer show each other's error text.
- An empty error from the remote command now falls back to the plain message (for example "Rename failed for …")
  instead of showing a blank error.
- New `Rc7SftpPerCallErrorTest`; the SFTP write integration test now checks the returned result.

## 1.0.0-rc.6 (versionCode 10000106) — 2026-12-16 — RELEASE CANDIDATE
Architecture step 2 of 4. No new features and no behaviour change. Not checked on a device.
- Files close to the 900-line quality gate were split. The largest main Kotlin file is now 832 lines.
  - `OpsDeckVpnService` (894 → 823): core config JSON, status message and snapshot building moved to
    `vpn/VpnCoreLaunchSupport`.
  - `SshConnectionManager` (894 → 813): the pool slot is now `model/SshPoolSlot` with its own touch,
    detach, lockout and backoff helpers.
  - `DashboardScreen` (854 → 564): health cards moved to `DashboardHealthCards.kt`.
  - `MetricsScreen` (865 → 542): traffic, benchmark and traceroute parts moved to `MetricsScreenParts.kt`.
  - `ActionsScreen` (881 → 774): the host picker bar moved to `ActionsHostPickerBar.kt`.
  - `VpnProfileEditorDialog` (842 → 771): editor field state, parse and URI building moved to
    `VpnProfileEditorFields`.
- New `Rc6FileSplitTest` keeps the split files under their new line ceilings and checks the moved helpers.

## 1.0.0-rc.5 (versionCode 10000105) — 2026-12-16 — RELEASE CANDIDATE
Architecture step 1 of 4. No new features and no behaviour change.
- Screens, sheets and ViewModels under `ui/` no longer call `SshEngine`, `FleetDataRepository` or the
  `SshConnectionManager` session actions directly. They use two new `AppContainer` gateways,
  `FleetRepositoryGateway` (`fleetRepository`) and `SshSessionGateway` (`sshSession`), or the pure helpers
  `SshCommands` and `FleetNodeSupport` (`UiGateways.kt`). The default gateways only delegate to the old engines.
- `liveSshSessionStatus()` now takes the session status as a parameter, so it reads no global state.
- New `Rc5UiEngineBoundaryTest`: fails the build if a direct engine call comes back under `ui/`, and checks that
  an incident quick fix runs through injected fake gateways.
- Not checked on a device: covered by Robolectric and JVM tests only.

## 1.0.0-rc.4 (versionCode 10000104) — 2026-12-15 — RELEASE CANDIDATE
Fixes from the rc.3 code audit (Sprint 1). No new features.
- VPN: a successful connect keeps the VPN service in the foreground again. Proxy Only no longer stops right after
  showing Connected, and the notification and sticky restart come back for the TUN modes. If Xray-core refuses to
  start, the service now stops instead of showing "Connected" and no longer retries the failing start after Android
  restarts it. The live speed notification is removed when the VPN stops.
- VPN battery: the "all servers down" back-off no longer blocks fleet sync and AI checks; with no network (or during
  the switch cooldown) the health check waits a full interval instead of waking every 30 s; the first speed reading
  after the screen turns on no longer shows a huge fake rate.
- App lock: it never falls back to the default PIN 1234 when the stored PIN can't be read. Instead it asks for
  fingerprint, face or the device screen lock and then for a new PIN. Turning the lock on now asks for a new PIN
  first (not 1234); Cancel leaves the lock off. If the lock still uses 1234, OpsDeck asks for a new PIN after unlock.
- AdBlock: a list that keeps failing (404, too large, unreachable) no longer re-downloads every list on each launch.
  It is retried after 12 h, on Wi-Fi only, within the power-saver and 48 h freshness rules, and retries fetch only
  the lists that failed.
- Import: only SSH, host-key and server-list sections close open SSH sessions, terminals and port forwards.
  `tunnelMode`, `defaultRoutingMode`, `perAppMode` and `switchRule` accept any letter case; unknown values show an
  import warning. An out-of-range `tunMtu` becomes 1400. Changing Low power mode by import reschedules fleet sync.
- Privacy: logs show a short fingerprint of remote commands, never the command text or the file-upload payload.
  Copied keys, tokens and proxy links are cleared from the clipboard after 45 s if still there. The SSH private key
  can no longer be copied.
- Build: Gradle heap 6 GB and a 4 GB Kotlin daemon, so the Kotlin compile no longer runs out of memory.
- Not checked on a device: covered by Robolectric and JVM tests only.

## 1.0.0-rc.3 (versionCode 10000103) — 2026-12-13 — RELEASE CANDIDATE
UI and UX audit. No new features; VPN, AdBlock and security behaviour unchanged.
- Asks first before: closing a connected terminal tab, switching a connected tab to another host, Disconnect SSH on
  Home, removing a saved host key, reloading the firewall (it can lock you out), Clear all saved hosts, clearing
  VPN latency history, and closing the Tailscale ACL editor with unsaved edits.
- Terminal: autocorrect and auto-capitals are off in the command, startup and SSH target fields. Send and the CTRL
  keys are disabled until a session is connected. Clearer labels ("Full screen", "Exit", "Startup", "Next pane").
  Chips inside the terminal keep the dark terminal colours in light theme. Long tab names are shortened in the middle.
- Home: the title matches the Home tab. SSH, Files, Logs and Reboot quick actions are disabled until you add a server.
  Node rows show just the latency. Tappable status chips are 48dp and say what they open.
- Servers: an empty list now shows "No servers yet" with an Add server button. "Add host" and "Add Node" are now
  "Add server".
- VPN: the Home VPN button shows "Cancel" while connecting, says so when VPN permission is denied, and its hint
  matches the button (Setup vs Connect). Switch rows (AdBlock lists, Low power, notification, boot) and app and
  filter-list rows toggle from the whole row. App search shows "No apps match the search." Long blocked domains no
  longer push the remove button off screen.
- Settings: empty secrets show "Not set" and cannot be copied. The export secrets switch and import section checkboxes
  toggle from the whole row. Changing the routing mode says it closes open SSH sessions. The ACL editor is disabled
  until Tailscale credentials are saved, and its status no longer says "Synced" before the policy has loaded.
- Lock screen: the fingerprint key and its hint only show when the device has biometrics set up; the keypad is
  disabled during lockout.
- Alerts: the sheet is called "Alerts" and "Mute" is "Mute permanently". Copy in container logs is disabled when
  there is nothing to copy; Ping all is disabled with no servers.
- Not checked on a device: this build has no emulator in CI, so the changes are covered by Robolectric and
  source tests only.

## 1.0.0-rc.2 (versionCode 10000102) — 2026-12-13 — RELEASE CANDIDATE
Notification fix. No new screens.
- VPN and AdBlock Only: idle connections now stay open for 30 minutes instead of 3 (Low power mode) or 5 (Xray's
  default). Google's push channel (FCM) and chat apps keep one quiet connection open and send a heartbeat only
  every few minutes, so the shorter timeout cut it and notifications arrived late until Android reconnected.
- Checked: no built-in AdBlock rule and none of the AWAvenue, EasyList China or StevenBlack lists block Google's
  push domains; the QUIC and Private DNS rules do not touch FCM (TCP port 5228).

## 1.0.0-rc.1 (versionCode 10000101) — 2026-12-13 — RELEASE CANDIDATE
Stabilization before 1.0. No new screens.
- VPN: when Android kills the VPN service, it now restarts and reconnects if you still had the VPN on. Disconnect
  and revoking VPN permission stop that. If Android refuses to restart it in the foreground, the VPN stops and the
  status says why.
- VPN: only the primary network is passed to Android as the VPN's underlying network, so the VPN no longer shows as
  metered while you are on Wi-Fi.
- VPN: with Manual Lock on, the first health check right after connecting no longer shuts the VPN down when the phone
  has no network yet.
- VPN: tapping Disconnect while the VPN is still starting now stops it.
- VPN: the watchdog no longer restarts a tunnel that was replaced or stopped in the meantime.
- VPN: the local SOCKS port moves to a free port when 10808 is taken (proxy-only mode keeps 10808), and the TUN
  address moved to 172.19.0.1/30 so it no longer clashes with common 10.0.0.x networks.
- VPN: geo data files are re-copied after an app update; the status widget and Quick Settings tile refresh when the
  app starts.
- AdBlock: lists are downloaded on first use instead of waiting for the next scheduled refresh; a profile with AdBlock
  forced on gets the lists even with the global switch off.
- AdBlock: Private DNS (DNS-over-TLS) to the plain resolvers is also blocked when AdBlock runs without AdBlock DNS;
  AdBlock Only blocks QUIC; geosite ad domains are added to the DNS sinkhole when geo data is present.
- AdBlock: bundled and custom lists fill the domain cap before remote built-in lists; `::` hosts lines are parsed;
  a download cut at the size limit counts as failed; downloads run two at a time; a partly failed refresh is retried;
  the VPN offers to reconnect after the lists change; custom lists show their domain count or download error.
- Terminal: open tabs, the active tab and each tab's host survive Android killing the app. Fleet hosts that were
  connected reconnect when you open the terminal; ad-hoc hosts are re-selected and need Connect.
- Logs and diagnostic exports replace fully qualified host names with a short hash tag (`h1a2b.io`).
- CI: GitHub Actions moved to their Node 24 releases ahead of the Node 20 removal.

## Public-release audit (2026-12-13, included in 1.0.0-rc.1)
Privacy and repository hygiene. No new features or screens.
- Tests: realistic VLESS UUIDs, REALITY keys and short IDs replaced with placeholders; sample IPs moved to RFC 5737.
- The public-data scan now rejects real-looking UUIDs in proxy share links.
- Logs, the in-app error log and diagnostic exports cut IPv4 addresses to the first octet (`198.x.x.x`).
- SECURITY.md describes the fail-closed Keystore fallback, log redaction, the certificate-inspection exception and the
  third-party services the app contacts.

## 1.0.0-pre.99 (versionCode 1000099) — 2026-12-12 — PRE-RELEASE
VPN + AdBlock and battery. No new features or screens.
- AdBlock: with Android Private DNS on "Automatic" (the default), Android upgraded DNS to DNS-over-TLS on port 853
  to the ad-blocking resolvers, so OpsDeck's DNS sinkhole and filter lists never saw those lookups. VPN + AdBlock
  and AdBlock Only now block port 853 to those two resolvers only, and Android falls back to plain DNS, which
  Xray filters. A Private DNS hostname you set yourself is not affected.
- Battery: AdBlock Only now uses the same low-power connection policy as the VPN modes (180 s idle timeout,
  short half-close timeouts, 512 KB buffers) when Low power mode is on.
- The TUN DNS servers and the Xray DNS servers now come from one shared list (`XrayConfigBuilder.tunDnsServers`).

## 1.0.0-pre.98 (versionCode 1000098) — 2026-12-12 — PRE-RELEASE
Release hardening. No new features or screens.
- Terminal: running shells hold a PTY lease separate from channel counts, so telemetry teardown, transport
  handoff and idle sweeps no longer evict a live terminal. PTY recovery has its own login budget (6 per
  5 minutes) and never puts the host into backoff.
- Terminal: pinning a new host key (TOFU) no longer closes every open terminal tab; only a key or password
  change does.
- Terminal: output is parsed off the main thread; a locale, font or density change no longer locks the app or
  drops SSH sessions.
- Fleet: nodes, AI gateway status, TLS certificates and benchmark results are owned by `FleetViewModel` as one
  `StateFlow`; results that finish during a screen recreation are no longer lost, and process death restores
  cached data without SSH traffic.
- VPN: transport regain and Wi-Fi/cellular handoff detection moved into `VpnTransportHandoffTracker` (unit-tested).
- Fleet, incident quick fixes and the VPN sheet use the `AppContainer` gateways instead of calling engines directly.
- VPN: one `TunnelRouter` decides VPN Only / AdBlock Only / VPN + AdBlock for every start (app, Home card, tile,
  widget, boot, Always-on). Block Ad Only no longer switches on the VPN's AdBlock setting, Always-on restores
  Block Ad Only, and reconnects keep the old TUN until the new one is up so traffic never leaves the tunnel.
- Home: read-only Tailscale card (status, tailnet, IPv4/IPv6, exit node, peers online when a Tailscale API token
  is configured). OpsDeck does not control Tailscale.

## 1.0.0-pre.97 (versionCode 1000097) — 2026-12-11 — PRE-RELEASE
- The public build ships without sample data: a fresh install starts empty and offers config import.
- Removed deployment-specific quick actions, NAS-specific handling and legacy import formats.
- Generic region and timeout handling (regions come only from your config; one RTT floor and memory threshold for all nodes).

## 1.0.0-pre.96 (versionCode 1000096) — 2026-12-09 — PRE-RELEASE
- **Initial OpsDeck baseline** (`com.opsdeck.app`): Android fleet operations console — SSH terminal & SFTP,
  fleet health monitoring with alerts, cloud re-IP helpers (OCI / GCP / Cloudflare DNS), and a built-in
  Xray-core VPN (VLESS REALITY / XHTTP / VMess, AdBlock, per-app routing, auto-failover, Quick Settings tile).
- Versioned `opsdeck-config` JSON import/export with optional encrypted secrets.
- Quality gate (`:app:verifyQualityGate`), unit tests, Android Lint and gitleaks run in CI; signed APKs are
  attached to rolling pre-releases.

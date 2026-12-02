# Casty Browser UI and privacy design

The browser is a native Android WebView activity separate from Casty's trusted control UI. The working Web Audio delay script is unchanged. No native JavaScript bridge is exposed to websites.

## Design references

- [Lightning Browser](https://github.com/anthonycr/Lightning-Browser), MPL-2.0: lightweight navigation, bookmarks, and compact browser controls.
- [Cromite](https://github.com/uazo/cromite), GPL-3.0: built-in advertising blocking and privacy controls. Cromite's README states Android 10+ support; Casty retains Android 9 compatibility.

These repositories informed the feature design. No source code, branding, icons or filter lists were copied or integrated. Casty's UI and small hostname blocklist are independently implemented.

## Limitations

The default-on blocker matches a small list of advertising hostnames on non-main-frame requests. It is not an EasyList/uBlock-class filter engine and cannot reliably block first-party ads, inline ads, video ads, or all tracking. Users can toggle it off when a site breaks. The browser does not bypass DRM or website restrictions. Web Audio delay is limited to compatible browser media.

## Keyboard regression checks

On Android 9, repeat taps on YouTube search, ordinary site text fields, and the address bar. Verify the keyboard opens after returning from fullscreen, after pressing Back to dismiss it, and after navigating to a new page. Verify normal links, video controls, scrolling, and noneditable taps do not open it. Verify the page resizes above the keyboard, and audio delay and ad blocking continue to function. The IME retry checks only the focused editable state after a tap and does not read input values. Cross-origin iframe input remains handled by native WebView.

## Tabs and private browsing

Up to eight in-memory tabs per mode. Each tab owns its WebView, navigation history, audio graph and request counter. Switching tabs pauses HTML media; resume playback manually. Closing a tab destroys its WebView. Normal tabs stay alive when returning to Casty. The tab order, current URLs/titles and selected tab are saved locally; after process death the selected page reloads and background pages load on selection. Exact form contents, playback positions, and full back/forward history are not guaranteed after process death.

Private browsing uses a separate Android process and WebView data directory (API 28+). Private bookmarks are disabled and no tab URLs are intentionally persisted by Casty. Private site cookies/storage are cleared on session close, and the isolated directory is deleted before the next private process initializes. Private mode does not hide traffic from websites, networks or ISPs and does not protect against screenshots, casting, or forensic recovery. A crash can leave private data on disk until the next private startup. Normal browser cookies and bookmarks are untouched. Private mode uses the same default 1340 ms delay and has separate settings.

Manual regression: open two normal tabs, navigate back/forward independently, switch during playback, close a background and active tab, enter private mode and verify a normal signed-in site is signed out, close/reopen private mode and verify its cookies are gone, then return to normal and verify its sign-in/bookmarks and casting are unchanged.

## Normal session persistence (v0.1.43)

Normal browser and Casty controls reorder existing activities rather than finishing the browser. Pressing Back from the main Casty screen moves the task to the background. Normal tab metadata is saved on changes (including SPA history updates), switching/closing tabs, periodic foreground checkpoints, and pause/stop. No private URLs are written to the session preferences. Persistent cookies are accepted and flushed asynchronously in normal mode; third-party cookies are enabled there for login compatibility and remain disabled in private mode. Website session expiry, session-only cookies, and Google WebView restrictions are controlled by the website, not Casty. No passwords or authentication tokens are manually extracted or copied. Upgrade in place without clearing app data.

Regression: sign into a supported website, open three tabs, switch to the second, return to Casty and reopen; verify all tabs and live history remain. Press Home, resume, then force-stop/relaunch; verify order, selected URL, lazy background restoration and persistent login if the website supports it. Close a tab, force-stop and check that it stays closed. Test a YouTube SPA navigation, a blank tab, private close/reopen, and normal login retention after private mode. Verify audio delay and ad blocking still work.

# Casty Browser UI and privacy design

The browser is a native Android WebView activity separate from Casty's trusted control UI. The working Web Audio delay script is unchanged. No native JavaScript bridge is exposed to websites.

## Design references

- [Lightning Browser](https://github.com/anthonycr/Lightning-Browser), MPL-2.0: lightweight navigation, bookmarks, and compact browser controls.
- [Cromite](https://github.com/uazo/cromite), GPL-3.0: built-in advertising blocking and privacy controls. Cromite's README states Android 10+ support; Casty retains Android 9 compatibility.

These repositories informed the feature design. No source code, branding, icons or filter lists were copied or integrated. Casty's UI and small hostname blocklist are independently implemented.

## Limitations

The default-on blocker matches a small list of advertising hostnames on non-main-frame requests. It is not an EasyList/uBlock-class filter engine and cannot reliably block first-party ads, inline ads, video ads, or all tracking. Users can toggle it off when a site breaks. The browser does not bypass DRM or website restrictions. Web Audio delay is limited to compatible browser media.

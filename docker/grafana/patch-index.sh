#!/usr/bin/env bash
set -euo pipefail

INDEX="/otel-lgtm/grafana/public/views/index.html"
TMP="${INDEX}.patched"

if grep -q "__spikoGrafanaSubPath" "$INDEX"; then
  exit 0
fi

awk '
{
  if ($0 ~ /<base href="\[\[\.AppSubUrl\]\]\/" \/>/) {
    print "    <script>(function(){var p=window.location.pathname;var m=p.match(/^(.*?)(?:\\/(?:d\\/|explore|dashboards|alerting|connections|admin|org|profile|login|a\\/|playlists|datasources|drilldown|goto|graph)|$)/);var sub=(m&&m[1])?m[1].replace(/\\/+$/,\"\"):\"\";window.__spikoGrafanaSubPath=sub;document.write(\"<base href=\\\"\"+sub+\"/\\\" />\");})();</script>"
    next
  }
  if ($0 ~ /\[\[range \$asset := \.Assets\.CSSFiles\]\]/) {
    in_css_loop = 1
    next
  }
  if (in_css_loop == 1) {
    if ($0 ~ /^[[:space:]]*\[\[end\]\][[:space:]]*$/) {
      in_css_loop = 0
    }
    next
  }
  if ($0 ~ /\[\[ if eq \.ThemeType "light" \]\]/) {
    in_theme_css = 1
    next
  }
  if (in_theme_css == 1) {
    if ($0 ~ /^[[:space:]]*\[\[ end \]\][[:space:]]*$/) {
      in_theme_css = 0
    }
    next
  }
  if ($0 ~ /window\.__grafana_boot_data_promise = Promise\.resolve\(\);/) {
    print $0
    print "      (function () {"
    print "        var _sub = window.__spikoGrafanaSubPath || \"\";"
    print "        var _base = _sub + \"/\";"
    print "        if (_sub) {"
    print "          window.grafanaBootData.settings.appSubUrl = _sub;"
    print "          window.grafanaBootData.settings.appUrl = window.location.origin + _sub + \"/\";"
    print "          window.public_cdn_path = _sub + \"/public/build/\";"
    print "        }"
    print "        var assets = window.grafanaBootData && window.grafanaBootData.assets;"
    print "        if (assets) {"
    print "          if (assets.dark && assets.dark.indexOf(\"/\") !== 0) assets.dark = _base + assets.dark;"
    print "          if (assets.light && assets.light.indexOf(\"/\") !== 0) assets.light = _base + assets.light;"
    print "          (assets.cssFiles || []).forEach(function (asset) {"
    print "            var l = document.createElement(\"link\");"
    print "            l.rel = \"stylesheet\";"
    print "            l.href = _base + asset.filePath;"
    print "            document.head.appendChild(l);"
    print "          });"
    print "          var themeType = \"[[.ThemeType]]\";"
    print "          var themeHref = themeType === \"light\" ? assets.light : (themeType === \"dark\" ? assets.dark : \"\");"
    print "          if (themeHref) {"
    print "            var tl = document.createElement(\"link\");"
    print "            tl.rel = \"stylesheet\";"
    print "            tl.href = themeHref;"
    print "            document.head.appendChild(tl);"
    print "          }"
    print "        }"
    print "      })();"
    next
  }
  if ($0 ~ /window\.__grafana_load_failed\(\);/) {
    print "        setTimeout(function () {"
    print "          if (!window.__grafana_app_bundle_loaded) { window.__grafana_load_failed(); }"
    print "        }, 15000);"
    next
  }
  if ($0 ~ /\[\[range \$asset := \.Assets\.JSFiles\]\]/) {
    in_js_loop = 1
    print "    <script nonce=\"[[.Nonce]]\">"
    print "      (function () {"
    print "        var base = (window.__spikoGrafanaSubPath || \"\") + \"/\";"
    print "        var files = (window.grafanaBootData && window.grafanaBootData.assets && window.grafanaBootData.assets.jsFiles) || [];"
    print "        files.forEach(function (asset) {"
    print "          document.write(\"<script type=\\\"module\\\" src=\\\"\" + base + asset.filePath + \"\\\"><\\/script>\");"
    print "        });"
    print "      })();"
    print "    </script>"
    next
  }
  if (in_js_loop == 1) {
    if ($0 ~ /^[[:space:]]*\[\[end\]\][[:space:]]*$/) {
      in_js_loop = 0
    }
    next
  }
  print $0
}
' "$INDEX" > "$TMP"

mv "$TMP" "$INDEX"

# Hörstübchen Android

Inoffizielle App für ARD Sounds, sehr einfach, mit großer Schrift und großen Knöpfen. Ab Android 8, ohne Konto und
Werbung. Kein Angebot der ARD und nicht mit ihr verbunden. Für den Computer gibt es
[Hörstübchen Desktop](https://github.com/noobsquirr3l/hoerstuebchen-desktop).

## Installieren

Am einfachsten über F-Droid, dann kommen neue Versionen von selbst. Auf dem Handy
**https://noobsquirr3l.github.io/hoerstuebchen-android/** öffnen und den drei Schritten folgen: F-Droid holen, Quelle
hinzufügen, „Hörstübchen“ installieren. Beim ersten Start gleicht F-Droid seine große App-Liste ab, das dauert ein paar
Minuten; vorher findet es die App nicht. Danach installiert F-Droid Updates einmal am Tag selbst, im WLAN und wenn das
Handy gerade nicht benutzt wird (abschaltbar in seinen Einstellungen).

Ohne F-Droid: das APK von derselben Seite laden und antippen. Updates dann genauso von Hand. Favoriten, Playlists
und Hörstellen bleiben in beiden Fällen erhalten.

**Umstieg von „Podcasts“ (Version 1.0):** Für Android ist Hörstübchen eine neue App. In F-Droid die alte Quelle
entfernen, die neue wie oben hinzufügen, Hörstübchen installieren und „Podcasts“ deinstallieren. Favoriten und Hörstellen
wandern nicht mit.

## Bedienung

- **Entdecken:** suchen (auch mit einem Link von ardsounds.de) oder einen Podcast aus „Empfehlungen“ antippen.
- Eine Folge antippen: Sie läuft sofort, danach automatisch die nächste. Mehrteiler laufen als Teil 1, 2, 3 …
- „Stopp“ merkt sich die Stelle je Podcast, „Abspielen“ macht dort weiter, auch nach einem Neustart. Ohne geöffneten
  Podcast geht es mit dem zuletzt gehörten weiter.
- **Spulen:** auf die Leiste über den Knöpfen tippen oder den Punkt ziehen, vor und zurück. Das geht auch nach „Stopp“. Die
  Leiste endet zehn Sekunden vor Schluss, damit eine Folge nicht aus Versehen als gehört gilt.
- **Favoriten:** „Zu Favoriten“ im geöffneten Podcast legt ihn auf dieser Seite ab.
- **Playlists:** bei einer Folge auf die drei Punkte tippen, dann „Zu Playlist hinzufügen“. In der Playlist lassen sich
  Folgen darüber verschieben und entfernen; „Mehr“ benennt sie um oder löscht sie.
- **Herunterladen:** einzelne Folgen über die drei Punkte, ganze Podcasts oder Playlists über „Mehr“ → „Alle
  herunterladen“. Im kostenlosen WLAN geht es sofort los, auch bei geschlossener App. Sonst fragt die App „Über
  Handynetz / LTE herunterladen?“. „Jetzt laden“ gilt für alle offenen Downloads, bis sie fertig sind. Das hilft auch,
  wenn Android ein WLAN falsch einschätzt. Was schon wartet: drei Punkte → „Nicht auf WLAN warten“. Alles Geladene steht unter „Playlists“ →
  „Heruntergeladene Folgen“ und läuft ohne Internet. **Zu Ende gehörte Downloads werden gelöscht**, außer sie stehen in
  einer Playlist.
- Hell oder dunkel richtet sich nach dem System, ab Android 12 auch die Farben.
- Es läuft mit ausgeschaltetem Bildschirm weiter, pausiert bei Anrufen und lässt sich über die Mediensteuerung in den
  Benachrichtigungen bedienen.

## Bauen

Im Playground-Container:

    cd /workspace/subrepos/hoerstuebchen-android && ./gradlew testDebugUnitTest
    cd /workspace/subrepos/hoerstuebchen-android && ./gradlew assembleRelease && cp app/build/outputs/apk/release/app-release.apk hoerstuebchen.apk

Neue Bibliotheken und Testhilfen lädt Gradle beim ersten Mal nach, das dauert einige Minuten.

**Signaturschlüssel:** liegt außerhalb des Repos in `/workspace/subrepos/ard-sounds-android-schluessel`. Den Ordner
sichern und nie veröffentlichen. Er gilt für App und F-Droid-Quelle. Ohne ihn nimmt kein Handy ein Update an; dann hilft
nur Deinstallieren und neu Installieren, und Favoriten, Playlists und Hörstellen sind weg. Fehlt der Ordner, entsteht `app-release-unsigned.apk`, das sich
nicht installieren lässt.

## Veröffentlichen über F-Droid

Es ist eine eigene F-Droid-Quelle auf GitHub Pages, nicht der offizielle Katalog von f-droid.org. GitHub testet, baut
und signiert die App (`.github/workflows/fdroid.yml`), `fdroid/make_repo.py` macht daraus die Quelle und die Startseite.
Die Beschreibung für F-Droid steht in `fdroid/beschreibung`.

**Einmal einrichten**, auf GitHub im Repo:

1. **Settings → Pages → Source: „GitHub Actions“** wählen.
2. **Settings → Secrets and variables → Actions → New repository secret**: Name `ANDROID_SIGNING`, als Wert den ganzen
   Inhalt von `PRIVAT-github-secret.txt` aus dem Schlüsselordner.
3. **Actions → „F-Droid-Quelle veröffentlichen“ → Run workflow**.

Die Textdatei enthält beide Schlüsseldateien. Fehlt sie, entsteht sie so neu:

    cd /workspace/subrepos/ard-sounds-android-schluessel && tar -cz PRIVAT-android-schluessel.p12 signatur.properties | base64 > PRIVAT-github-secret.txt

**Neue Version:** in `app/build.gradle.kts` `versionCode` um 1 und `versionName` erhöhen, committen, pushen. Ohne höheren
`versionCode` bemerken die Handys nichts.

## Bekannte Grenzen

- Nicht Heruntergeladenes braucht beim Hören Internet und kostet unterwegs Datenvolumen.
- Ohne WLAN-Pflicht bricht ein Download nach einem längeren Funkloch mit „Laden fehlgeschlagen“ ab. Dann erneut
  „Herunterladen“ wählen.
- Startet das Handy neu, laden angefangene Downloads erst weiter, wenn die App geöffnet wird.
- Je Podcast und Playlist merkt sich die App nur eine Stelle, die der zuletzt gehörten Folge.
- Meldet neue Versionen nicht selbst, das übernimmt F-Droid.
- Folgen, für die die ARD keinen Ton anbietet, fehlen in der Liste.
- Die Schnittstelle der ARD ist nicht garantiert. Ändert sie sich, muss die App angepasst werden.

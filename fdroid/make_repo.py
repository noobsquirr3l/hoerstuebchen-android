"""Macht aus dem fertigen APK eine F-Droid-Quelle mit Startseite, bereit für GitHub Pages.

Aufruf: python make_repo.py <APK> <Adresse der Pages-Seite> <Ausgabeordner>
Braucht fdroidserver und apksigner sowie den Schlüsselordner neben dem Repo (siehe README).
"""
import base64
import html
import io
import os
import re
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

import qrcode
from fdroidserver import common

HERE = Path(__file__).resolve().parent
KEY_FOLDER = HERE.parent.parent / "ard-sounds-android-schluessel"
APP_ID = "io.github.noobsquirr3l.hoerstuebchen"
NAME = "Hörstübchen"

CONFIG = """repo_url: {address}
repo_name: {name}
repo_description: Inoffizielle App für ARD Sounds. Kein Angebot der ARD und nicht mit ihr verbunden.
repo_icon: icon.png
archive_older: 0
repo_keyalias: {alias}
keystore: {keystore}
keystorepass: {{env: SIGNING_PASSWORD}}
keypass: {{env: SIGNING_PASSWORD}}
keydname: CN=Hoerstuebchen
"""

PAGE = """<!DOCTYPE html>
<html lang="de">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>{name}</title>
<style>
body {{ font: 1.2rem/1.5 system-ui, sans-serif; max-width: 38rem; margin: 0 auto; padding: 1rem; color: #1a1a1a; background: #fff }}
h1 {{ color: #0b3d91; line-height: 1.2 }}
li {{ margin: 1.2rem 0 }}
a.knopf {{ display: inline-block; padding: .8rem 1.2rem; background: #0b3d91; color: #fff; text-decoration: none; border-radius: .3rem; font-weight: bold }}
code {{ overflow-wrap: anywhere; font-size: .9rem }}
img {{ width: 14rem; max-width: 100% }}
</style>
</head>
<body>
<h1>{name}</h1>
<p>Inoffizielle App für ARD Sounds, ab Android 8. Version {version}.<br>Kein Angebot der ARD und nicht mit ihr verbunden.</p>
<ol>
<li>F-Droid installieren, falls es noch fehlt:<br><a class="knopf" href="https://f-droid.org/F-Droid.apk">F-Droid holen</a></li>
<li>Diese Seite auf dem Handy öffnen und antippen:<br><a class="knopf" href="{link}">Quelle hinzufügen</a></li>
<li>In F-Droid „Hörstübchen“ suchen und installieren. Neue Versionen meldet F-Droid von selbst.</li>
</ol>
<h2>Vom Computer aus</h2>
<p>Diesen Code in F-Droid scannen: Einstellungen, Paketquellen, Plus.</p>
<p><img alt="QR-Code der F-Droid-Quelle" src="data:image/png;base64,{code}"></p>
<h2>Von Hand</h2>
<p>Adresse: <code>{address}</code></p>
<p>Fingerabdruck: <code>{fingerprint}</code></p>
<p>Nur die App, ohne automatische Updates: <a href="fdroid/repo/{apk}">{apk}</a></p>
</body>
</html>
"""


def read_signing_details():
    lines = (KEY_FOLDER / "signatur.properties").read_text().splitlines()
    return dict(line.split("=", 1) for line in lines if "=" in line)


def main(apk, pages_url, output):
    signing = read_signing_details()
    address = pages_url.rstrip("/").replace("http://", "https://", 1) + "/fdroid/repo"
    app_id, _, version = common.get_apk_id(str(apk))
    if app_id != APP_ID:
        sys.exit("Unerwartete App: " + app_id)
    environment = {**os.environ, "SIGNING_PASSWORD": signing["passwort"]}

    # Gearbeitet wird außerhalb der Ausgabe, damit dort nur landet, was öffentlich sein darf.
    with tempfile.TemporaryDirectory() as temporary:
        work = Path(temporary)
        (work / "config.yml").write_text(CONFIG.format(
            address=address, name=NAME, alias=signing["name"], keystore=KEY_FOLDER / signing["datei"]))
        (work / "config.yml").chmod(0o600)
        shutil.copytree(HERE / "beschreibung", work / "metadata" / APP_ID)
        shutil.copyfile(HERE / "app.yml", work / "metadata" / (APP_ID + ".yml"))
        shutil.copyfile(HERE / "beschreibung/de-DE/images/icon.png", work / "icon.png")
        apk_name = "hoerstuebchen-{}.apk".format(version)
        (work / "repo").mkdir()
        shutil.copyfile(apk, work / "repo" / apk_name)
        subprocess.run([sys.executable, "-m", "fdroidserver", "update", "--pretty"], cwd=work, env=environment, check=True)

        output.mkdir(parents=True)
        shutil.copytree(work / "repo", output / "fdroid/repo", ignore=shutil.ignore_patterns("status"))

    certificate = subprocess.run(
        ["keytool", "-exportcert", "-keystore", str(KEY_FOLDER / signing["datei"]), "-alias", signing["name"],
         "-storepass:env", "SIGNING_PASSWORD"], env=environment, check=True, stdout=subprocess.PIPE).stdout
    fingerprint = re.sub(r"\W", "", common.get_cert_fingerprint(certificate)).upper()
    picture = io.BytesIO()
    qrcode.make(address + "?fingerprint=" + fingerprint).save(picture)
    (output / "index.html").write_text(PAGE.format(
        name=html.escape(NAME), version=html.escape(version), address=address, fingerprint=fingerprint, apk=apk_name,
        link="fdroidrepos://" + address.split("://", 1)[1] + "?fingerprint=" + fingerprint,
        code=base64.b64encode(picture.getvalue()).decode()), encoding="utf-8")


if __name__ == "__main__":
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    main(Path(sys.argv[1]).resolve(), sys.argv[2], Path(sys.argv[3]).resolve())

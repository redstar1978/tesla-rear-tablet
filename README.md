# tesla-rear-tablet

Eigene Rücksitz-Oberfläche („Fond“) für ein nachgerüstetes Android-Rücksitz-Tablet im **Tesla Model 3 / Model Y**.
Die App spricht **direkt per Bluetooth (BLE) mit dem Auto** – über Teslas offizielles
[Fahrzeug-Befehlsprotokoll](https://github.com/teslamotors/vehicle-command), ohne CAN-Adapter und ohne Internet.

> Privates Hobbyprojekt, nicht mit Tesla verbunden. Nutzung auf eigene Gefahr.

## Screenshots

| Startbildschirm (hell) | Startbildschirm (dunkel) |
|---|---|
| ![Startbildschirm hell](docs/screenshots/home_light.png) | ![Startbildschirm dunkel](docs/screenshots/home_dark.png) |
| **Sitzheizung – Vogelperspektive** | **Sitzheizung (dunkel)** |
| ![Sitzheizung](docs/screenshots/seats_light.png) | ![Sitzheizung dunkel](docs/screenshots/seats_dark.png) |
| **Klima mit „Klima halten“** | **Klima (dunkel)** |
| ![Klima](docs/screenshots/climate_light.png) | ![Klima dunkel](docs/screenshots/climate_dark.png) |
| **Medien** | **Spotify-Suche** |
| ![Medien](docs/screenshots/media_light.png) | ![Spotify-Suche](docs/screenshots/search_light.png) |

*Titel, Cover und Suchergebnisse sind unkenntlich gemacht.*

## Funktionen

- **Sitzheizung** hinten links / Mitte / rechts (3 → 2 → 1 → aus), Anzeige aller fünf Sitze in einer 3D-Vogelperspektive
- **Klima**: an/aus, Temperatur, „Klima halten“ und „Camping“ (nur im Stand)
- **Medien** im Tesla: Play/Pause, Titel vor/zurück, Lautstärke, Titel/Künstler/Album, Fortschritt, Cover
- **Spotify-Suche** (optional): Titel, Alben, Playlists und Künstler suchen und direkt im Tesla abspielen
- Oberfläche im Stil des Tesla-Rücksitzdisplays mit Blender-gerenderten Innenraum-Ansichten, Hell/Dunkel nach Sonnenstand
- Läuft als Startbildschirm, Hardware-Tasten des Tablets lassen sich zuordnen, Benachrichtigungen werden ausgeblendet

## Aufbau

| Ordner | Inhalt |
|---|---|
| `fond/` | Android-App (Java, ohne Gradle gebaut) |
| `fond/src/fond/app/TeslaSession.java` | Handshake (ECDH P-256), AES-GCM-Befehle, Antwort-Entschlüsselung nach `protocol.md` von Tesla |
| `fond/src/fond/app/BleLink.java` | BLE-Transport (Dienst `0211`, Längenrahmen, Neuverbindung) |
| `fond/src/fond/app/Car.java` | Befehle und Fahrzeugzustand (Klima, Sitze, Medien, Gang) |
| `fond/src/fond/app/Spotify.java` | Spotify Web API (PKCE-Login, Suche, Wiedergabe auf dem „Tesla Media Player“) |
| `fond/test/VectorTest.java` | Prüfung gegen die Testvektoren aus Teslas Protokollbeschreibung |
| `render/` | Blender-Skripte für die Innenraum-Renderings |
| `spotify/sptest.py` | Spotify-Testskript für den Laptop |
| `ttysniff/` | kleines ptrace-Werkzeug zum Mitlesen einer seriellen Schnittstelle (Analyse) |

## Bauen

Voraussetzungen: Android-SDK (build-tools 34, platform android-34), JDK 17.

```bash
cd fond
cp config.example.properties config.properties   # VIN, App-ID, Standort, ggf. Spotify-Client-ID eintragen
./build.sh                                        # erzeugt build/fond.apk
adb install -r build/fond.apk
```

Protokoll-Test auf dem PC:

```bash
mkdir -p /tmp/vt && javac -d /tmp/vt fond/src/fond/app/Proto.java fond/src/fond/app/TeslaSession.java fond/test/VectorTest.java
java -cp /tmp/vt VectorTest
```

## Schlüssel im Auto freigeben

Die App erzeugt beim ersten Start einen eigenen Schlüssel (`files/public.pem` im App-Ordner).
Freigeben z. B. mit `tesla-control` aus [vehicle-command](https://github.com/teslamotors/vehicle-command):

```bash
tesla-control -ble -vin <VIN> add-key-request public.pem driver android_device
```
und anschließend die Schlüsselkarte auf die Mittelkonsole legen und am Bildschirm bestätigen.
Hinweis: Das Auto erlaubt nur wenige gleichzeitige BLE-Verbindungen.

## Spotify (optional)

1. Auf developer.spotify.com eine App anlegen, API „Web API“, Redirect-URI `<APP_ID>://callback`.
2. Client-ID in `config.properties` eintragen (kein Client-Secret nötig – PKCE).
3. In der App: Medien → „Spotify durchsuchen“ → anmelden. Der Tesla erscheint als Gerät „Tesla Media Player“.

## Lizenzen

- Code: MIT (siehe `LICENSE`)
- Schrift: [Inter](https://rsms.me/inter/) – SIL Open Font License (`fond/assets/fonts/Inter-LICENSE.txt`)
- Protokoll nach Teslas `vehicle-command` (Apache-2.0); kein Code daraus übernommen, Java-Neuumsetzung

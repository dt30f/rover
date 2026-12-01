# Rover kamera

Android aplikacija šalje JPEG kadrove sa zadnje kamere na Rover server preko HTTP-a. Server drži poslednji kadar u memoriji i isporučuje ga pregledačima preko WebSocket-a. Pregledač traži sledeći kadar čim prikaže prethodni. Web prikaz ima rotaciju slike i prikaz preko celog ekrana.

U lokalnom režimu server je `rover-server.exe` na tvom računaru. Na Renderu isti Go kod služi web stranicu i video na svojoj `https://…onrender.com` adresi. Render obezbeđuje HTTPS, pa Android aplikacija koristi HTTPS za slanje, a pregledač koristi WSS za prijem. Oba uređaja mogu da koriste različite internet veze. PC može biti ugašen kada je server na Renderu.

## Postavljanje na Render

1. Pošalji izvorni kod projekta u GitHub repozitorijum. Fajl `render.yaml` treba da bude u korenu repozitorijuma. GitHub repozitorijum može biti privatan ako Renderu dozvoliš pristup.
2. Napravi dva nasumična ključa. U PowerShell-u sledeća komanda ispisuje po jedan ključ u svakom redu. Prvi koristi za slanje, drugi za gledanje.

   ```powershell
   node -e "const { randomBytes } = require('node:crypto'); console.log(randomBytes(32).toString('hex')); console.log(randomBytes(32).toString('hex'))"
   ```

3. Na Renderu izaberi **New → Blueprint** i poveži repozitorijum. Blueprint podešava **Go Web Service**, region Frankfurt, Free instancu i proveru `/healthz`. Kada Render zatraži vrednosti, unesi ključ za slanje kao `ROVER_PUBLISH_KEY`, a ključ za gledanje kao `ROVER_VIEW_KEY`. Čuvaj ključeve u Render podešavanjima i deli samo ključ za gledanje sa gledaocima.
4. Kad Render označi deploy kao aktivan, otvori HTTPS adresu iz Render Dashboarda. U postojećoj Android aplikaciji upiši istu HTTPS adresu i ključ za slanje, pa pokreni prenos. U pregledaču unesi ključ za gledanje.

Ako prvi put šalješ ovaj projekat na GitHub, iz direktorijuma projekta možeš da koristiš sledeće komande. Zameni adresu u `git remote add origin` adresom svog praznog repozitorijuma.

```powershell
git init -b main
git add .
git commit -m "Rover camera service"
git remote add origin https://github.com/TVOJ-NALOG/TVOJ-REPO.git
git push -u origin main
```

Server koristi jednu instancu jer se trenutni kadar čuva u memoriji procesa. Render Free uspava servis posle 15 minuta bez dolaznog saobraćaja. Ako je servis uspavan, otvori njegovu stranicu i sačekaj da se probudi pre nego što pokreneš kameru. Gledanje prenosa troši odlazni mrežni saobraćaj hostinga. [Render Free i ograničenja](https://render.com/docs/free)

## Pokretanje na istoj Wi‑Fi mreži

1. Na Windows računaru pokreni `dist\rover-server.exe`. U konzoli će se pojaviti **ključ za slanje** i **ključ za gledanje**. Ostavi konzolu otvorenu.
2. Na računaru pokreni `ipconfig` i pronađi IPv4 adresu Wi‑Fi adaptera. Ako je adresa `192.168.1.10`, adresa Rover servera je `http://192.168.1.10:8080`. Na samom računaru možeš koristiti i `http://localhost:8080`.
3. Instaliraj `dist\rover-camera.apk` na telefon na roveru (Android 8.0 ili noviji). Otvori **Rover kamera**, upiši adresu servera i ključ za slanje. Izaberi **Pokreni prenos** i dozvoli kameru. Prenos možeš da zaustaviš i iz Android obaveštenja.
4. Na drugom telefonu ili laptopu otvori istu adresu servera u pregledaču i unesi ključ za gledanje. Kada Android prikaže **Prenos uživo**, zaključaj telefon na roveru.

Za duži rad dok telefon miruje, izaberi **Dozvoli prenos dok telefon miruje** u aplikaciji i potvrdi Android dijalog. Aplikacija tada može da koristi mrežu i održava procesor budnim i tokom Doze režima. Proveri ponašanje na svom telefonu jer proizvođači mogu imati i dodatna podešavanja baterije.

Ako sa drugog uređaja ne možeš da otvoriš stranicu, proveri da li koristiš IP računara i da li su uređaji na istoj mreži. Na pouzdanoj kućnoj mreži Windows Firewall treba da dozvoli dolazni TCP `8080` do `rover-server.exe` sa lokalne podmreže. To podešavanje zahteva administratorska prava. Gostujući Wi‑Fi može da izoluje uređaje međusobno.

Ova komanda dodaje pravilo za kućnu mrežu označenu kao **Private**. Pokreni je iz direktorijuma projekta u administratorskom PowerShell-u.

```powershell
New-NetFirewallRule -DisplayName 'Rover kamera' -Direction Inbound -Action Allow `
    -Program (Resolve-Path .\dist\rover-server.exe).Path -Protocol TCP `
    -LocalPort 8080 -RemoteAddress LocalSubnet -Profile Private
```

## Lokalni ključevi i drugi hosting

Bez podešavanja server generiše nove ključeve pri svakom pokretanju. Za ključeve koji ostaju isti, postavi `ROVER_PUBLISH_KEY` i `ROVER_VIEW_KEY` pre pokretanja. Koristi dva različita nasumična ključa od 16 do 128 znakova. Podržani su slova engleske abecede, cifre, `_` i `-`.

Za gledanje van kućnog Wi‑Fi-ja, pokreni server na mašini kojoj oba uređaja mogu da pristupe i postavi HTTPS reverse proxy sa podrškom za WebSocket. Ako je proxy na istoj mašini, postavi `ROVER_LISTEN=127.0.0.1:8080`. U pregledaču i u Android aplikaciji koristi istu javnu HTTPS adresu. Za lokalni HTTP koristi pouzdanu lokalnu mrežu.

## Izgradnja iz koda

Server koristi Go 1.24 ili noviji i u izvršni fajl ugrađuje web stranicu.

```powershell
New-Item -ItemType Directory -Path dist -Force | Out-Null
go build -trimpath -o dist/rover-server.exe .
```

Aplikacija koristi JDK 17–21 i Android SDK 35. Možeš da otvoriš direktorijum `android` u Android Studiju ili da pokreneš komande ispod iz direktorijuma projekta.

```powershell
Set-Location android
.\gradlew.bat :app:assembleDebug
Copy-Item app/build/outputs/apk/debug/app-debug.apk ../dist/rover-camera.apk
```

Server prima JPEG kadrove na `POST /api/publish` i isporučuje najnoviji kadar preko WebSocket-a na `/api/watch`. Telefon cilja 10 kadrova u sekundi, najčešće u rezoluciji 640 × 480. Stvarna brzina zavisi od kamere i mreže. Prenos je bez zvuka. Server drži poslednji kadar u memoriji, pa se po prekidu prenosa prikaz posle nekoliko sekundi vraća na čekanje.
